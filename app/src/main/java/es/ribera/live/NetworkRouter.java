package es.ribera.live;
import android.content.Context;
import android.net.*;
import es.ribera.live.core.RtspClient;
import java.io.IOException;
import java.net.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.net.ssl.*;

final class NetworkRouter implements AutoCloseable {
    private final ConnectivityManager cm;
    private ConnectivityManager.NetworkCallback cellularCallback;
    private Network cellular,streamNetwork;
    private Socket streamSocket;
    private boolean closed;
    NetworkRouter(Context c){cm=(ConnectivityManager)c.getSystemService(Context.CONNECTIVITY_SERVICE);}
    Network cameraNetwork()throws IOException {
        for(Network n:cm.getAllNetworks()){NetworkCapabilities cap=cm.getNetworkCapabilities(n);LinkProperties lp=cm.getLinkProperties(n);if(cap==null||lp==null||!cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))continue;
            for(LinkAddress a:lp.getLinkAddresses()){byte[] raw=a.getAddress().getAddress();if(raw.length==4&&(raw[0]&255)==192&&(raw[1]&255)==168&&(raw[2]&255)==1)return n;}}
        throw new IOException("Conecta el Wi-Fi de la GA200 (192.168.1.x) desde Ajustes, sin abrir iSmart DV2.");
    }
    synchronized void requestCellular()throws IOException {
        if(closed)throw new IOException("Conexión cancelada");
        if(cellularCallback!=null)return;
        NetworkRequest req=new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build();
        cellularCallback=new ConnectivityManager.NetworkCallback(){
            @Override public void onAvailable(Network n){synchronized(NetworkRouter.this){if(closed)return;cellular=n;if(streamNetwork!=null&&!n.equals(streamNetwork))abortInternet();NetworkRouter.this.notifyAll();}}
            @Override public void onLost(Network n){synchronized(NetworkRouter.this){if(n.equals(cellular))cellular=null;if(n.equals(streamNetwork))abortInternet();NetworkRouter.this.notifyAll();}}
            @Override public void onUnavailable(){synchronized(NetworkRouter.this){if(cellularCallback==this)cellularCallback=null;NetworkRouter.this.notifyAll();}}
        };
        // Persistent request: Android can deliver a new cellular network after it is lost.
        try{cm.requestNetwork(req,cellularCallback);}catch(RuntimeException e){cellularCallback=null;throw new IOException("No se puede solicitar la red móvil. Activa los datos.",e);}
    }
    synchronized Network awaitCellular()throws IOException {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(12);
        while(cellular==null&&!closed){
            long remaining=until-System.nanoTime();if(remaining<=0)break;
            try{TimeUnit.NANOSECONDS.timedWait(this,remaining);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("Conexión cancelada");}
        }
        if(closed||cellular==null)throw new IOException("Red móvil no disponible");return cellular;
    }
    RtspClient.NetworkIo cameraIo(Network n){return new RtspClient.NetworkIo(){
        public Socket tcp(String host,int port)throws IOException{Socket s=n.getSocketFactory().createSocket();try{s.connect(new InetSocketAddress(host,port),5000);return s;}catch(IOException e){s.close();throw e;}}
        public DatagramSocket udp(InetAddress addr,int port)throws IOException{DatagramSocket s=new DatagramSocket(null);try{n.bindSocket(s);s.bind(new InetSocketAddress(addr,port));s.setReceiveBufferSize(512*1024);return s;}catch(IOException e){s.close();throw e;}}
    };}
    private synchronized void track(Network n,Socket s,BooleanSupplier cancelled)throws IOException{
        if(closed||cancelled.getAsBoolean()||!n.equals(cellular)){s.close();throw new IOException("La red móvil cambió");}
        streamNetwork=n;streamSocket=s;
    }
    private synchronized void forget(Socket s){if(streamSocket==s){streamSocket=null;streamNetwork=null;}}
    synchronized void abortInternet(){Socket socket=streamSocket;streamSocket=null;streamNetwork=null;if(socket!=null)try{socket.close();}catch(IOException ignored){}}
    Socket internetSocket(String host,int port,boolean tls,BooleanSupplier cancelled)throws IOException {
        if(!tls)throw new IOException("La emisión pública requiere RTMPS");
        Network n=awaitCellular();IOException last=null;
        for(InetAddress address:n.getAllByName(host)){
            if(cancelled.getAsBoolean())throw new IOException("Conexión cancelada");
            Socket raw=n.getSocketFactory().createSocket();
            try{
                track(n,raw,cancelled);raw.connect(new InetSocketAddress(address,port),7000);
                raw.setTcpNoDelay(true);raw.setSoTimeout(10000);raw.setKeepAlive(true);
                SSLSocket ssl=(SSLSocket)((SSLSocketFactory)SSLSocketFactory.getDefault()).createSocket(raw,host,port,true);
                if(cancelled.getAsBoolean()){ssl.close();throw new IOException("Conexión cancelada");}SSLParameters params=ssl.getSSLParameters();params.setEndpointIdentificationAlgorithm("HTTPS");ssl.setSSLParameters(params);ssl.startHandshake();
                if(cancelled.getAsBoolean()){ssl.close();throw new IOException("Conexión cancelada");}return ssl;
            }catch(IOException e){last=e;abortInternet();try{raw.close();}catch(IOException ignored){}forget(raw);}
        }
        throw new IOException("No se puede conectar al servidor RTMPS por datos móviles",last);
    }
    @Override public synchronized void close(){
        closed=true;cellular=null;abortInternet();notifyAll();
        if(cellularCallback!=null){try{cm.unregisterNetworkCallback(cellularCallback);}catch(RuntimeException ignored){}cellularCallback=null;}
    }
}
