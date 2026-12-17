package es.ribera.live.core;

/** Back off during transient failures; stop attempting after five minutes without a stable recovery. */
public final class ReconnectPolicy {
    private static final long LIMIT_MS=300_000;
    private static final long[] DELAYS={2000,4000,8000,15000};
    private final boolean enabled;
    private int failures;
    private long firstFailure=-1;
    public ReconnectPolicy(boolean enabled){this.enabled=enabled;}
    public long afterFailure(long nowMs){
        if(!enabled)return -1;
        if(firstFailure<0)firstFailure=nowMs;
        long remaining=LIMIT_MS-(nowMs-firstFailure);
        if(remaining<=0)return -1;
        long delay=DELAYS[Math.min(failures,DELAYS.length-1)];
        failures++;
        return Math.min(delay,remaining);
    }
    public boolean expired(long nowMs){return firstFailure>=0&&nowMs-firstFailure>=LIMIT_MS;}
    public void healthy(){failures=0;firstFailure=-1;}
}
