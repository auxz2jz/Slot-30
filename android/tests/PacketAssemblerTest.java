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
        System.out.println("PacketAssembler tests PASS");
    }
}
