package es.ribera.live;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import android.view.Surface;
import es.ribera.live.core.*;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class LiveService extends Service {
    static final String START="es.ribera.live.START", STOP="es.ribera.live.STOP";
    static volatile boolean running=false, usingLogos=true, usingReconnect=true, broadcasting=false, previewReady=false, stoppingSession=false;
    static volatile String status="Preparado", detail="Conecta el Wi-Fi de la GA200", resolution="—";
    static volatile long frames=0, lost=0, sent=0, reconnections=0;
    private static final String CHANNEL="live";
    private volatile Session session;
    private volatile Surface surface;
    private final Handler main=new Handler(Looper.getMainLooper());
    final class LocalBinder extends Binder { LiveService service(){return LiveService.this;} }
    private final LocalBinder binder=new LocalBinder();
    @Override public IBinder onBind(Intent intent){return binder;}
    void setSurface(Surface s){surface=s;Session x=session;if(x!=null){x.preview.surface(s);OverlayEncoder o=x.overlay;if(o!=null)o.surface(s);}}
    @Override public void onCreate(){super.onCreate();NotificationManager nm=getSystemService(NotificationManager.class);nm.createNotificationChannel(new NotificationChannel(CHANNEL,"Emisión de vídeo",NotificationManager.IMPORTANCE_LOW));}
    @Override public int onStartCommand(Intent i,int flags,int id){
        if(i==null)return START_NOT_STICKY;
        if(STOP.equals(i.getAction())){if(session!=null)session.cancel();else stopSelf();return START_NOT_STICKY;}
        if(!START.equals(i.getAction()))return START_NOT_STICKY;
        boolean broadcast=i.getBooleanExtra("broadcast",false), mic=broadcast&&i.getBooleanExtra("mic",false);
        if(session!=null){
            // A preview can become a broadcast without opening a second RTSP session.
            if(broadcast&&previewReady&&!broadcasting&&!stoppingSession){
                String endpoint=i.getStringExtra("endpoint"),key=i.getStringExtra("key");
                if(endpoint==null||!endpoint.startsWith("rtmps://")||key==null||key.trim().isEmpty()){
                    update("Cámara conectada","Introduce un servidor RTMPS y una clave válidos.");return START_NOT_STICKY;
                }
                try{foreground(mic);session.promote(endpoint,key,mic,i.getBooleanExtra("reconnect",true));}
                catch(Exception e){update("Cámara conectada","No se pudo iniciar la emisión. Revisa los permisos del micrófono.");}
            }
            return START_NOT_STICKY;
        }
        usingLogos=i.getBooleanExtra("logos",true);usingReconnect=i.getBooleanExtra("reconnect",true);broadcasting=broadcast;previewReady=false;stoppingSession=false;
        frames=lost=sent=reconnections=0;resolution="—";status="Conectando";detail="Preparando la conexión";running=true;
        try{
            foreground(mic);
            Session x=new Session(broadcast,i.getBooleanExtra("tcp",false),mic,usingLogos,usingReconnect,i.getStringExtra("endpoint"),i.getStringExtra("key"));
            session=x;x.preview.surface(surface);new Thread(x,"RTSP GA200").start();
        }catch(Exception e){running=false;broadcasting=false;previewReady=false;stoppingSession=false;status="Error";detail="Android no permitió iniciar el servicio. Revisa los permisos.";stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
        return START_NOT_STICKY;
    }
    private void foreground(boolean mic){
        int types=ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE|(mic?ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE:0);
        if(Build.VERSION.SDK_INT>=29)startForeground(1,notification(),types);else startForeground(1,notification());
    }
    private Notification notification(){
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,LiveService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_ribera).setContentTitle("Ribera Live · "+status).setContentText(detail).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).addAction(new Notification.Action.Builder(null,"Detener",stop).build()).build();
    }
    private void update(String s,String d){status=s;detail=d;main.post(()->{if(running)getSystemService(NotificationManager.class).notify(1,notification());});}
    @Override public void onDestroy(){if(session!=null)session.cancel();super.onDestroy();}
    private static final class Packet{
        final RtpH264.Frame video;final byte[] audio;final long time;final boolean config;
        Packet(RtpH264.Frame v,long t){video=v;audio=null;time=t;config=false;}
        Packet(byte[] a,long t,boolean c){video=null;audio=a;time=t;config=c;}
    }
    private final class Session implements Runnable,RtspClient.Callback{
        final boolean tcp,logos;
        volatile boolean broadcast,mic,autoReconnect;
        volatile String endpoint,key,error;
        final AtomicBoolean stopping=new AtomicBoolean();
        final Preview preview=new Preview();
        volatile RtspClient rtsp;
        volatile NetworkRouter router;
        volatile OverlayEncoder overlay;
        volatile Attempt activeAttempt;
        volatile Thread writer;
        Thread overlayThread;
        volatile byte[] outputSps,outputPps;
        int[] size;
        Session(boolean b,boolean t,boolean m,boolean l,boolean r,String e,String k){broadcast=b;tcp=t;mic=m;logos=l;autoReconnect=r;endpoint=e;key=k;}
        private void update(String s,String d){if(session==this&&(!stopping.get()||"Deteniendo".equals(s)))LiveService.this.update(s,d);}
        void fail(String why){if(stopping.compareAndSet(false,true)){stoppingSession=true;error=why;update("Deteniendo",why);stopWorkers();}}
        void cancel(){if(stopping.compareAndSet(false,true)){stoppingSession=true;update("Deteniendo","Cerrando la sesión de cámara");stopWorkers();}}
        private void stopWorkers(){
            OverlayEncoder o=overlay;if(o!=null)o.stop();
            RtspClient r=rtsp;if(r!=null)r.requestStop();
            Attempt a=activeAttempt;if(a!=null)a.abort("Sesión finalizada");
            NetworkRouter n=router;if(n!=null)n.close();
            Thread thread=writer;if(thread!=null&&thread!=Thread.currentThread())thread.interrupt();
        }
        void promote(String e,String k,boolean m,boolean reconnect){
            if(stopping.get()||broadcast||!previewReady)return;
            endpoint=e;key=k;mic=m;autoReconnect=reconnect;usingReconnect=reconnect;
            broadcast=true;broadcasting=true;previewReady=false;
            update("Conectando a YouTube","Conservando la conexión de cámara · preparando emisión");
        }
        void previewFrameReady(){
            if(!broadcast&&!previewReady&&!stopping.get()){
                previewReady=true;
                update("Cámara conectada",logos?"Previsualización con los dos logos · preparada para emitir":"Previsualización local · preparada para emitir");
            }
        }
        @Override public void run(){
            PowerManager.WakeLock wake=null;
            try{
                if(broadcast&&(endpoint==null||!endpoint.startsWith("rtmps://")||key==null||key.trim().isEmpty()))throw new IOException("Introduce el servidor RTMPS y la clave de emisión.");
                PowerManager pm=getSystemService(PowerManager.class);wake=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"RiberaLive:session");wake.acquire();
                router=new NetworkRouter(LiveService.this);
                if(stopping.get())return;
                android.net.Network wifi=router.cameraNetwork();
                update("Conectando","Abriendo RTSP por "+(tcp?"TCP":"UDP"));
                rtsp=new RtspClient(router.cameraIo(wifi),RtspClient.CAMERA_URL,tcp,this);
                if(!stopping.get())rtsp.run();
            }catch(Exception e){if(!stopping.get())fail(e instanceof IOException&&e.getMessage()!=null?e.getMessage():"No se pudo completar la sesión.");}
            finally{
                stopping.set(true);stoppingSession=true;stopWorkers();
                if(rtsp!=null)rtsp.close();preview.close();
                if(overlayThread!=null){try{overlayThread.join(2000);}catch(InterruptedException ignored){Thread.currentThread().interrupt();}}
                Thread t=writer;if(t!=null&&t!=Thread.currentThread()){try{t.join(2000);}catch(InterruptedException ignored){Thread.currentThread().interrupt();}}
                if(wake!=null&&wake.isHeld())wake.release();
                main.post(()->{if(session==this){session=null;running=false;broadcasting=false;previewReady=false;stoppingSession=false;status=error==null?"Detenido":"Error";detail=error==null?"Sesión cerrada":error;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}});
            }
        }
        @Override public void configured(RtspClient.Config c)throws IOException{
            try{size=H264Sps.dimensions(c.sps);}catch(RuntimeException e){throw new IOException("No se pudo interpretar la resolución H.264");}
            resolution=size[0]+" × "+size[1];
            if(logos){
                update("Preparando logos","Configurando decodificador y codificador H.264 del móvil");
                overlay=new OverlayEncoder(LiveService.this,c,size,new OverlayEncoder.Output(){
                    public void config(byte[] s,byte[] p){outputSps=s;outputPps=p;}
                    public void frame(RtpH264.Frame f){if(stopping.get())return;if(broadcast)transmit(f);else previewFrameReady();}
                    public void failure(String reason){fail(reason);}
                });overlay.surface(surface);overlayThread=new Thread(overlay,"Composición de logos");overlayThread.start();
            }else{outputSps=c.sps;outputPps=c.pps;preview.configure(c,size);update("Esperando imagen","H.264 recibido; esperando el primer fotograma clave");}
        }
        @Override public void frame(RtpH264.Frame f){
            if(stopping.get())return;frames++;if(rtsp!=null)lost=rtsp.lost();
            if(logos){OverlayEncoder o=overlay;if(o!=null&&!o.submit(f)&&!stopping.get())fail("El móvil no mantiene el ritmo de la composición con logos. Prueba el modo directo.");return;}
            preview.frame(f);
            if(broadcast)transmit(f);else previewFrameReady();
        }
        void transmit(RtpH264.Frame f){
            if(stopping.get()||outputSps==null||outputPps==null)return;
            // The camera thread never waits for the mobile network or the publisher.
            if(writer==null)synchronized(this){if(writer==null&&!stopping.get()){writer=new Thread(this::publish,"RTMPS emisión");writer.start();}}
            Attempt a=activeAttempt;if(a!=null)a.acceptVideo(f);
        }
        private final class Attempt {
            final ArrayBlockingQueue<Packet> queue=new ArrayBlockingQueue<>(180);
            final LiveFrameGate gate=new LiveFrameGate();
            final AtomicBoolean aborted=new AtomicBoolean();
            volatile RtmpPublisher publisher;
            volatile AudioEncoder audio;
            volatile boolean accepting,connected;
            volatile String reason;
            volatile long lastProgress=System.nanoTime(),baseWall;
            long firstSent=0;
            Thread audioThread,watchdog;
            void abort(String why){
                if(aborted.compareAndSet(false,true)){
                    reason=why;accepting=false;queue.clear();
                    // Close the underlying TCP socket first: it also interrupts blocked TLS writes.
                    NetworkRouter n=router;if(n!=null&&activeAttempt==this)n.abortInternet();
                    RtmpPublisher p=publisher;if(p!=null)p.close();
                }
            }
            void offer(Packet p){
                if(!aborted.get()&&!stopping.get()&&!queue.offer(p))abort("La salida móvil no mantiene el ritmo del vídeo");
            }
            void acceptVideo(RtpH264.Frame f){
                if(!accepting||aborted.get()||stopping.get())return;
                long timestamp=gate.timestamp(f);
                if(timestamp==LiveFrameGate.WAIT_KEY)return;
                if(timestamp==LiveFrameGate.REORDERED){fail("El vídeo presenta fotogramas reordenados, incompatibles con la temporización de esta versión.");return;}
                if(baseWall==0)baseWall=System.nanoTime();
                offer(new Packet(f,timestamp));
            }
            void startWatchdog(){
                watchdog=new Thread(()->{
                    while(!aborted.get()&&!stopping.get()){
                        long limit=connected?12_000_000_000L:30_000_000_000L;
                        if(System.nanoTime()-lastProgress>limit){abort(connected?"La emisión dejó de avanzar":"El servidor no responde");return;}
                        try{Thread.sleep(500);}catch(InterruptedException e){return;}
                    }
                },"Vigilancia RTMPS");watchdog.start();
            }
            void startAudio(){
                audio=new AudioEncoder(mic,Math.max(0,(System.nanoTime()-baseWall)/1_000_000L),new AudioEncoder.Output(){
                    public void config(byte[] b){offer(new Packet(b,0,true));}
                    public void frame(byte[] b,long ms){offer(new Packet(b,ms,false));}
                    public void failure(String why){if(!aborted.get()&&!stopping.get())fail(why);}
                });
                audioThread=new Thread(audio,"Audio AAC");audioThread.start();
            }
            void cleanup(){
                abort("Cierre del intento");
                if(audio!=null)audio.stop();
                if(audioThread!=null){audioThread.interrupt();try{audioThread.join(1500);}catch(InterruptedException ignored){Thread.currentThread().interrupt();}}
                if(watchdog!=null){watchdog.interrupt();try{watchdog.join(1000);}catch(InterruptedException ignored){Thread.currentThread().interrupt();}}
                queue.clear();
            }
        }
        void publish(){
            ReconnectPolicy policy=new ReconnectPolicy(autoReconnect);
            boolean everSent=false;
            try{router.requestCellular();}catch(Exception e){if(!stopping.get())fail("No se pudo solicitar la red móvil. Comprueba los datos 4G/5G.");return;}
            while(!stopping.get()){
                if(policy.expired(SystemClock.elapsedRealtime())){fail("No se pudo recuperar la emisión después de 5 minutos. Comprueba YouTube y la cobertura.");return;}
                Attempt a=new Attempt();activeAttempt=a;
                String why="Se perdió la conexión RTMPS";
                boolean retry=true;
                try{
                    update(everSent?"Reconectando":"Conectando a YouTube","Esperando conexión móvil · la cámara permanece activa");
                    router.requestCellular();router.awaitCellular();
                    if(stopping.get())return;
                    a.publisher=new RtmpPublisher((host,port,tls)->router.internetSocket(host,port,tls,()->a.aborted.get()||stopping.get()),new RtmpPublisher.Events(){
                        public void failed(String reason){a.abort(reason);}
                        public void rejected(String reason){if(!a.aborted.get()&&!stopping.get())fail(reason);}
                    });
                    a.lastProgress=System.nanoTime();a.startWatchdog();
                    update(everSent?"Reconectando":"Conectando a YouTube","Abriendo sesión RTMPS");
                    a.publisher.connect(endpoint.trim(),key.trim(),size[0],size[1],outputSps,outputPps);
                    if(a.aborted.get()||stopping.get())throw new IOException("Conexión cerrada");
                    a.lastProgress=System.nanoTime();a.connected=true;a.accepting=true;
                    update(everSent?"Reconectando":"Conectando a YouTube","Servidor aceptado · esperando un fotograma clave nuevo");
                    while(!stopping.get()&&!a.aborted.get()){
                        Packet data=a.queue.poll(500,TimeUnit.MILLISECONDS);if(data==null)continue;
                        if(data.video!=null){
                            a.publisher.video(data.video,data.time);
                            if(a.aborted.get()||stopping.get())break;
                            sent++;a.lastProgress=System.nanoTime();
                            if(a.firstSent==0){
                                a.firstSent=a.lastProgress;if(everSent)reconnections++;everSent=true;
                                update("Emitiendo",logos?"Señal con logos · verifica YouTube Studio":"Señal directa · verifica YouTube Studio");
                                a.startAudio();
                            }
                            if(a.lastProgress-a.firstSent>=10_000_000_000L)policy.healthy();
                        }else if(data.config){a.publisher.audioConfig(data.audio);}else a.publisher.audio(data.audio,data.time);
                    }
                    if(a.reason!=null)why=a.reason;
                }catch(RtmpPublisher.Rejected e){retry=false;why=e.getMessage();}
                catch(InterruptedException e){Thread.currentThread().interrupt();retry=false;}
                catch(Exception e){if(a.reason!=null)why=a.reason;}
                finally{a.cleanup();if(activeAttempt==a)activeAttempt=null;}
                if(stopping.get())return;
                if(!retry){fail(why);return;}
                long delay=policy.afterFailure(SystemClock.elapsedRealtime());
                if(delay<0){fail(autoReconnect?"No se pudo recuperar la emisión. Comprueba la cobertura y YouTube.":why);return;}
                update("Reconectando",why+" · reintento en "+((delay+999)/1000)+" s. La cámara sigue conectada.");
                try{Thread.sleep(delay);}catch(InterruptedException e){Thread.currentThread().interrupt();return;}
            }
        }
    }
}
