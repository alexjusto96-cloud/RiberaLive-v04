package es.ribera.live.core;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
/** Integration test: FFmpeg receiver is killed, restarted, and receives a new keyframe timeline. */
public final class RtmpReconnectTest {
    private static final String URL="rtmp://127.0.0.1:19351/live2";
    static void check(boolean b,String m){if(!b)throw new AssertionError(m);}
    static List<RtpH264.Frame> frames(byte[] data,List<byte[]> sets){
        List<byte[]> units=new ArrayList<>();int begin=-1;
        for(int i=0;i+3<data.length;i++){int len=data[i]==0&&data[i+1]==0&&data[i+2]==1?3:(data[i]==0&&data[i+1]==0&&data[i+2]==0&&data[i+3]==1?4:0);if(len>0){if(begin>=0&&i>begin)units.add(Arrays.copyOfRange(data,begin,i));begin=i+len;i+=len-1;}}
        if(begin>=0)units.add(Arrays.copyOfRange(data,begin,data.length));
        List<RtpH264.Frame> frames=new ArrayList<>();List<byte[]> frame=new ArrayList<>();boolean key=false,has=false;byte[] s=null,p=null;
        for(byte[] n:units){int type=n[0]&31;if(type==9&&has){frames.add(new RtpH264.Frame(frames.size()*3000L,new ArrayList<>(frame),key));frame.clear();key=false;has=false;}
            if(type==7&&s==null)s=n;if(type==8&&p==null)p=n;frame.add(n);key|=type==5;has|=type>=1&&type<=5;}
        if(has)frames.add(new RtpH264.Frame(frames.size()*3000L,frame,key));sets.add(s);sets.add(p);return frames;
    }
    static Process receiver(Path dir,String name)throws Exception{
        Process p=new ProcessBuilder("ffmpeg","-hide_banner","-loglevel","warning","-listen","1","-i",URL+"/test","-c","copy","-y",dir.resolve(name+".flv").toString())
            .redirectErrorStream(true).redirectOutput(dir.resolve(name+".log").toFile()).start();Thread.sleep(700);return p;
    }
    static RtmpPublisher publisher(CountDownLatch lost,List<byte[]> sets)throws IOException{
        int[] wh=H264Sps.dimensions(sets.get(0));
        RtmpPublisher p=new RtmpPublisher((h,port,tls)->new Socket(h,port),why->lost.countDown());
        p.connect(URL,"test",wh[0],wh[1],sets.get(0),sets.get(1));return p;
    }
    public static void main(String[] args)throws Exception{
        Path dir=Path.of(args[1]);Files.createDirectories(dir);List<byte[]> sets=new ArrayList<>();List<RtpH264.Frame> frames=frames(Files.readAllBytes(Path.of(args[0])),sets);
        check(frames.size()>=100&&sets.get(0)!=null&&sets.get(1)!=null,"expected H264 test sample");
        Process first=null,second=null;RtmpPublisher p=null,q=null;
        try{
            CountDownLatch lost=new CountDownLatch(1);
            first=receiver(dir,"first");p=publisher(lost,sets);
            for(int i=0;i<40;i++)p.video(frames.get(i),i*1000L/30);
            first.destroyForcibly();first.waitFor(5,TimeUnit.SECONDS);
            check(lost.await(5,TimeUnit.SECONDS),"disconnect should be reported");p.close();p=null;
            second=receiver(dir,"second");q=publisher(new CountDownLatch(1),sets);
            LiveFrameGate gate=new LiveFrameGate();int count=0;
            for(int i=45;i<frames.size();i++){long ts=gate.timestamp(frames.get(i));if(ts<0)continue;if(count==0)check(frames.get(i).key&&ts==0,"new publish must start at IDR / zero");q.video(frames.get(i),ts);count++;}
            check(count>=30,"second publish has video");Thread.sleep(500);q.close();q=null;
            second.waitFor(5,TimeUnit.SECONDS);
            System.out.println("OK: servidor RTMP desconectado y restablecido; segundo envío de "+count+" fotogramas desde IDR.");
        }finally{if(p!=null)p.close();if(q!=null)q.close();if(first!=null&&first.isAlive())first.destroyForcibly();if(second!=null&&second.isAlive())second.destroyForcibly();}
    }
}
