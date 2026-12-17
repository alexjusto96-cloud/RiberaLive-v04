package es.ribera.live.core;
import java.nio.file.*;
import java.util.*;
import java.net.*;
import java.io.*;
public class RtmpTest {
 public static void main(String[] args)throws Exception{
    byte[] data=Files.readAllBytes(Path.of(args[0]));List<byte[]> nals=new ArrayList<>();int begin=-1;
    for(int i=0;i+3<data.length;i++){int len=data[i]==0&&data[i+1]==0&&data[i+2]==1?3:(data[i]==0&&data[i+1]==0&&data[i+2]==0&&data[i+3]==1?4:0);if(len>0){if(begin>=0&&i>begin)nals.add(Arrays.copyOfRange(data,begin,i));begin=i+len;i+=len-1;}}if(begin>=0)nals.add(Arrays.copyOfRange(data,begin,data.length));
    byte[] s=null,p=null;for(byte[] n:nals){if((n[0]&31)==7)s=n;if((n[0]&31)==8)p=n;}if(s==null||p==null)throw new IOException("No SPS/PPS");
    int[] wh=H264Sps.dimensions(s);RtmpPublisher pub=new RtmpPublisher((host,port,tls)->new Socket(host,port),System.err::println);
    pub.connect("rtmp://127.0.0.1:19350/live2","test",wh[0],wh[1],s,p);
    List<byte[]> frame=new ArrayList<>();long ts=0;boolean key=false,has=false;int count=0;
    for(byte[] n:nals){int type=n[0]&31;if(type==9&&has){pub.video(new RtpH264.Frame(ts*90,new ArrayList<>(frame),key),ts);count++;ts=count*1000L/30;frame.clear();key=false;has=false;}
        frame.add(n);if(type==5)key=true;if(type>=1&&type<=5)has=true;}
    if(has){pub.video(new RtpH264.Frame(ts*90,frame,key),ts);count++;}
    Thread.sleep(500);pub.close();System.out.println("OK: RTMP "+count+" fotogramas de prueba enviados");
 }
}
