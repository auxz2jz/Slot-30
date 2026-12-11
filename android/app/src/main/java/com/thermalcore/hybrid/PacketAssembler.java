package com.thermalcore.hybrid;
import java.util.Arrays;
import java.util.function.Consumer;
/** Bounded assembler for FLIR ONE Gen 3 frames. Complete packets and explicitly separate diagnostic previews. */
final class PacketAssembler {
    private static final int MAX=4*1024*1024;
    private final byte[] buf=new byte[MAX+65536+28];
    private int used;
    long bad;
    private long u32(int p){return (buf[p]&255L)|((buf[p+1]&255L)<<8)|((buf[p+2]&255L)<<16)|((buf[p+3]&255L)<<24);}
    int buffered(){return used;}
    String headerInfo(){
        if(used<28||(buf[0]&255)!=239||(buf[1]&255)!=190||buf[2]!=0||buf[3]!=0)return null;
        return "magic=EFBE0000 payload="+u32(8)+" thermal="+u32(12)+" jpeg="+u32(16)+" status="+u32(20)+" buffered="+used;
    }
    /** Copy only the received image prefix of an incomplete frame. Original header preserved. */
    byte[] imagePreview(){
        if(headerInfo()==null)return null;
        long len=u32(8),thermal=u32(12),jpg=u32(16),status=u32(20);
        if(thermal!=10332||len>MAX||len<thermal+jpg+status||used>=28+len||used<28+thermal)return null;
        int end=28+(int)thermal;
        // Include JPEG only when its declared bytes have arrived and JPEG markers match.
        if(jpg>=4&&used>=end+jpg&&(buf[end]&255)==255&&(buf[end+1]&255)==216){
            int jend=end+(int)jpg;boolean eoi=false;
            for(int k=jend-2;k>=end+2&&k>=jend-64;k--){if((buf[k]&255)==255&&(buf[k+1]&255)==217){eoi=true;break;}}
            if(eoi)end=jend;
        }
        return Arrays.copyOf(buf,end);
    }
    int nextReadLength(int max){
        if(used>=28&&headerInfo()!=null){
            long remaining=28+u32(8)-used;
            if(remaining>0&&remaining<=MAX)return (int)Math.min(max,remaining);
        }
        return max;
    }
    void push(byte[] input,int n,Consumer<byte[]> emit){
        if(n<0||n>input.length||n>65536)throw new IllegalArgumentException("chunk size");
        if(used+n>buf.length){used=0;bad++;}
        System.arraycopy(input,0,buf,used,n);used+=n;
        int pos=0;
        while(used-pos>=28){
            if((buf[pos]&255)!=239||(buf[pos+1]&255)!=190||buf[pos+2]!=0||buf[pos+3]!=0){pos++;continue;}
            long len=u32(pos+8),thermal=u32(pos+12),jpg=u32(pos+16),status=u32(pos+20);
            if(thermal!=10332||len>MAX||len<thermal+jpg+status){pos++;bad++;continue;}
            int end=pos+28+(int)len;
            if(end>used)break;
            emit.accept(Arrays.copyOfRange(buf,pos,end));pos=end;
        }
        if(pos>0){System.arraycopy(buf,pos,buf,0,used-pos);used-=pos;}
    }
}
