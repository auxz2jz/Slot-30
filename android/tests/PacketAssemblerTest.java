package com.thermalcore.hybrid;
import java.util.*;
public final class PacketAssemblerTest {
    static byte[] frame(){
        byte[] b=new byte[28+10332];b[0]=(byte)239;b[1]=(byte)190;
        for(int p:new int[]{8,12}){b[p]=(byte)(10332&255);b[p+1]=(byte)(10332>>8);}
        return b;
    }
    public static void main(String[] args){
        List<byte[]> received=new ArrayList<>();
        PacketAssembler a=new PacketAssembler();byte[] f=frame();
        a.push(Arrays.copyOfRange(f,0,17),17,received::add);
        if(!received.isEmpty())throw new AssertionError("premature packet");
        a.push(Arrays.copyOfRange(f,17,28),11,received::add);
        if(a.nextReadLength(16384)!=10332||a.headerInfo()==null)throw new AssertionError("header sizing");
        a.push(Arrays.copyOfRange(f,28,f.length),f.length-28,received::add);
        if(received.size()!=1||!Arrays.equals(f,received.get(0)))throw new AssertionError("split");
        byte[] mixed=new byte[3+2*f.length];Arrays.fill(mixed,0,3,(byte)7);
        System.arraycopy(f,0,mixed,3,f.length);System.arraycopy(f,0,mixed,3+f.length,f.length);
        a.push(mixed,mixed.length,received::add);
        if(received.size()!=3)throw new AssertionError("resync / concatenated");
        PacketAssembler partial=new PacketAssembler();
        byte[] full=new byte[52078];java.nio.ByteBuffer header=java.nio.ByteBuffer.wrap(full).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        full[0]=(byte)239;full[1]=(byte)190;header.putInt(8,52050);header.putInt(12,10332);header.putInt(16,41552);header.putInt(20,166);
        full[10360]=(byte)255;full[10361]=(byte)216;full[51910]=(byte)255;full[51911]=(byte)217;
        List<byte[]> done=new ArrayList<>();
        partial.push(Arrays.copyOfRange(full,0,28),28,done::add);
        if(partial.imagePreview()!=null)throw new AssertionError("header only must not preview");
        partial.push(Arrays.copyOfRange(full,28,10360),10332,done::add);
        if(partial.imagePreview().length!=10360)throw new AssertionError("thermal preview");
        partial.push(Arrays.copyOfRange(full,10360,51912),41552,done::add);
        if(partial.imagePreview().length!=51912||!done.isEmpty())throw new AssertionError("missing 166 metadata preview");
        partial.push(Arrays.copyOfRange(full,51912,52078),166,done::add);
        if(done.size()!=1||partial.imagePreview()!=null)throw new AssertionError("full frame not preview");
        System.out.println("PacketAssembler tests PASS");
    }
}
