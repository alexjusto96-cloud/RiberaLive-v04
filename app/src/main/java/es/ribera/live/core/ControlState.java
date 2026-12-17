package es.ribera.live.core;

/** UI policy: a local preview is not a broadcast and must not lock emission credentials. */
public final class ControlState {
    private ControlState() {}
    public static boolean canPreview(boolean running, boolean pending, boolean stopping) {
        return !running && !pending && !stopping;
    }
    public static boolean canEmit(boolean running, boolean ready, boolean broadcasting, boolean pending, boolean stopping) {
        return !pending && !stopping && !broadcasting && (!running || ready);
    }
    public static boolean canStop(boolean running, boolean stopping) {
        return running && !stopping;
    }
}
