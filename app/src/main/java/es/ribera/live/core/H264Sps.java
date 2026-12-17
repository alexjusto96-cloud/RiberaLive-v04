package es.ribera.live.core;
import java.io.ByteArrayOutputStream;
/** Parses the SPS coded size and frame cropping (H.264 7.3.2.1). */
public final class H264Sps {
    private byte[] b; private int pos;
    private int bit(){if(pos>=b.length*8)throw new IllegalArgumentException("SPS truncado");return (b[pos>>3]>>(7-(pos++&7)))&1;}
    private int u(int n){int v=0;while(n-->0)v=(v<<1)|bit();return v;}
    private int ue(){int z=0;while(bit()==0){if(++z>30)throw new IllegalArgumentException("SPS inválido");}return (1<<z)-1+u(z);}
    private int se(){int x=ue();return(x&1)==1?(x+1)/2:-x/2;}
    public static int[] dimensions(byte[] s){return new H264Sps().parse(s);}
    private int[] parse(byte[] s){ByteArrayOutputStream out=new ByteArrayOutputStream();for(int i=1;i<s.length;i++){if(i>=3&&s[i]==3&&s[i-1]==0&&s[i-2]==0)continue;out.write(s[i]);}b=out.toByteArray();int profile=u(8);u(8);u(8);ue();int chroma=1,sep=0;
        if(profile==100||profile==110||profile==122||profile==244||profile==44||profile==83||profile==86||profile==118||profile==128||profile==138||profile==139||profile==134||profile==135){chroma=ue();if(chroma==3)sep=bit();ue();ue();bit();if(bit()==1)for(int i=0;i<(chroma!=3?8:12);i++)if(bit()==1){int last=8,next=8;for(int j=0;j<(i<6?16:64);j++){if(next!=0)next=(last+se()+256)%256;last=next==0?last:next;}}}
        ue();int pct=ue();if(pct==0)ue();else if(pct==1){bit();se();se();int n=ue();if(n>256)throw new IllegalArgumentException("SPS POC");while(n-->0)se();}ue();bit();int w=16*(ue()+1),h=16*(ue()+1);int fm=bit();if(fm==0)bit();h*=2-fm;bit();if(bit()==1){int l=ue(),r=ue(),t=ue(),bottom=ue();int c=sep==1?0:chroma;int cx=c==0||c==3?1:2,cy=(c==1?2:1)*(2-fm);w-=cx*(l+r);h-=cy*(t+bottom);}if(w<=0||h<=0||w>8192||h>8192)throw new IllegalArgumentException("SPS resolución inválida");return new int[]{w,h};}
}
