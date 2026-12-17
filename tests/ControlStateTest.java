package es.ribera.live.core;
public class ControlStateTest{
    static void check(boolean ok,String name){if(!ok)throw new AssertionError(name);}
    public static void main(String[] args){
        check(ControlState.canPreview(false,false,false),"Idle preview");
        check(ControlState.canEmit(false,false,false,false,false),"Idle emit");
        check(!ControlState.canEmit(true,false,false,false,false),"Preview connecting");
        check(ControlState.canEmit(true,true,false,false,false),"Preview ready -> emit");
        check(!ControlState.canPreview(true,false,false),"No parallel RTSP");
        check(!ControlState.canEmit(true,true,true,false,false),"No parallel broadcast");
        check(!ControlState.canEmit(true,true,false,true,false),"Pending request");
        check(!ControlState.canEmit(true,true,false,false,true),"Stopping");
        check(ControlState.canStop(true,false),"Can stop active service");
        check(!ControlState.canStop(true,true),"Stop already requested");
        check(ControlState.canEmit(false,false,false,false,false),"Retry after stop/error");
        System.out.println("OK: 11 tests de controles (reposo, vista previa, emisión, detención y reintento).");
    }
}
