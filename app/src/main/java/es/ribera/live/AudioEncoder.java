package es.ribera.live;
import android.media.*;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** AAC LC mono, 44.1 kHz. Silence is generated when microphone is not selected. */
final class AudioEncoder implements Runnable {
    interface Output {void config(byte[] b);void frame(byte[] b,long ms);void failure(String reason);}
    private final boolean mic;private final Output output;private final long offsetMs;private volatile boolean stop;private volatile AudioRecord recorder;
    AudioEncoder(boolean m,long offset,Output o){mic=m;offsetMs=offset;output=o;}
    void stop(){stop=true;AudioRecord r=recorder;if(r!=null)try{r.stop();}catch(Exception ignored){}}
    @Override public void run(){MediaCodec encoder=null;AudioRecord rec=null;try{
        int rate=44100;MediaFormat format=MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,rate,1);format.setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC);format.setInteger(MediaFormat.KEY_BIT_RATE,64000);format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,4096);encoder=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);encoder.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);encoder.start();
        if(mic){int min=AudioRecord.getMinBufferSize(rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);if(min<=0)throw new IllegalStateException("Micrófono no disponible");rec=new AudioRecord(MediaRecorder.AudioSource.MIC,rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,Math.max(min*2,8192));recorder=rec;if(rec.getState()!=AudioRecord.STATE_INITIALIZED)throw new IllegalStateException("Micrófono no disponible");rec.startRecording();}
        byte[] pcm=new byte[2048];long samples=0,start=System.nanoTime();MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
        while(!stop){int idx=encoder.dequeueInputBuffer(10000);if(idx>=0){int n=pcm.length;if(rec!=null){n=rec.read(pcm,0,pcm.length);if(stop)break;if(n<=0)throw new IllegalStateException("Error de lectura de micrófono");n&=~1;}else{Arrays.fill(pcm,(byte)0);long wait=start+samples*1_000_000_000L/rate-System.nanoTime();if(wait>0)Thread.sleep(wait/1_000_000L,(int)(wait%1_000_000L));}ByteBuffer b=encoder.getInputBuffer(idx);if(b==null||b.capacity()<n)throw new IllegalStateException("Búfer AAC insuficiente");b.clear();b.put(pcm,0,n);encoder.queueInputBuffer(idx,0,n,offsetMs*1000+samples*1_000_000L/rate,0);samples+=n/2;}
            while(!stop){int i=encoder.dequeueOutputBuffer(info,0);if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){ByteBuffer csd=encoder.getOutputFormat().getByteBuffer("csd-0");if(csd!=null){byte[] b=new byte[csd.remaining()];csd.get(b);output.config(b);}continue;}if(i<0)break;ByteBuffer b=encoder.getOutputBuffer(i);if(b!=null&&info.size>0){byte[] data=new byte[info.size];b.position(info.offset);b.limit(info.offset+info.size);b.get(data);if((info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)!=0)output.config(data);else output.frame(data,Math.max(0,info.presentationTimeUs/1000));}encoder.releaseOutputBuffer(i,false);}
        }
    }catch(Exception e){if(!stop)output.failure(mic?"No se puede codificar el micrófono.":"No se puede generar audio AAC.");}finally{stop=true;recorder=null;if(rec!=null){try{rec.stop();}catch(Exception ignored){}rec.release();}if(encoder!=null){try{encoder.stop();}catch(Exception ignored){}encoder.release();}}}
}
