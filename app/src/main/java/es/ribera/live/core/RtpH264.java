package es.ribera.live.core;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** RFC 6184: single NAL, STAP-A, FU-A; discard incomplete access units. */
public final class RtpH264 {
    public interface Listener { void frame(Frame f); }
    public static final class Frame {
        public final long pts90k; public final List<byte[]> nals; public final boolean key;
        public Frame(long t,List<byte[]> n,boolean k){pts90k=t;nals=n;key=k;}
        public byte[] annexB(){ByteArrayOutputStream b=new ByteArrayOutputStream(); for(byte[] n:nals){b.write(0);b.write(0);b.write(0);b.write(1);b.write(n,0,n.length);}return b.toByteArray();}
    }
    private final Listener listener; private final int payloadType;
    private int lastSeq=-1; private long rawTs=-1, extended; private boolean broken=false, waitKey=true;
    private List<byte[]> nals=new ArrayList<>(); private ByteArrayOutputStream fu; private int unitBytes;
    public long lostPackets, frames;
    public RtpH264(int pt,Listener l){payloadType=pt;listener=l;}
    private static int u(byte b){return b&255;}
    private void reset(){nals=new ArrayList<>();fu=null;unitBytes=0;broken=false;}
    private void add(byte[] n){if(n.length==0)return;unitBytes+=n.length;if(unitBytes>4*1024*1024){broken=true;return;} nals.add(n);}
    public void packet(byte[] d,int size){
        if(size<12||size>d.length||(u(d[0])>>>6)!=2||(u(d[1])&127)!=payloadType)return;
        int p=12+4*(u(d[0])&15); if(p>size)return;
        if((u(d[0])&16)!=0){if(p+4>size)return;int words=(u(d[p+2])<<8)|u(d[p+3]);p+=4+4*words;}
        int end=size;if((u(d[0])&32)!=0){int pad=u(d[size-1]);if(pad==0||pad>end-p)return;end-=pad;}
        if(p>=end)return;
        int seq=(u(d[2])<<8)|u(d[3]);long ts=((long)u(d[4])<<24)|((long)u(d[5])<<16)|((long)u(d[6])<<8)|u(d[7]);
        if(lastSeq>=0){int delta=(seq-lastSeq)&65535;if(delta==0||delta>32768)return;if(delta!=1){lostPackets+=delta-1;broken=true;waitKey=true;fu=null;}}
        lastSeq=seq;
        if(rawTs<0){rawTs=ts;extended=0;}
        else if(ts!=rawTs){if(!nals.isEmpty()||fu!=null)waitKey=true; int delta=(int)(ts-rawTs); extended+=delta;rawTs=ts;boolean wasBroken=broken;reset();broken=wasBroken;}
        int type=u(d[p])&31;
        if(type>=1&&type<=23){if(fu!=null){broken=true;fu=null;}add(Arrays.copyOfRange(d,p,end));}
        else if(type==24){int pos=p+1;while(pos+2<=end){int len=(u(d[pos])<<8)|u(d[pos+1]);pos+=2;if(len==0||pos+len>end){broken=true;break;}add(Arrays.copyOfRange(d,pos,pos+len));pos+=len;}if(pos!=end)broken=true;}
        else if(type==28&&p+2<end){int h=u(d[p+1]);boolean start=(h&128)!=0,last=(h&64)!=0;if(start){fu=new ByteArrayOutputStream();fu.write((u(d[p])&224)|(h&31));}else if(fu==null)broken=true;if(fu!=null){fu.write(d,p+2,end-p-2);if(fu.size()>4*1024*1024){broken=true;fu=null;}else if(last){add(fu.toByteArray());fu=null;}}}
        else broken=true;
        if((u(d[1])&128)!=0){boolean key=false,vcl=false;for(byte[] n:nals){int t=n[0]&31;key|=t==5;vcl|=(t>=1&&t<=5);}if(!broken&&fu==null&&vcl&&(!waitKey||key)){waitKey=false;frames++;listener.frame(new Frame(extended,new ArrayList<>(nals),key));}else if(broken||fu!=null){waitKey=true;}reset();}
    }
}
