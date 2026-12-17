package es.ribera.live.core;
import java.util.Collections;
public final class ReconnectTest {
    static void check(boolean value,String name){if(!value)throw new AssertionError(name);}
    static RtpH264.Frame frame(long pts,boolean key){return new RtpH264.Frame(pts,Collections.singletonList(new byte[]{(byte)(key?0x65:0x41),1}),key);}
    public static void main(String[] args){
        ReconnectPolicy p=new ReconnectPolicy(true);
        check(p.afterFailure(1000)==2000,"first retry");
        check(p.afterFailure(3000)==4000,"second retry");
        check(p.afterFailure(7000)==8000,"third retry");
        check(p.afterFailure(15000)==15000,"bounded backoff");
        check(p.afterFailure(30000)==15000,"backoff ceiling");
        check(p.afterFailure(300999)==1,"retry bounded by limit");
        check(p.expired(301000)&&p.afterFailure(301000)==-1,"five minute limit");
        p.healthy();
        check(!p.expired(999999)&&p.afterFailure(999999)==2000,"healthy recovery resets window");
        check(new ReconnectPolicy(false).afterFailure(0)==-1,"disabled mode");
        LiveFrameGate first=new LiveFrameGate();
        check(first.timestamp(frame(90000,false))==LiveFrameGate.WAIT_KEY,"drop non-key before publish");
        check(first.timestamp(frame(93000,true))==0,"start at fresh key");
        check(first.timestamp(frame(96000,false))==33,"relative timestamps");
        check(first.timestamp(frame(95000,false))==LiveFrameGate.REORDERED,"detect reordering");
        LiveFrameGate second=new LiveFrameGate();
        check(second.timestamp(frame(800000,false))==LiveFrameGate.WAIT_KEY,"no stale non-key after reconnect");
        check(second.timestamp(frame(810000,true))==0,"new connection resets PTS");
        check(second.timestamp(frame(813000,false))==33,"new PTS timeline");
        System.out.println("OK: 16 pruebas de reconexión, límite, backoff y nuevo fotograma clave.");
    }
}
