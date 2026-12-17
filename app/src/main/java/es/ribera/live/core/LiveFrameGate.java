package es.ribera.live.core;

/** One instance per RTMP connection: start at a fresh IDR, never reuse previous bytes/timestamps. */
public final class LiveFrameGate {
    public static final long WAIT_KEY=-1, REORDERED=-2;
    private long first=Long.MIN_VALUE,last=Long.MIN_VALUE;
    public long timestamp(RtpH264.Frame frame){
        if(first==Long.MIN_VALUE){
            if(!frame.key)return WAIT_KEY;
            first=frame.pts90k;last=first;return 0;
        }
        if(frame.pts90k<last)return REORDERED;
        last=frame.pts90k;return (last-first)/90;
    }
}
