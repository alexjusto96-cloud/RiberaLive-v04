package es.ribera.live;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.text.method.HideReturnsTransformationMethod;
import android.view.inputmethod.InputMethodManager;
import android.view.*;
import android.widget.*;
import java.net.URI;
import es.ribera.live.core.ControlState;

public final class MainActivity extends Activity {
    private static final int BG=0xff101b20, CARD=0xff1a2c32, FG=0xffe6f4f3, MUTED=0xffa5bcc0, TEAL=0xff00b99f;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private LiveService service;private boolean bound, pending, visible, revealKey;
    private Surface surface;private SurfaceView view;
    private TextView state,detail,metrics;private EditText endpoint,key;private Switch transport,microphone,logos,reconnect;private Button preview,start,stop;
    private final ServiceConnection connection=new ServiceConnection(){
        public void onServiceConnected(ComponentName n,IBinder b){service=((LiveService.LocalBinder)b).service();service.setSurface(surface);}
        public void onServiceDisconnected(ComponentName n){service=null;}
    };
    private final Runnable refresh=new Runnable(){public void run(){refreshUi();if(visible)handler.postDelayed(this,450);}};
    private void refreshUi(){
        changeText(state,LiveService.status);changeText(detail,LiveService.detail);
        changeText(metrics,LiveService.resolution+"    ·    "+LiveService.frames+" fotogramas    ·    "+LiveService.lost+" RTP perdidos\n"+LiveService.sent+" fotogramas enviados · "+LiveService.reconnections+" reconexiones");
        boolean active=LiveService.running, stopping=LiveService.stoppingSession, broadcasting=LiveService.broadcasting;
        boolean canEmit=ControlState.canEmit(active,LiveService.previewReady,broadcasting,pending,stopping);
        enabled(preview,ControlState.canPreview(active,pending,stopping));enabled(start,canEmit);enabled(stop,ControlState.canStop(active,stopping));
        enabled(microphone,!pending&&!broadcasting&&!stopping);enabled(reconnect,!pending&&!broadcasting&&!stopping);
        if(broadcasting&&reconnect.isChecked()!=LiveService.usingReconnect)reconnect.setChecked(LiveService.usingReconnect);
        enabled(transport,!active&&!pending);enabled(logos,!active&&!pending);
        // Keep the text fields editable. The current broadcast uses its own immutable copy.
        if(active&&logos.isChecked()!=LiveService.usingLogos)logos.setChecked(LiveService.usingLogos);
        changeText(preview,active?"Cámara activa":"Ver cámara");
        changeText(start,broadcasting?"Emisión iniciada / conectando":stopping?"Deteniendo…":"Emitir a YouTube");
        changeText(stop,stopping?"Cerrando sesión…":"Detener sesión");
    }
    private static void changeText(TextView view,CharSequence value){if(!android.text.TextUtils.equals(view.getText(),value))view.setText(value);}
    private static void enabled(View view,boolean enabled){if(view.isEnabled()!=enabled)view.setEnabled(enabled);if(view instanceof Button)view.setAlpha(enabled?1f:.45f);}
    @Override public void onCreate(Bundle b){super.onCreate(b);getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setBackgroundColor(BG);LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(18),dp(18),dp(18),dp(28));scroll.addView(root);
        LinearLayout brand=new LinearLayout(this);brand.setOrientation(LinearLayout.HORIZONTAL);brand.setGravity(Gravity.CENTER_VERTICAL);brand.setBackground(shape(0xffffffff));brand.setPadding(dp(9),dp(8),dp(9),dp(8));
        ImageView eventLogo=new ImageView(this);eventLogo.setImageResource(R.drawable.logo_ribera);eventLogo.setScaleType(ImageView.ScaleType.FIT_CENTER);eventLogo.setContentDescription("Ribera en Marcha 2026");brand.addView(eventLogo,new LinearLayout.LayoutParams(0,dp(100),1));
        ImageView schoolLogo=new ImageView(this);schoolLogo.setImageResource(R.drawable.logo_irc);schoolLogo.setScaleType(ImageView.ScaleType.FIT_CENTER);schoolLogo.setContentDescription("Logotipo IRC");LinearLayout.LayoutParams logoParams=new LinearLayout.LayoutParams(dp(64),dp(64));logoParams.setMarginStart(dp(14));brand.addView(schoolLogo,logoParams);root.addView(brand,new LinearLayout.LayoutParams(-1,-2));space(root,8);
        TextView title=label("Ribera Live",25,FG);title.setTypeface(null,Typeface.BOLD);root.addView(title);
        root.addView(label("WOLFANG GA200 · retransmisión",14,MUTED));space(root,12);
        FrameLayout video=new FrameLayout(this){@Override protected void onMeasure(int w,int h){int width=MeasureSpec.getSize(w);super.onMeasure(w,MeasureSpec.makeMeasureSpec(width*9/16,MeasureSpec.EXACTLY));}};video.setBackgroundColor(Color.BLACK);
        view=new SurfaceView(this);video.addView(view,new FrameLayout.LayoutParams(-1,-1));root.addView(video,new LinearLayout.LayoutParams(-1,-2));view.getHolder().addCallback(new SurfaceHolder.Callback(){
            public void surfaceCreated(SurfaceHolder h){surface=h.getSurface();if(service!=null)service.setSurface(surface);}
            public void surfaceChanged(SurfaceHolder h,int format,int w,int height){surface=h.getSurface();if(service!=null)service.setSurface(surface);}
            public void surfaceDestroyed(SurfaceHolder h){surface=null;if(service!=null)service.setSurface(null);}
        });space(root,12);
        LinearLayout info=panel(root);state=label("Preparado",21,TEAL);state.setTypeface(null,Typeface.BOLD);info.addView(state);detail=label("Conecta el Wi-Fi de la GA200",14,FG);info.addView(detail);space(info,8);metrics=label("—",13,MUTED);info.addView(metrics);
        space(root,14);LinearLayout cam=panel(root);cam.addView(label("Conexión de cámara",18,FG));cam.addView(label("192.168.1.1 · RTSP H.264",13,MUTED));transport=new Switch(this);transport.setText("Usar RTP sobre TCP (alternativa)");transport.setTextColor(FG);cam.addView(transport);logos=new Switch(this);logos.setText("Incrustar logos en el vídeo");logos.setTextColor(FG);logos.setChecked(true);cam.addView(logos);cam.addView(label("Activa la composición de Ribera en Marcha e IRC. Desactívala para usar el vídeo directo de la cámara.",13,MUTED));space(cam,8);preview=button("Ver cámara",TEAL,BG);cam.addView(preview);preview.setOnClickListener(v->launch(false));
        space(root,14);LinearLayout output=panel(root);output.addView(label("YouTube Live",18,FG));output.addView(label("Servidor RTMPS",13,MUTED));endpoint=field("rtmps://a.rtmps.youtube.com:443/live2",false);output.addView(endpoint);output.addView(label("Clave de emisión (YouTube Studio)",13,MUTED));key=field("",true);key.setHint("Introduce tu clave privada");key.setSaveEnabled(false);key.setSelectAllOnFocus(true);output.addView(key);
        LinearLayout keyActions=new LinearLayout(this);keyActions.setOrientation(LinearLayout.HORIZONTAL);
        Button showKey=button("Mostrar clave",0xff30464d,FG),clearKey=button("Borrar",0xff30464d,FG);
        LinearLayout.LayoutParams left=new LinearLayout.LayoutParams(0,dp(48),1);left.setMarginEnd(dp(6));
        keyActions.addView(showKey,left);keyActions.addView(clearKey,new LinearLayout.LayoutParams(0,dp(48),1));output.addView(keyActions);
        showKey.setOnClickListener(v->{revealKey=!revealKey;key.setTransformationMethod(revealKey?HideReturnsTransformationMethod.getInstance():PasswordTransformationMethod.getInstance());key.setSelection(key.length());showKey.setText(revealKey?"Ocultar clave":"Mostrar clave");});
        clearKey.setOnClickListener(v->{key.setText("");key.requestFocus();((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(key,InputMethodManager.SHOW_IMPLICIT);});
        output.addView(label("La clave se puede editar en cualquier momento. Los cambios se aplican al iniciar una nueva emisión.",12,MUTED));
        microphone=new Switch(this);microphone.setText("Micrófono del móvil (opcional)");microphone.setTextColor(FG);output.addView(microphone);output.addView(label("Sin micrófono se envía audio silencioso. No se guarda ningún vídeo.",13,MUTED));space(output,8);
        reconnect=new Switch(this);reconnect.setText("Reconexión automática a YouTube");reconnect.setTextColor(FG);reconnect.setChecked(true);output.addView(reconnect);output.addView(label("Si se pierde la red móvil, recupera el directo sin reiniciar la cámara. Hasta 5 minutos de reintentos.",13,MUTED));space(output,8);
        start=button("Emitir a YouTube",0xffe63946,Color.WHITE);output.addView(start);start.setOnClickListener(v->confirmStream());
        space(root,10);stop=button("Detener sesión",0xff30464d,FG);root.addView(stop);stop.setOnClickListener(v->{pending=false;stop.setEnabled(false);startService(new Intent(this,LiveService.class).setAction(LiveService.STOP));});
        space(root,12);root.addView(label("Primero prueba solo la cámara. Después realiza un ensayo privado de YouTube. No manipules el teléfono mientras circulas.",13,MUTED));setContentView(scroll);
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},10);
    }
    private void confirmStream(){
        if(!ControlState.canEmit(LiveService.running,LiveService.previewReady,LiveService.broadcasting,pending,LiveService.stoppingSession))return;
        try{URI u=URI.create(endpoint.getText().toString().trim());if(!"rtmps".equals(u.getScheme())||u.getHost()==null||u.getPath()==null||u.getPath().length()<2||key.getText().toString().trim().isEmpty())throw new Exception();}
        catch(Exception e){new AlertDialog.Builder(this).setMessage("Introduce un servidor RTMPS válido y la clave de YouTube Studio.").setPositiveButton("Aceptar",null).show();return;}
        new AlertDialog.Builder(this).setTitle("Iniciar emisión").setMessage("La señal se enviará al servidor indicado. Comprueba los permisos de imagen de los participantes y la visibilidad del directo en YouTube Studio.").setNegativeButton("Cancelar",null).setPositiveButton("Emitir",(d,w)->{
            if(microphone.isChecked()&&checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},11);else launch(true);
        }).show();
    }
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){super.onRequestPermissionsResult(r,p,g);if(r==11){if(g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED)launch(true);else Toast.makeText(this,"Permiso denegado. Desactiva el micrófono para emitir.",Toast.LENGTH_LONG).show();}}
    private void launch(boolean broadcast){
        if(broadcast?!ControlState.canEmit(LiveService.running,LiveService.previewReady,LiveService.broadcasting,pending,LiveService.stoppingSession):!ControlState.canPreview(LiveService.running,pending,LiveService.stoppingSession))return;pending=true;
        ((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(key.getWindowToken(),0);key.clearFocus();endpoint.clearFocus();refreshUi();
        Intent i=new Intent(this,LiveService.class).setAction(LiveService.START).putExtra("broadcast",broadcast).putExtra("reconnect",reconnect.isChecked()).putExtra("logos",logos.isChecked()).putExtra("tcp",transport.isChecked()).putExtra("mic",microphone.isChecked()).putExtra("endpoint",endpoint.getText().toString().trim()).putExtra("key",broadcast?key.getText().toString().trim():"");
        try{if(LiveService.running)startService(i);else startForegroundService(i);}catch(Exception e){pending=false;refreshUi();Toast.makeText(this,"No se pudo iniciar el servicio",Toast.LENGTH_LONG).show();}
        handler.postDelayed(()->{pending=false;refreshUi();},1000);
    }
    @Override protected void onStart(){super.onStart();visible=true;bound=bindService(new Intent(this,LiveService.class),connection,Context.BIND_AUTO_CREATE);handler.post(refresh);}
    @Override protected void onStop(){visible=false;handler.removeCallbacks(refresh);if(service!=null)service.setSurface(null);if(bound){unbindService(connection);bound=false;}service=null;super.onStop();}
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView label(String t,int size,int color){TextView x=new TextView(this);x.setText(t);x.setTextColor(color);x.setTextSize(size);x.setPadding(0,dp(3),0,dp(3));return x;}
    private GradientDrawable shape(int color){GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(12));return g;}
    private LinearLayout panel(LinearLayout root){LinearLayout p=new LinearLayout(this);p.setBackground(shape(CARD));p.setOrientation(LinearLayout.VERTICAL);p.setPadding(dp(14),dp(12),dp(14),dp(12));root.addView(p,new LinearLayout.LayoutParams(-1,-2));return p;}
    private EditText field(String s,boolean secret){EditText e=new EditText(this);e.setTextColor(FG);e.setHintTextColor(MUTED);e.setTextSize(15);e.setSingleLine(true);e.setInputType(InputType.TYPE_CLASS_TEXT|(secret?InputType.TYPE_TEXT_VARIATION_PASSWORD:InputType.TYPE_TEXT_VARIATION_URI));e.setText(s);return e;}
    private Button button(String t,int bg,int fg){Button b=new Button(this);b.setText(t);b.setTextColor(fg);b.setTextSize(15);b.setAllCaps(false);b.setMinHeight(dp(52));b.setBackground(shape(bg));return b;}
    private void space(LinearLayout l,int n){l.addView(new View(this),new LinearLayout.LayoutParams(1,dp(n)));}
}
