package es.ribera.live.core;
import java.util.*;
import java.io.IOException;
/** Accepts Annex-B, four-byte length-prefixed AVC, or a single NAL unit. */
public final class AvcNal {
    private static int prefix(byte[] b,int i){if(i+3<=b.length&&b[i]==0&&b[i+1]==0&&b[i+2]==1)return 3;if(i+4<=b.length&&b[i]==0&&b[i+1]==0&&b[i+2]==0&&b[i+3]==1)return 4;return 0;}
    public static List<byte[]> units(byte[] bytes)throws IOException{
        ArrayList<byte[]> out=new ArrayList<>();
        if(bytes.length==0)return out;
        if(prefix(bytes,0)!=0){
            int start=prefix(bytes,0);
            for(int i=start;i<bytes.length;){int p=prefix(bytes,i);if(p!=0){if(i>start)out.add(Arrays.copyOfRange(bytes,start,i));start=i+p;i=start;}else i++;}
            if(start<bytes.length)out.add(Arrays.copyOfRange(bytes,start,bytes.length));
            return out;
        }
        int p=0;boolean valid=true;
        while(p<bytes.length){if(bytes.length-p<4){valid=false;break;}long len=((long)(bytes[p]&255)<<24)|((long)(bytes[p+1]&255)<<16)|((long)(bytes[p+2]&255)<<8)|(bytes[p+3]&255);p+=4;
            if(len<=0||len>bytes.length-p){valid=false;break;}out.add(Arrays.copyOfRange(bytes,p,p+(int)len));p+=(int)len;
        }
        if(valid&&!out.isEmpty())return out;
        int type=bytes[0]&31;if(type>=1&&type<=23){out.clear();out.add(bytes.clone());return out;}
        throw new IOException("Formato AVC del codificador no reconocido");
    }
    public static List<byte[]> config(byte[] bytes)throws IOException{
        if(bytes.length>=7&&bytes[0]==1&&(bytes[4]&0xfc)==0xfc){
            ArrayList<byte[]> out=new ArrayList<>();int p=6,count=bytes[5]&31;
            for(int group=0;group<2;group++){for(int i=0;i<count;i++){if(p+2>bytes.length)throw new IOException("AVC config truncada");int len=((bytes[p]&255)<<8)|(bytes[p+1]&255);p+=2;if(len<=0||len>bytes.length-p)throw new IOException("AVC config truncada");out.add(Arrays.copyOfRange(bytes,p,p+len));p+=len;}if(group==0){if(p>=bytes.length)throw new IOException("AVC config sin PPS");count=bytes[p++]&255;}}
            return out;
        }
        return units(bytes);
    }
}
