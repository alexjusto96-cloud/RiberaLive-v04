package es.ribera.live.core;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;

/** Minimal outbound RTMP v1 / AMF0 publisher. TLS and routing supplied by caller. */
public final class RtmpPublisher implements AutoCloseable {
    public interface Dialer { Socket open(String host,int port,boolean tls)throws IOException; }
    public interface Events { void failed(String reason); default void rejected(String reason){failed(reason);} }
    /** Explicit configuration/permission rejection; do not reconnect endlessly. */
    public static final class Rejected extends IOException {public Rejected(String reason){super(reason);}}
    private final Dialer dialer;private final Events events;private volatile Socket socket;private DataInputStream in;private OutputStream out;private Counting counter;
    private int inChunk=128,outChunk=128,streamId;private long ackWindow=0,lastAck=0;private final Map<Integer,Chunk> chunks=new HashMap<>();
    private volatile boolean closed,published;private Thread reader;
    public RtmpPublisher(Dialer d,Events e){dialer=d;events=e;}
    public void connect(String endpoint,String key,int w,int h,byte[] sps,byte[] pps)throws IOException {
        URI u;try{u=URI.create(endpoint);}catch(Exception e){throw new Rejected("URL de servidor no válida");}
        boolean tls="rtmps".equalsIgnoreCase(u.getScheme());if(!tls&&!"rtmp".equalsIgnoreCase(u.getScheme()))throw new Rejected("Protocolo de salida inválido");
        if(u.getHost()==null||u.getUserInfo()!=null||u.getFragment()!=null||u.getQuery()!=null||key.isEmpty()||key.contains("\n")||key.contains("\r"))throw new Rejected("Servidor/clave incorrectos");String app=u.getPath().replaceAll("^/+|/+$","");if(app.isEmpty())throw new Rejected("Falta la aplicación RTMP (live2)");
        int port=u.getPort()<0?(tls?443:1935):u.getPort();socket=dialer.open(u.getHost(),port,tls);if(closed){socket.close();throw new IOException("Conexión cancelada");}socket.setSoTimeout(10000);counter=new Counting(new BufferedInputStream(socket.getInputStream()));in=new DataInputStream(counter);out=new BufferedOutputStream(socket.getOutputStream());
        handshake();
        Map<String,Object> obj=new LinkedHashMap<>();obj.put("app",app);obj.put("type","nonprivate");obj.put("tcUrl",endpoint.replaceAll("/+$",""));obj.put("flashVer","FMLE/3.0 (compatible; RiberaLive/0.1)");obj.put("fpad",false);obj.put("capabilities",15.0);obj.put("audioCodecs",4071.0);obj.put("videoCodecs",252.0);obj.put("videoFunction",1.0);obj.put("objectEncoding",0.0);
        command(0,"connect",1.0,obj);waitResult(1.0);
        send(2,1,0,0,intBytes(4096));outChunk=4096;
        command(0,"releaseStream",2.0,null,key);command(0,"FCPublish",3.0,null,key);command(0,"createStream",4.0,null);
        List<Object> create=waitResult(4.0);if(create.size()<4||!(create.get(3) instanceof Number))throw new IOException("Servidor sin identificador de emisión");streamId=((Number)create.get(3)).intValue();if(streamId<=0)throw new IOException("Identificador de emisión inválido");
        command(streamId,"publish",0.0,null,key,"live");waitPublish();published=true;
        Map<String,Object> metadata=new LinkedHashMap<>();metadata.put("width",(double)w);metadata.put("height",(double)h);metadata.put("framerate",30.0);metadata.put("videocodecid",7.0);metadata.put("audiocodecid",10.0);metadata.put("audiosamplerate",44100.0);metadata.put("audiosamplesize",16.0);metadata.put("stereo",false);metadata.put("encoder","Ribera Live 0.1");
        send(5,18,streamId,0,amf("@setDataFrame","onMetaData",metadata));send(6,9,streamId,0,avcConfig(sps,pps));
        // AAC LC, mono, 44.1 kHz; MediaCodec configuration is also sent when obtained.
        audioConfig(new byte[]{0x12,0x08});
        socket.setSoTimeout(0);reader=new Thread(this::readLoop,"RTMP recepción");reader.start();
    }
    private void handshake()throws IOException{byte[] c1=new byte[1536];new SecureRandom().nextBytes(c1);Arrays.fill(c1,0,8,(byte)0);out.write(3);out.write(c1);out.flush();int version=in.readUnsignedByte();if(version!=3)throw new IOException("Versión RTMP no compatible");byte[] s1=new byte[1536];in.readFully(s1);out.write(s1);out.flush();byte[] s2=new byte[1536];in.readFully(s2);}
    private void command(int id,Object... values)throws IOException{send(3,20,id,0,amf(values));}
    private List<Object> waitResult(double id)throws IOException{while(!closed){Message m=readMessage();if(handleControl(m))continue;List<Object> v=decodeCommand(m);if(v.size()<2||!(v.get(1) instanceof Number)||((Number)v.get(1)).doubleValue()!=id)continue;if("_error".equals(v.get(0)))throw new Rejected("El servidor rechazó la conexión RTMP");if("_result".equals(v.get(0)))return v;}throw new IOException("Conexión cerrada");}
    private void waitPublish()throws IOException{while(!closed){Message m=readMessage();if(handleControl(m))continue;List<Object> a=decodeCommand(m);String code=statusCode(a);if("NetStream.Publish.Start".equals(code))return;if(code!=null&&(code.contains("BadName")||code.contains("Denied")||code.contains("Failed")||code.contains("Rejected")))throw new Rejected("Emisión rechazada: "+safeCode(code));if(!a.isEmpty()&&"_error".equals(a.get(0)))throw new Rejected("Error al publicar");}throw new IOException("Conexión cerrada");}
    private static String safeCode(String s){return s.matches("[A-Za-z0-9.]{1,120}")?s:"Error RTMP";}
    private static String statusCode(List<Object> a){for(Object x:a)if(x instanceof Map){Object code=((Map<?,?>)x).get("code");if(code instanceof String)return(String)code;}return null;}
    private void readLoop(){try{while(!closed){Message m=readMessage();if(handleControl(m))continue;String code=statusCode(decodeCommand(m));if(code!=null&&(code.contains("Failed")||code.contains("Denied")||code.contains("Unpublish")||code.contains("Rejected")))throw new Rejected("Servidor: "+safeCode(code));}}catch(Rejected e){if(!closed)events.rejected(e.getMessage());}catch(Exception e){if(!closed)events.failed("Se perdió la conexión RTMP");}}
    private boolean handleControl(Message m)throws IOException{
        if(m.type==1&&m.data.length>=4){int v=readInt(m.data,0)&0x7fffffff;if(v<=0||v>8*1024*1024)throw new IOException("Tamaño de chunk RTMP inválido");inChunk=v;return true;}
        if(m.type==5&&m.data.length>=4){ackWindow=readInt(m.data,0)&0xffffffffL;return true;}
        if(m.type==6&&m.data.length>=5){long window=readInt(m.data,0)&0xffffffffL;if(ackWindow==0)ackWindow=window;send(2,5,0,0,intBytes((int)window));return true;}
        if(m.type==4&&m.data.length>=6&&m.data[0]==0&&m.data[1]==6){byte[] reply=m.data.clone();reply[1]=7;send(2,4,0,0,reply);return true;}return m.type<=6;
    }
    public void video(RtpH264.Frame frame,long ms)throws IOException{if(!published||closed)return;ByteArrayOutputStream b=new ByteArrayOutputStream();b.write(frame.key?0x17:0x27);b.write(1);b.write(0);b.write(0);b.write(0);for(byte[] n:frame.nals){int t=n[0]&31;if(t==7||t==8||t==9)continue;byte[] len=intBytes(n.length);b.write(len,0,4);b.write(n,0,n.length);}if(b.size()>5)send(6,9,streamId,ms,b.toByteArray());}
    public void audioConfig(byte[] asc)throws IOException{ByteArrayOutputStream b=new ByteArrayOutputStream();b.write(0xae);b.write(0);b.write(asc,0,asc.length);send(4,8,streamId,0,b.toByteArray());}
    public void audio(byte[] data,long ms)throws IOException{if(!published||closed)return;ByteArrayOutputStream b=new ByteArrayOutputStream();b.write(0xae);b.write(1);b.write(data,0,data.length);send(4,8,streamId,ms,b.toByteArray());}
    public static byte[] avcConfig(byte[] s,byte[] p)throws IOException {ByteArrayOutputStream b=new ByteArrayOutputStream();DataOutputStream d=new DataOutputStream(b);d.writeByte(0x17);d.writeByte(0);d.write(new byte[3]);d.writeByte(1);d.write(s,1,3);d.writeByte(0xff);d.writeByte(0xe1);d.writeShort(s.length);d.write(s);d.writeByte(1);d.writeShort(p.length);d.write(p);return b.toByteArray();}
    private synchronized void send(int csid,int type,int id,long ts,byte[] payload)throws IOException{
        if(closed||out==null)throw new IOException("Conexión cerrada");if(payload.length>0xffffff)throw new IOException("Mensaje demasiado grande");boolean ext=ts>=0xffffff;out.write(csid);write24(out,ext?0xffffff:(int)ts);write24(out,payload.length);out.write(type);out.write(new byte[]{(byte)id,(byte)(id>>>8),(byte)(id>>>16),(byte)(id>>>24)});if(ext)out.write(intBytes((int)ts));int at=0;while(at<payload.length){if(at>0){out.write(0xc0|csid);if(ext)out.write(intBytes((int)ts));}int n=Math.min(outChunk,payload.length-at);out.write(payload,at,n);at+=n;}out.flush();}
    private Message readMessage()throws IOException{
        while(true){int basic=in.readUnsignedByte(),fmt=basic>>>6,csid=basic&63;if(csid==0)csid=64+in.readUnsignedByte();else if(csid==1)csid=64+in.readUnsignedByte()+256*in.readUnsignedByte();Chunk c=chunks.get(csid);if(c==null){if(fmt!=0)throw new IOException("Cabecera RTMP sin inicializar");c=new Chunk();chunks.put(csid,c);}boolean ongoing=c.data!=null&&c.pos<c.len;
            if(fmt==0){int t=u24(in);c.len=u24(in);c.type=in.readUnsignedByte();c.stream=Integer.reverseBytes(in.readInt());c.ext=t==0xffffff;c.ts=c.ext?(in.readInt()&0xffffffffL):t;c.delta=0;c.newMessage();}
            else if(fmt==1){int dt=u24(in);c.len=u24(in);c.type=in.readUnsignedByte();c.ext=dt==0xffffff;c.delta=c.ext?(in.readInt()&0xffffffffL):dt;c.ts+=c.delta;c.newMessage();}
            else if(fmt==2){int dt=u24(in);c.ext=dt==0xffffff;c.delta=c.ext?(in.readInt()&0xffffffffL):dt;c.ts+=c.delta;c.newMessage();}
            else {if(c.ext)in.readInt();if(!ongoing){c.ts+=c.delta;c.newMessage();}}
            int n=Math.min(inChunk,c.len-c.pos);in.readFully(c.data,c.pos,n);c.pos+=n;
            if(ackWindow>0&&counter.count-lastAck>=ackWindow){lastAck=counter.count;send(2,3,0,0,intBytes((int)lastAck));}
            if(c.pos==c.len)return new Message(c.type,c.data);
        }
    }
    private static class Chunk{int len,type,stream,pos;long ts,delta;boolean ext;byte[] data;void newMessage()throws IOException{if(len<0||len>8*1024*1024)throw new IOException("Mensaje RTMP demasiado grande");data=new byte[len];pos=0;}}
    private static class Message{int type;byte[] data;Message(int t,byte[] d){type=t;data=d;}}
    private static int u24(DataInputStream d)throws IOException{return(d.readUnsignedByte()<<16)|(d.readUnsignedByte()<<8)|d.readUnsignedByte();}
    private static void write24(OutputStream o,int v)throws IOException{o.write(v>>>16);o.write(v>>>8);o.write(v);}
    private static byte[] intBytes(int v){return new byte[]{(byte)(v>>>24),(byte)(v>>>16),(byte)(v>>>8),(byte)v};}
    private static int readInt(byte[] b,int at){return((b[at]&255)<<24)|((b[at+1]&255)<<16)|((b[at+2]&255)<<8)|(b[at+3]&255);}
    private static class Counting extends FilterInputStream{long count;Counting(InputStream i){super(i);}@Override public int read()throws IOException{int r=in.read();if(r>=0)count++;return r;}@Override public int read(byte[] b,int o,int l)throws IOException{int n=in.read(b,o,l);if(n>0)count+=n;return n;}}
    private static byte[] amf(Object...values)throws IOException{ByteArrayOutputStream b=new ByteArrayOutputStream();DataOutputStream d=new DataOutputStream(b);for(Object v:values)put(d,v);return b.toByteArray();}
    private static void str(DataOutputStream d,String s)throws IOException{byte[] b=s.getBytes(StandardCharsets.UTF_8);if(b.length>65535)throw new IOException("Texto AMF demasiado largo");d.writeShort(b.length);d.write(b);}
    private static void put(DataOutputStream d,Object v)throws IOException{if(v==null)d.writeByte(5);else if(v instanceof String){d.writeByte(2);str(d,(String)v);}else if(v instanceof Number){d.writeByte(0);d.writeDouble(((Number)v).doubleValue());}else if(v instanceof Boolean){d.writeByte(1);d.writeBoolean((Boolean)v);}else if(v instanceof Map){d.writeByte(3);for(Map.Entry<?,?> e:((Map<?,?>)v).entrySet()){str(d,(String)e.getKey());put(d,e.getValue());}d.writeShort(0);d.writeByte(9);}else throw new IOException("AMF no compatible");}
    private static List<Object> decodeCommand(Message m){if(m.type!=20&&m.type!=17)return Collections.emptyList();try{DataInputStream d=new DataInputStream(new ByteArrayInputStream(m.data));if(m.type==17)d.readUnsignedByte();List<Object> list=new ArrayList<>();while(d.available()>0)list.add(get(d,d.readUnsignedByte(),0));return list;}catch(Exception e){return Collections.emptyList();}}
    private static String readStr(DataInputStream d,int n)throws IOException{if(n<0||n>65536)throw new IOException("AMF string");byte[] b=new byte[n];d.readFully(b);return new String(b,StandardCharsets.UTF_8);}
    private static Object get(DataInputStream d,int t,int depth)throws IOException{if(depth>16)throw new IOException("AMF depth");switch(t){case 0:return d.readDouble();case 1:return d.readBoolean();case 2:return readStr(d,d.readUnsignedShort());case 5:case 6:return null;case 12:return readStr(d,d.readInt());case 3:case 8:if(t==8)d.readInt();Map<String,Object> map=new LinkedHashMap<>();while(true){int n=d.readUnsignedShort();String key=readStr(d,n);int type=d.readUnsignedByte();if(n==0&&type==9)break;map.put(key,get(d,type,depth+1));}return map;case 10:int n=d.readInt();if(n<0||n>10000)throw new IOException("AMF array");List<Object> list=new ArrayList<>();while(n-->0)list.add(get(d,d.readUnsignedByte(),depth+1));return list;default:throw new IOException("AMF tipo "+t);}}
    @Override public void close(){closed=true;published=false;Socket s=socket;if(s!=null)try{s.close();}catch(IOException ignored){} }
}
