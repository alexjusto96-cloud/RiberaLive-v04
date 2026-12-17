package es.ribera.live.core;
import java.util.*;
import java.util.Base64;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

public class CoreTest {
 static final String SDP="v=0\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H264/90000\r\na=fmtp:96 packetization-mode=1;sprop-parameter-sets=Z2QAKKy0BQF/ywgAAH0AAB1MBCA=,aO44sA==\r\na=control:track1\r\n";
 static void check(boolean b,String m){if(!b)throw new AssertionError(m);}
 static byte[] rtp(int seq,long ts,boolean marker,byte...payload){byte[] b=new byte[12+payload.length];b[0]=(byte)0x80;b[1]=(byte)(96|(marker?128:0));b[2]=(byte)(seq>>8);b[3]=(byte)seq;for(int i=0;i<4;i++)b[4+i]=(byte)(ts>>(24-8*i));b[11]=1;System.arraycopy(payload,0,b,12,payload.length);return b;}
 static void feed(RtpH264 p,byte[] b){p.packet(b,b.length);}
 public static void main(String[] args)throws Exception{
    RtspClient.Config config=RtspClient.parseSdp(SDP,RtspClient.CAMERA_URL+"/");
    check(config.payloadType==96&&config.track.endsWith("/track1"),"SDP");
    check(Arrays.equals(H264Sps.dimensions(config.sps),new int[]{640,360}),"GA200 resolution");
    byte[] avc=RtmpPublisher.avcConfig(config.sps,config.pps);check(avc[0]==0x17&&avc[5]==1,"AVC configuration");
    List<byte[]> annex=AvcNal.units(new byte[]{0,0,0,1,0x67,1,0,0,1,0x68,2});
    check(annex.size()==2&&(annex.get(0)[0]&31)==7&&(annex.get(1)[0]&31)==8,"Annex-B separation");
    List<byte[]> length=AvcNal.units(new byte[]{0,0,0,2,0x65,7,0,0,0,2,0x41,8});
    check(length.size()==2&&(length.get(0)[0]&31)==5,"AVCC length prefix");
    List<byte[]> sets=AvcNal.config(Arrays.copyOfRange(avc,5,avc.length));
    check(sets.size()==2&&Arrays.equals(sets.get(0),config.sps)&&Arrays.equals(sets.get(1),config.pps),"AVCC codec configuration");
    System.out.println("OK: Annex-B, AVC longitud y SPS/PPS para codificador con logos.");
    List<RtpH264.Frame> frames=new ArrayList<>();RtpH264 p=new RtpH264(96,frames::add);
    feed(p,rtp(65534,0xfffffff0L,false,(byte)0x7c,(byte)0x85,(byte)11));
    feed(p,rtp(65535,0xfffffff0L,true,(byte)0x7c,(byte)0x45,(byte)22));
    check(frames.size()==1&&frames.get(0).key&&Arrays.equals(frames.get(0).nals.get(0),new byte[]{0x65,11,22}),"FU-A");
    feed(p,rtp(0,0x00000ba8,true,(byte)0x41,(byte)3));check(frames.size()==2&&frames.get(1).pts90k==3000,"wrap");
    feed(p,rtp(2,6000,true,(byte)0x41,(byte)4));check(p.lostPackets==1&&frames.size()==2,"gap");
    feed(p,rtp(3,9000,true,(byte)24,(byte)0,(byte)2,(byte)0x67,(byte)1,(byte)0,(byte)2,(byte)0x65,(byte)6));check(frames.size()==3&&frames.get(2).key,"STAP-A, recovery");
    System.out.println("OK: SDP GA200, 640×360, AVC, FU-A, STAP-A, pérdida y wrap.");
    rtspTest(false);rtspTest(true);
 }
 static void rtspTest(boolean tcp)throws Exception {
    ServerSocket srv=new ServerSocket(0,1,InetAddress.getLoopbackAddress());String url="rtsp://127.0.0.1:"+srv.getLocalPort()+"/test";
    final Throwable[] error={null};
    Thread server=new Thread(()->{try(Socket s=srv.accept()){
        BufferedReader in=new BufferedReader(new InputStreamReader(s.getInputStream(),StandardCharsets.US_ASCII));OutputStream out=s.getOutputStream();String line;int port=0;
        while((line=in.readLine())!=null){String method=line.split(" ")[0];String seq="";String transport="";String h;while((h=in.readLine())!=null&&!h.isEmpty()){if(h.startsWith("CSeq:"))seq=h.substring(5).trim();if(h.startsWith("Transport:"))transport=h.substring(10).trim();}
          String res="RTSP/1.0 200 OK\r\nCSeq: "+seq+"\r\n";
          if(method.equals("DESCRIBE"))res+="Content-Base: "+url+"/\r\nContent-Type: application/sdp\r\nContent-Length: "+SDP.length()+"\r\n\r\n"+SDP;
          else if(method.equals("SETUP")){if(!tcp)port=Integer.parseInt(transport.split("client_port=")[1].split("-")[0]);res+="Session: test1\r\nTransport: "+transport+"\r\n\r\n";}
          else if(method.equals("PLAY"))res+="Session: test1\r\n\r\n";else if(method.equals("TEARDOWN"))break;else res+="\r\n";
          out.write(res.getBytes(StandardCharsets.US_ASCII));out.flush();
          if(method.equals("PLAY")){byte[] packet=rtp(1,0,true,(byte)0x65,(byte)1);if(tcp){out.write(new byte[]{36,0,0,(byte)packet.length});out.write(packet);out.flush();}else try(DatagramSocket udp=new DatagramSocket()){udp.send(new DatagramPacket(packet,packet.length,InetAddress.getLoopbackAddress(),port));}}
        }
    }catch(Throwable e){error[0]=e;}});server.start();
    List<RtpH264.Frame> received=new ArrayList<>();RtspClient[] c=new RtspClient[1];
    c[0]=new RtspClient(new RtspClient.NetworkIo(){public Socket tcp(String h,int p)throws IOException{return new Socket(h,p);}public DatagramSocket udp(InetAddress a,int p)throws IOException{return new DatagramSocket(p,a);}},url,tcp,new RtspClient.Callback(){public void configured(RtspClient.Config cfg){check(cfg.payloadType==96,"RTSP configured");}public void frame(RtpH264.Frame f){received.add(f);c[0].requestStop();}});
    c[0].run();srv.close();server.join(3000);check(error[0]==null,"mock server error "+error[0]);check(received.size()==1&&received.get(0).key,"RTSP actual frame");System.out.println("OK: RTSP "+(tcp?"TCP":"UDP")+" end-to-end con servidor simulado.");
 }
}
