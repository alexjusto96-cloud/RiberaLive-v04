package es.ribera.live;
import android.media.*;
import android.view.Surface;
import es.ribera.live.core.*;
import java.nio.ByteBuffer;

/** Best-effort local preview; preview errors never modify camera or stop successful publishing. */
final class Preview implements AutoCloseable {
    private volatile Surface wanted;private Surface attached;private MediaCodec codec;private RtspClient.Config config;private int w,h;
    void surface(Surface s){wanted=s;}
    void configure(RtspClient.Config c,int[] size){config=c;w=size[0];h=size[1];}
    void frame(RtpH264.Frame f){try{Surface s=wanted;if(s!=attached||s==null||!s.isValid()){release();attached=s;} if(s==null||!s.isValid()||config==null)return;if(codec==null){if(!f.key)return;MediaFormat fmt=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,w,h);fmt.setByteBuffer("csd-0",annex(config.sps));fmt.setByteBuffer("csd-1",annex(config.pps));codec=MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);codec.configure(fmt,s,null,0);codec.start();}drain();int idx=codec.dequeueInputBuffer(0);if(idx<0){release();return;}byte[] bytes=f.annexB();ByteBuffer input=codec.getInputBuffer(idx);if(input==null||input.capacity()<bytes.length){release();return;}input.clear();input.put(bytes);codec.queueInputBuffer(idx,0,bytes.length,Math.max(0,f.pts90k*1000/90),0);drain();}catch(Exception e){release();}}
    private void drain(){MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();for(int i=0;i<8;i++){int out=codec.dequeueOutputBuffer(info,0);if(out>=0)codec.releaseOutputBuffer(out,true);else if(out==MediaCodec.INFO_TRY_AGAIN_LATER)break;}}
    private static ByteBuffer annex(byte[] b){ByteBuffer x=ByteBuffer.allocate(b.length+4);x.putInt(1).put(b);((java.nio.Buffer)x).flip();return x;}
    private void release(){if(codec!=null){try{codec.stop();}catch(Exception ignored){}try{codec.release();}catch(Exception ignored){}codec=null;}}
    @Override public void close(){release();attached=null;}
}
