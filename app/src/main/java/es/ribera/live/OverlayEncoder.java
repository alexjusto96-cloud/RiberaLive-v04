package es.ribera.live;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.opengl.*;
import android.os.*;
import android.view.Surface;
import es.ribera.live.core.*;
import java.io.IOException;
import java.nio.*;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;

/** Decode H.264 -> OpenGL (camera + original event and school logos) -> AVC hardware encoder. */
final class OverlayEncoder implements Runnable {
    interface Output {void config(byte[] sps,byte[] pps);void frame(RtpH264.Frame frame);void failure(String reason);}
    private final Context context;private final RtspClient.Config config;private final int width,height;private final Output output;
    private final ArrayBlockingQueue<RtpH264.Frame> incoming=new ArrayBlockingQueue<>(60);
    private volatile boolean stopped;private volatile Surface previewWanted;private Surface previewAttached;
    private MediaCodec decoder,encoder;private Surface encodeSurface,decodeSurface;private SurfaceTexture cameraTexture;private HandlerThread signalThread;
    private final Object signal=new Object();private boolean imageAvailable;
    private EGLDisplay display=EGL14.EGL_NO_DISPLAY;private EGLContext glContext=EGL14.EGL_NO_CONTEXT;private EGLSurface encoding=EGL14.EGL_NO_SURFACE,preview=EGL14.EGL_NO_SURFACE;private EGLConfig eglConfig;
    private int cameraId,logoEvent,logoSchool,camProgram,logoProgram;private final float[] matrix=new float[16];private long sourceBase=Long.MIN_VALUE,encodedBase=Long.MIN_VALUE;private byte[] sps,pps;private boolean configSent;
    private static final String VERT="attribute vec2 pos; attribute vec2 uv; varying vec2 coord; uniform mat4 texMatrix; void main(){ gl_Position=vec4(pos,0.0,1.0); coord=(texMatrix*vec4(uv,0.0,1.0)).xy; }";
    private static final String CAM="#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 coord; uniform samplerExternalOES image; void main(){gl_FragColor=texture2D(image,coord);}";
    private static final String LOGO="precision mediump float; varying vec2 coord; uniform sampler2D image; void main(){gl_FragColor=texture2D(image,coord);}";
    private static final float[] IDENTITY={1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1};
    OverlayEncoder(Context c,RtspClient.Config cfg,int[] size,Output o){context=c.getApplicationContext();config=cfg;width=size[0];height=size[1];output=o;}
    boolean submit(RtpH264.Frame f){return !stopped&&incoming.offer(f);}
    void surface(Surface s){previewWanted=s;}
    void stop(){stopped=true;synchronized(signal){signal.notifyAll();}}
    @Override public void run(){
        try{
            initialize();
            MediaCodec.BufferInfo decInfo=new MediaCodec.BufferInfo(),encInfo=new MediaCodec.BufferInfo();
            RtpH264.Frame pending=null;
            while(!stopped){
                boolean progress=drainEncoder(encInfo);
                if(pending==null)pending=incoming.poll();
                if(pending!=null){int index=decoder.dequeueInputBuffer(1000);if(index>=0){byte[] data=pending.annexB();ByteBuffer buf=decoder.getInputBuffer(index);if(buf==null||buf.capacity()<data.length)throw new IOException("Búfer de decodificación insuficiente");
                    buf.clear();buf.put(data);if(sourceBase==Long.MIN_VALUE)sourceBase=pending.pts90k;
                    decoder.queueInputBuffer(index,0,data.length,Math.max(0,(pending.pts90k-sourceBase)*1000/90),0);pending=null;progress=true;}}
                int index=decoder.dequeueOutputBuffer(decInfo,0);
                if(index>=0){long pts=decInfo.presentationTimeUs;boolean render=(decInfo.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0&&(decInfo.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)==0;decoder.releaseOutputBuffer(index,render);if(render){awaitImage();if(stopped)break;renderImage(pts);}progress=true;}
                else if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){progress=true;}
                if(!progress)Thread.sleep(3);
            }
        }catch(Exception e){if(!stopped)output.failure("No se pudo mantener la composición de logos ("+e.getClass().getSimpleName()+"). Detén y prueba el modo sin logos.");}
        finally{stopped=true;release();}
    }
    private void initialize()throws Exception{
        if(width%2!=0||height%2!=0||width>1920||height>1080)throw new IOException("Resolución no compatible");
        MediaFormat out=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,width,height);
        out.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        out.setInteger(MediaFormat.KEY_BIT_RATE,width<=640?1_400_000:2_500_000);out.setInteger(MediaFormat.KEY_FRAME_RATE,30);out.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,2);
        // Prefer no reordering: baseline profile and, on supported Android versions, zero B frames.
        out.setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
        if(Build.VERSION.SDK_INT>=29)out.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);
        encoder=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);encoder.configure(out,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);encodeSurface=encoder.createInputSurface();encoder.start();
        display=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);int[] version=new int[2];if(display==EGL14.EGL_NO_DISPLAY||!EGL14.eglInitialize(display,version,0,version,1))throw new IOException("EGL initialize");
        EGLConfig[] configs=new EGLConfig[1];int[] count=new int[1];
        int[] attr={EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,EGL14.EGL_SURFACE_TYPE,EGL14.EGL_WINDOW_BIT,0x3142,1,EGL14.EGL_NONE};
        if(!EGL14.eglChooseConfig(display,attr,0,configs,0,1,count,0)||count[0]==0)throw new IOException("EGL recordable config");
        eglConfig=configs[0];glContext=EGL14.eglCreateContext(display,eglConfig,EGL14.EGL_NO_CONTEXT,new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE},0);
        if(glContext==EGL14.EGL_NO_CONTEXT)throw new IOException("EGL context");
        encoding=window(encodeSurface);makeCurrent(encoding);
        camProgram=program(VERT,CAM);logoProgram=program(VERT,LOGO);
        cameraId=texture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);logoEvent=bitmapTexture(R.drawable.logo_ribera);logoSchool=bitmapTexture(R.drawable.logo_irc);
        cameraTexture=new SurfaceTexture(cameraId);cameraTexture.setDefaultBufferSize(width,height);
        signalThread=new HandlerThread("Ribera GL señal");signalThread.start();
        cameraTexture.setOnFrameAvailableListener(st->{synchronized(signal){imageAvailable=true;signal.notifyAll();}},new Handler(signalThread.getLooper()));
        decodeSurface=new Surface(cameraTexture);
        MediaFormat in=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,width,height);
        in.setByteBuffer("csd-0",annex(config.sps));in.setByteBuffer("csd-1",annex(config.pps));
        decoder=MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);decoder.configure(in,decodeSurface,null,0);decoder.start();
    }
    private void awaitImage()throws Exception{
        synchronized(signal){long until=SystemClock.elapsedRealtime()+1200;while(!imageAvailable&&!stopped){long remaining=until-SystemClock.elapsedRealtime();if(remaining<=0)throw new IOException("Frame GL timeout");signal.wait(remaining);}imageAvailable=false;}
    }
    private EGLSurface window(Surface s)throws IOException{EGLSurface e=EGL14.eglCreateWindowSurface(display,eglConfig,s,new int[]{EGL14.EGL_NONE},0);if(e==EGL14.EGL_NO_SURFACE)throw new IOException("EGL window");return e;}
    private void makeCurrent(EGLSurface s)throws IOException{if(!EGL14.eglMakeCurrent(display,s,s,glContext))throw new IOException("EGL current");}
    private void renderImage(long pts)throws Exception{
        makeCurrent(encoding);cameraTexture.updateTexImage();cameraTexture.getTransformMatrix(matrix);
        drawComposite(width,height);if(!EGLExt.eglPresentationTimeANDROID(display,encoding,Math.max(0,pts)*1000L)||!EGL14.eglSwapBuffers(display,encoding))throw new IOException("EGL encoder swap");
        Surface wanted=previewWanted;
        if(wanted!=previewAttached){destroyPreview();previewAttached=wanted;if(wanted!=null&&wanted.isValid())try{preview=window(wanted);}catch(Exception ignored){preview=EGL14.EGL_NO_SURFACE;}}
        if(preview!=EGL14.EGL_NO_SURFACE&&wanted!=null&&wanted.isValid())try{
            makeCurrent(preview);int[] w=new int[1],h=new int[1];EGL14.eglQuerySurface(display,preview,EGL14.EGL_WIDTH,w,0);EGL14.eglQuerySurface(display,preview,EGL14.EGL_HEIGHT,h,0);if(w[0]>0&&h[0]>0){drawComposite(w[0],h[0]);if(!EGL14.eglSwapBuffers(display,preview))throw new IOException("preview swap");}
        }catch(Exception ignored){makeCurrent(encoding);destroyPreview();}finally{makeCurrent(encoding);}
    }
    private void drawComposite(int w,int h)throws IOException{
        GLES20.glViewport(0,0,w,h);GLES20.glClearColor(0,0,0,1);GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        draw(camProgram,GLES11Ext.GL_TEXTURE_EXTERNAL_OES,cameraId,-1,-1,1,1,matrix,false);
        // Both supplied logos have a white background; preserve it for contrast.
        float margin=.035f;
        float eventW=.33f,eventH=eventW*width/(float)height*(1125f/1590f);
        float schoolW=.18f,schoolH=schoolW*width/(float)height;
        draw(logoProgram,GLES20.GL_TEXTURE_2D,logoEvent,-1+margin,1-margin-eventH,-1+margin+eventW,1-margin,IDENTITY,true);
        draw(logoProgram,GLES20.GL_TEXTURE_2D,logoSchool,1-margin-schoolW,1-margin-schoolH,1-margin,1-margin,IDENTITY,true);
        if(GLES20.glGetError()!=GLES20.GL_NO_ERROR)throw new IOException("Error GL al dibujar el vídeo");
    }
    private static FloatBuffer floats(float...a){FloatBuffer f=ByteBuffer.allocateDirect(a.length*4).order(ByteOrder.nativeOrder()).asFloatBuffer();f.put(a).position(0);return f;}
    private static void draw(int prog,int target,int tex,float l,float b,float r,float t,float[] transform,boolean flip){
        GLES20.glUseProgram(prog);int pos=GLES20.glGetAttribLocation(prog,"pos"),uv=GLES20.glGetAttribLocation(prog,"uv");
        GLES20.glEnableVertexAttribArray(pos);GLES20.glEnableVertexAttribArray(uv);
        GLES20.glVertexAttribPointer(pos,2,GLES20.GL_FLOAT,false,0,floats(l,b,r,b,l,t,r,t));
        GLES20.glVertexAttribPointer(uv,2,GLES20.GL_FLOAT,false,0,flip?floats(0,1,1,1,0,0,1,0):floats(0,0,1,0,0,1,1,1));
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog,"texMatrix"),1,false,transform,0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);GLES20.glBindTexture(target,tex);GLES20.glUniform1i(GLES20.glGetUniformLocation(prog,"image"),0);GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);GLES20.glDisableVertexAttribArray(pos);GLES20.glDisableVertexAttribArray(uv);
    }
    private static int shader(int type,String source)throws IOException{int s=GLES20.glCreateShader(type);GLES20.glShaderSource(s,source);GLES20.glCompileShader(s);int[] ok=new int[1];GLES20.glGetShaderiv(s,GLES20.GL_COMPILE_STATUS,ok,0);if(ok[0]==0){GLES20.glDeleteShader(s);throw new IOException("GL shader");}return s;}
    private static int program(String v,String f)throws IOException{int vs=shader(GLES20.GL_VERTEX_SHADER,v),fs=shader(GLES20.GL_FRAGMENT_SHADER,f),p=GLES20.glCreateProgram();GLES20.glAttachShader(p,vs);GLES20.glAttachShader(p,fs);GLES20.glLinkProgram(p);int[] ok=new int[1];GLES20.glGetProgramiv(p,GLES20.GL_LINK_STATUS,ok,0);GLES20.glDeleteShader(vs);GLES20.glDeleteShader(fs);if(ok[0]==0)throw new IOException("GL program");return p;}
    private static int texture(int target){int[] id=new int[1];GLES20.glGenTextures(1,id,0);GLES20.glBindTexture(target,id[0]);GLES20.glTexParameteri(target,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR);GLES20.glTexParameteri(target,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR);GLES20.glTexParameteri(target,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE);GLES20.glTexParameteri(target,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE);return id[0];}
    private int bitmapTexture(int resource)throws IOException{BitmapFactory.Options opts=new BitmapFactory.Options();opts.inScaled=false;Bitmap bitmap=BitmapFactory.decodeResource(context.getResources(),resource,opts);if(bitmap==null)throw new IOException("Logo no disponible");int id=texture(GLES20.GL_TEXTURE_2D);GLUtils.texImage2D(GLES20.GL_TEXTURE_2D,0,bitmap,0);bitmap.recycle();return id;}
    private boolean drainEncoder(MediaCodec.BufferInfo info)throws IOException{
        boolean progress=false;for(int n=0;n<16;n++){int i=encoder.dequeueOutputBuffer(info,0);
            if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){MediaFormat fmt=encoder.getOutputFormat();for(String key:new String[]{"csd-0","csd-1"}){ByteBuffer b=fmt.getByteBuffer(key);if(b!=null){byte[] data=new byte[b.remaining()];b.get(data);parameters(AvcNal.config(data));}}progress=true;continue;}
            if(i<0)break;progress=true;
            try{ByteBuffer b=encoder.getOutputBuffer(i);if(b==null||info.size<=0)continue;byte[] data=new byte[info.size];b.position(info.offset);b.limit(info.offset+info.size);b.get(data);
                if((info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)!=0){parameters(AvcNal.config(data));continue;}
                List<byte[]> units=AvcNal.units(data);parameters(units);boolean key=false,vcl=false;for(byte[] unit:units){int type=unit[0]&31;key|=type==5;vcl|=type>=1&&type<=5;}
                if(!vcl||!configSent)continue;if(encodedBase==Long.MIN_VALUE){if(!key)continue;encodedBase=info.presentationTimeUs;}
                output.frame(new RtpH264.Frame((info.presentationTimeUs-encodedBase)*90/1000,units,key));
            }finally{encoder.releaseOutputBuffer(i,false);}
        }return progress;
    }
    private void parameters(List<byte[]> units){for(byte[] n:units){if(n.length==0)continue;int t=n[0]&31;if(t==7)sps=n;if(t==8)pps=n;}if(!configSent&&sps!=null&&pps!=null){configSent=true;output.config(sps,pps);}}
    private static ByteBuffer annex(byte[] b){ByteBuffer x=ByteBuffer.allocate(b.length+4);x.putInt(1).put(b);((Buffer)x).flip();return x;}
    private void destroyPreview(){if(preview!=EGL14.EGL_NO_SURFACE){EGL14.eglDestroySurface(display,preview);preview=EGL14.EGL_NO_SURFACE;}}
    private void release(){
        if(decoder!=null){try{decoder.stop();}catch(Exception ignored){}try{decoder.release();}catch(Exception ignored){}}
        if(decodeSurface!=null)decodeSurface.release();if(cameraTexture!=null)cameraTexture.release();if(signalThread!=null)signalThread.quitSafely();
        if(display!=EGL14.EGL_NO_DISPLAY){try{EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT);destroyPreview();if(encoding!=EGL14.EGL_NO_SURFACE)EGL14.eglDestroySurface(display,encoding);if(glContext!=EGL14.EGL_NO_CONTEXT)EGL14.eglDestroyContext(display,glContext);EGL14.eglTerminate(display);EGL14.eglReleaseThread();}catch(Exception ignored){}}
        if(encoder!=null){try{encoder.stop();}catch(Exception ignored){}try{encoder.release();}catch(Exception ignored){}}if(encodeSurface!=null)encodeSurface.release();
    }
}
