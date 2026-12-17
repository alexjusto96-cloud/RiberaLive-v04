package es.ribera.live.core;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** A single RTSP session. No camera property writes, probing or automatic retries. */
public final class RtspClient implements AutoCloseable {
    public interface NetworkIo { Socket tcp(String host,int port) throws IOException; DatagramSocket udp(InetAddress local,int port) throws IOException; }
    public interface Callback { void configured(Config c) throws IOException; void frame(RtpH264.Frame frame); }
    public static final String CAMERA_URL="rtsp://192.168.1.1/MJPG?W=720&H=400&Q=50&BR=5000000";
    public static final class Config {
        public final byte[] sps,pps; public final int payloadType; public final String track;
        Config(byte[] s,byte[] p,int pt,String tr){sps=s;pps=p;payloadType=pt;track=tr;}
    }
    private final NetworkIo net; private final String url;private final boolean interleaved;private final Callback callback;
    private Socket socket;private DatagramSocket rtp,rtcp;private BufferedInputStream in;private OutputStream out;private String session;private int cseq=0;private volatile boolean stopping;private int channel=0;private RtpH264 parser;
    public RtspClient(NetworkIo n,String u,boolean tcp,Callback c){net=n;url=u;interleaved=tcp;callback=c;}
    public void requestStop(){stopping=true;}
    public long lost(){return parser==null?0:parser.lostPackets;}
    public void run() throws IOException {
        URI uri=URI.create(url); if(!"rtsp".equalsIgnoreCase(uri.getScheme())||uri.getHost()==null)throw new IOException("URL RTSP no válida");
        int port=uri.getPort()==-1?554:uri.getPort();
        try {
            socket=net.tcp(uri.getHost(),port);socket.setSoTimeout(5000);in=new BufferedInputStream(socket.getInputStream());out=socket.getOutputStream();
            Response describe=request("DESCRIBE",url,"Accept: application/sdp\r\n");
            Config config=parseSdp(describe.body,describe.headers.getOrDefault("content-base",url));
            String transport;
            if(interleaved)transport="RTP/AVP/TCP;unicast;interleaved=0-1";
            else {openUdpPair(socket.getLocalAddress());transport="RTP/AVP;unicast;client_port="+rtp.getLocalPort()+"-"+rtcp.getLocalPort();}
            Response setup=request("SETUP",config.track,"Transport: "+transport+"\r\n");
            String ss=setup.headers.get("session");if(ss==null)throw new IOException("SETUP sin identificador de sesión");session=ss.split(";")[0].trim();
            String actual=setup.headers.getOrDefault("transport","");if(interleaved){java.util.regex.Matcher m=java.util.regex.Pattern.compile("interleaved=(\\d+)-(\\d+)",java.util.regex.Pattern.CASE_INSENSITIVE).matcher(actual);if(m.find())channel=Integer.parseInt(m.group(1));else throw new IOException("La cámara no confirmó RTP por TCP");} else if(actual.toUpperCase(Locale.ROOT).contains("/TCP"))throw new IOException("La cámara cambió el transporte a TCP");
            callback.configured(config);parser=new RtpH264(config.payloadType,callback::frame);
            request("PLAY",url,"Range: npt=0.000-\r\n");
            long media=System.nanoTime(),receivedFramesAt=media,prevFrames=0,keep=media;byte[] buf=new byte[65535];
            if(interleaved){socket.setSoTimeout(1500);}else{rtp.setSoTimeout(1000);}
            while(!stopping){
                long now=System.nanoTime();if(now-keep>15_000_000_000L){send("OPTIONS",url,"");if(!interleaved)readResponse();keep=now;}
                try{
                    if(interleaved){int first;try{first=in.read();}catch(SocketTimeoutException timeout){first=-2;}if(first==-2){/* No new message; timeout checked below. */}else if(first<0)throw new EOFException("RTSP cerrado");else if(first=='$'){int ch=readByte(in),len=(readByte(in)<<8)|readByte(in);byte[] p=readExact(in,len);if(ch==channel){parser.packet(p,p.length);media=System.nanoTime();}}else readResponseFrom(first);}
                    else {DatagramPacket packet=new DatagramPacket(buf,buf.length);rtp.receive(packet);if(packet.getAddress().equals(socket.getInetAddress())){parser.packet(packet.getData(),packet.getLength());media=System.nanoTime();}}
                }catch(SocketTimeoutException timeout){if(interleaved)throw new IOException("Timeout en mitad de un mensaje RTSP/RTP",timeout);}
                if(parser.frames!=prevFrames){prevFrames=parser.frames;receivedFramesAt=System.nanoTime();}
                if(System.nanoTime()-media>10_000_000_000L||System.nanoTime()-receivedFramesAt>15_000_000_000L)throw new IOException("No llegan imágenes completas. Detén la sesión y prueba el otro transporte.");
            }
        } finally { close(); }
    }
    private void openUdpPair(InetAddress addr)throws IOException {Random r=new Random();for(int i=0;i<20;i++){int p=40000+2*r.nextInt(10000);try{rtp=net.udp(addr,p);rtcp=net.udp(addr,p+1);return;}catch(IOException e){if(rtp!=null)rtp.close();if(rtcp!=null)rtcp.close();rtp=rtcp=null;}}throw new IOException("No se pudieron abrir puertos RTP locales");}
    private void send(String method,String target,String extra)throws IOException {String data=method+" "+target+" RTSP/1.0\r\nCSeq: "+(++cseq)+"\r\nUser-Agent: RiberaLive/0.1\r\n"+(session==null?"":"Session: "+session+"\r\n")+extra+"\r\n";out.write(data.getBytes(StandardCharsets.US_ASCII));out.flush();}
    private Response request(String method,String target,String extra)throws IOException{send(method,target,extra);Response r=readResponse();if(r.code!=200)throw new IOException(method+" RTSP "+r.code);return r;}
    private Response readResponse()throws IOException{int first=in.read();if(first<0)throw new EOFException();return readResponseFrom(first);}
    private Response readResponseFrom(int first)throws IOException {String status=line(in,first);String[] fields=status.split(" ",3);if(fields.length<2||!fields[0].startsWith("RTSP/"))throw new IOException("Respuesta RTSP inválida");int code;try{code=Integer.parseInt(fields[1]);}catch(NumberFormatException e){throw new IOException("Estado RTSP inválido");}Map<String,String> headers=new HashMap<>();while(true){String l=line(in,readByte(in));if(l.isEmpty())break;int k=l.indexOf(':');if(k>0)headers.put(l.substring(0,k).toLowerCase(Locale.ROOT),l.substring(k+1).trim());}int n=Integer.parseInt(headers.getOrDefault("content-length","0"));if(n<0||n>65536)throw new IOException("SDP demasiado grande");return new Response(code,headers,new String(readExact(in,n),StandardCharsets.UTF_8));}
    private static String line(InputStream in,int first)throws IOException{ByteArrayOutputStream b=new ByteArrayOutputStream();int c=first;while(c!='\n'){if(c<0)throw new EOFException();if(c!='\r')b.write(c);if(b.size()>8192)throw new IOException("Cabecera demasiado larga");c=in.read();}return b.toString("US-ASCII");}
    static int readByte(InputStream in)throws IOException{int x=in.read();if(x<0)throw new EOFException();return x;}
    static byte[] readExact(InputStream in,int n)throws IOException{byte[] b=new byte[n];int p=0;while(p<n){int got=in.read(b,p,n-p);if(got<0)throw new EOFException();p+=got;}return b;}
    private static final class Response{final int code;final Map<String,String> headers;final String body;Response(int c,Map<String,String> h,String b){code=c;headers=h;body=b;}}
    public static Config parseSdp(String sdp,String base)throws IOException{
        boolean video=false;Map<Integer,String> mappings=new HashMap<>();Map<Integer,String> fmtp=new HashMap<>();String track=null;int pt=-1;
        for(String line:sdp.split("\\r?\\n")){String l=line.trim();if(l.startsWith("m=")){if(video)break;video=l.startsWith("m=video ");}if(!video)continue;if(l.startsWith("a=rtpmap:")){String[] a=l.substring(9).split(" ",2);if(a.length==2)mappings.put(Integer.parseInt(a[0]),a[1]);}if(l.startsWith("a=fmtp:")){String[] a=l.substring(7).split(" ",2);if(a.length==2)fmtp.put(Integer.parseInt(a[0]),a[1]);}if(l.startsWith("a=control:"))track=l.substring(10);}
        for(Map.Entry<Integer,String> e:mappings.entrySet())if(e.getValue().toUpperCase(Locale.ROOT).startsWith("H264/")){pt=e.getKey();break;}
        if(pt<0||track==null||track.equals("*"))throw new IOException("SDP sin pista H.264 compatible");
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("sprop-parameter-sets=([^;\\s]+)").matcher(fmtp.getOrDefault(pt,""));if(!m.find())throw new IOException("SDP sin SPS/PPS");String[] sets=m.group(1).split(",");if(sets.length<2)throw new IOException("SPS/PPS incompletos");
        byte[] s=Base64.getDecoder().decode(sets[0]),p=Base64.getDecoder().decode(sets[1]);if(s.length<4||p.length<1||(s[0]&31)!=7||(p[0]&31)!=8)throw new IOException("SPS/PPS inválidos");
        String resolved=track.startsWith("rtsp://")?track:(base.endsWith("/")?base:base+"/")+track;return new Config(s,p,pt,resolved);
    }
    @Override public void close(){stopping=true;if(out!=null&&session!=null){try{send("TEARDOWN",url,"");}catch(Exception ignored){}}session=null;if(rtp!=null)rtp.close();if(rtcp!=null)rtcp.close();if(socket!=null)try{socket.close();}catch(IOException ignored){}}
}
