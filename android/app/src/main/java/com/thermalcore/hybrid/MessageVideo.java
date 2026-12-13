package com.thermalcore.hybrid;
import android.graphics.*;
import android.media.*;
import android.os.SystemClock;
import org.json.JSONObject;
import java.io.*;
import java.nio.ByteBuffer;

final class MessageVideo {
 interface Progress {void set(int percent);}
 static final class SizeException extends IOException {}
 static final class Result {long bytes;double seconds;int width,height,fps;JSONObject timeline;}
 static final int FPS=8;static final long STEP=1000000L/FPS;
 static final class Frame {
  final byte[] y,u,v;final long hash;
  Frame(int w,int h){y=new byte[w*h];u=new byte[w*h/4];v=new byte[w*h/4];java.util.Arrays.fill(y,(byte)16);java.util.Arrays.fill(u,(byte)128);java.util.Arrays.fill(v,(byte)128);hash=0;}
  Frame(byte[] y,byte[] u,byte[] v){this.y=y;this.u=u;this.v=v;long h=1469598103934665603L;for(byte[] a:new byte[][]{y,u,v})for(int i=0;i<a.length;i+=13)h=(h^(a[i]&255))*1099511628211L;hash=h;}
 }
 static final class Plane {
  final ByteBuffer b;final int base,row,pixel;
  Plane(Image.Plane p){b=p.getBuffer();base=b.position();row=p.getRowStride();pixel=p.getPixelStride();}
  int get(int x,int y){return b.get(base+y*row+x*pixel)&255;}
  void put(int x,int y,int v){b.put(base+y*row+x*pixel,(byte)v);}
 }
 // Sequential decoder frames are scaled in YUV directly. Chroma and luma
 // use their actual row/pixel strides; no repeated time seeks or RGB roundtrip.
 static Frame scale(Image image,int w,int h,int rotation,int range){
  Rect c=image.getCropRect();int sw=c.width(),sh=c.height();if(sw<=0||sh<=0)throw new IllegalArgumentException("empty decoder crop");
  boolean turn=rotation==90||rotation==270;int rw=turn?sh:sw,rh=turn?sw:sh;
  double k=Math.min(w/(double)rw,h/(double)rh);int fw=Math.max(2,Math.min(w,((int)Math.round(rw*k))&~1)),fh=Math.max(2,Math.min(h,((int)Math.round(rh*k))&~1));int left=((w-fw)/2)&~1,top=((h-fh)/2)&~1;
  byte[] y=new byte[w*h],u=new byte[w*h/4],v=new byte[w*h/4];java.util.Arrays.fill(y,(byte)(range==MediaFormat.COLOR_RANGE_FULL?0:16));java.util.Arrays.fill(u,(byte)128);java.util.Arrays.fill(v,(byte)128);
  Plane yp=new Plane(image.getPlanes()[0]),up=new Plane(image.getPlanes()[1]),vp=new Plane(image.getPlanes()[2]);
  for(int dy=0;dy<fh;dy++)for(int dx=0;dx<fw;dx++){
   int a=Math.min(rw-1,(int)((dx+.5)*rw/fw)),b=Math.min(rh-1,(int)((dy+.5)*rh/fh)),sx,sy;
   switch(rotation){case 90:sx=b;sy=sh-1-a;break;case 180:sx=sw-1-a;sy=sh-1-b;break;case 270:sx=sw-1-b;sy=a;break;default:sx=a;sy=b;}
   sx+=c.left;sy+=c.top;y[(top+dy)*w+left+dx]=(byte)yp.get(sx,sy);
   if((dx&1)==0&&(dy&1)==0){int i=((top+dy)/2)*(w/2)+(left+dx)/2;u[i]=(byte)up.get(sx/2,sy/2);v[i]=(byte)vp.get(sx/2,sy/2);}
  }
  return new Frame(y,u,v);
 }
 static final class Encoder implements AutoCloseable {
  MediaCodec codec;MediaMuxer mux;boolean started,muxStarted,eos;int track=-1,samples,submitted;long first=-1,last=-1;final int w,h;final long deadline;
  Encoder(File output,int w,int h,int bitrate,MediaFormat source,long deadline)throws Exception{
   this.w=w;this.h=h;this.deadline=deadline;
   try{MediaFormat f=MediaFormat.createVideoFormat("video/avc",w,h);f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);f.setInteger(MediaFormat.KEY_BIT_RATE,bitrate);f.setInteger(MediaFormat.KEY_FRAME_RATE,FPS);f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1);
   // Preserve known color standard/range/transfer, otherwise leave encoder defaults.
   for(String key:new String[]{MediaFormat.KEY_COLOR_STANDARD,MediaFormat.KEY_COLOR_RANGE,MediaFormat.KEY_COLOR_TRANSFER})if(source.containsKey(key)){int x=source.getInteger(key);if(x>0)f.setInteger(key,x);}
   String name=new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(f);if(name==null)throw new IOException("AVC encoder unavailable");codec=MediaCodec.createByCodecName(name);codec.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);codec.start();started=true;mux=new MediaMuxer(output.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
   }catch(Exception e){close();throw e;}
  }
  void timeout()throws IOException{if(SystemClock.elapsedRealtime()>deadline)throw new IOException("conversion deadline");}
  void drain(long wait)throws Exception{
   MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();int out=codec.dequeueOutputBuffer(info,wait);
   if(out==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){if(muxStarted)throw new IOException("encoder format changed");track=mux.addTrack(codec.getOutputFormat());mux.start();muxStarted=true;}
   else if(out>=0){try{if(info.size>0&&(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){if(!muxStarted)throw new IOException("mux not started");ByteBuffer b=codec.getOutputBuffer(out);if(b==null)throw new IOException("missing encoded buffer");b.position(info.offset);b.limit(info.offset+info.size);mux.writeSampleData(track,b,info);if(first<0)first=info.presentationTimeUs;last=Math.max(last,info.presentationTimeUs);samples++;}eos=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;}finally{codec.releaseOutputBuffer(out,false);}}
  }
  void send(Frame frame)throws Exception{
   int in;while((in=codec.dequeueInputBuffer(10000))<0){timeout();drain(10000);}
   Image image=codec.getInputImage(in);if(image==null||image.getFormat()!=ImageFormat.YUV_420_888)throw new IOException("encoder input format");Plane y=new Plane(image.getPlanes()[0]),u=new Plane(image.getPlanes()[1]),v=new Plane(image.getPlanes()[2]);
   for(int row=0;row<h;row++)for(int col=0;col<w;col++)y.put(col,row,frame.y[row*w+col]&255);
   for(int row=0;row<h/2;row++)for(int col=0;col<w/2;col++){int i=row*(w/2)+col;u.put(col,row,frame.u[i]&255);v.put(col,row,frame.v[i]&255);}
   codec.queueInputBuffer(in,0,w*h*3/2,submitted*STEP,0);submitted++;drain(0);
  }
  void finish()throws Exception{int in;while((in=codec.dequeueInputBuffer(10000))<0){timeout();drain(10000);}codec.queueInputBuffer(in,0,0,submitted*STEP,MediaCodec.BUFFER_FLAG_END_OF_STREAM);while(!eos){timeout();drain(10000);}if(!muxStarted||samples!=submitted||samples<1)throw new IOException("encoded frame count mismatch");mux.stop();muxStarted=false;mux.release();mux=null;}
  @Override public void close(){if(mux!=null){if(muxStarted)try{mux.stop();}catch(Exception ignored){}try{mux.release();}catch(Exception ignored){}}if(codec!=null){if(started)try{codec.stop();}catch(Exception ignored){}try{codec.release();}catch(Exception ignored){}}}
 }
 static Result convert(File input,File output,double recordedSeconds,int requestedSeconds,int budget,Progress progress)throws Exception{
  MediaExtractor extractor=new MediaExtractor();MediaCodec decoder=null;Encoder encoder=null;boolean decoderStarted=false;
  try{
   extractor.setDataSource(input.getAbsolutePath());MediaFormat src=null;int track=-1;String mime=null;
   for(int i=0;i<extractor.getTrackCount();i++){MediaFormat f=extractor.getTrackFormat(i);String t=f.getString(MediaFormat.KEY_MIME);if(t!=null&&t.startsWith("video/")){src=f;track=i;mime=t;break;}}
   if(src==null)throw new IOException("no source video track");extractor.selectTrack(track);
   int sw=src.getInteger(MediaFormat.KEY_WIDTH),sh=src.getInteger(MediaFormat.KEY_HEIGHT),rotation=src.containsKey(MediaFormat.KEY_ROTATION)?src.getInteger(MediaFormat.KEY_ROTATION):0;rotation=((rotation%360)+360)%360;
   if(rotation==90||rotation==270){int t=sw;sw=sh;sh=t;}
   if(sw<=0||sh<=0)throw new IOException("invalid source geometry");
   int max=budget<=300000?320:budget<=1000000?480:640;double ratio=(double)sw/sh;int w=ratio>=1?max:Math.max(16,((int)(max*ratio)/16)*16),h=ratio>=1?Math.max(16,((int)(max/ratio)/16)*16):max;
   long limit=requestedSeconds*1000000L;int wanted=requestedSeconds*FPS;double estimate=Math.min(requestedSeconds,recordedSeconds);
   int bitrate=(int)Math.max(24000,Math.min(1500000,(budget-12000)*8*.70/Math.max(.125,estimate)));
   long deadline=SystemClock.elapsedRealtime()+Math.max(90000,wanted*1400L);
   int range=src.containsKey(MediaFormat.KEY_COLOR_RANGE)?src.getInteger(MediaFormat.KEY_COLOR_RANGE):MediaFormat.COLOR_RANGE_LIMITED;
   // Decoder outputs original orientation as YUV images; rotate explicitly.
   src.setInteger(MediaFormat.KEY_ROTATION,0);src.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
   decoder=MediaCodec.createDecoderByType(mime);decoder.configure(src,null,null,0);decoder.start();decoderStarted=true;
   encoder=new Encoder(output,w,h,bitrate,src,deadline);
   MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();boolean inputEos=false,outputEos=false,done=false;
   long first=-1,last=-1,interval=STEP,firstInput=-1,lastInput=-1,prevHash=0,lastChosenHash=0;int packets=0,decoded=0,changes=0,selectedChanges=0,nonMonotonic=0,selected=0;Frame held=null;boolean hasChosen=false;
   while(!done&&!outputEos){
    if(SystemClock.elapsedRealtime()>deadline)throw new IOException("decode deadline");
    if(!inputEos){int in=decoder.dequeueInputBuffer(10000);if(in>=0){ByteBuffer b=decoder.getInputBuffer(in);if(b==null)throw new IOException("missing decoder input");b.clear();int size=extractor.readSampleData(b,0);
      if(size<0){decoder.queueInputBuffer(in,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputEos=true;}else{long pts=extractor.getSampleTime();if(firstInput<0)firstInput=pts;lastInput=pts;packets++;decoder.queueInputBuffer(in,0,size,pts,0);extractor.advance();}}}
    int out=decoder.dequeueOutputBuffer(info,10000);
    if(out==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){MediaFormat f=decoder.getOutputFormat();if(f.containsKey(MediaFormat.KEY_COLOR_RANGE))range=f.getInteger(MediaFormat.KEY_COLOR_RANGE);}
    else if(out>=0){try{
      outputEos=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
      if(info.size>0&&(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
       long absolute=info.presentationTimeUs;if(first<0)first=absolute;long t=absolute-first;
       if(last>=0&&t<=last){nonMonotonic++;continue;}
       if(last>=0)interval=Math.max(1,Math.min(500000,t-last));
       // Hold the previous genuine frame until the next presentation timestamp.
       while(held!=null&&encoder.submitted<wanted&&encoder.submitted*STEP<t){encoder.send(held);if(!hasChosen||held.hash!=lastChosenHash){selectedChanges++;lastChosenHash=held.hash;hasChosen=true;}if(encoder.submitted%8==0)progress.set(Math.min(95,encoder.submitted*95/wanted));}
       if(encoder.submitted>=wanted){done=true;continue;}
       Image image=decoder.getOutputImage(out);if(image==null||image.getFormat()!=ImageFormat.YUV_420_888)throw new IOException("decoder YUV image unavailable");
       Frame next;try{next=scale(image,w,h,rotation,range);}finally{image.close();}
       if(decoded==0||next.hash!=prevHash)changes++;prevHash=next.hash;decoded++;held=next;last=t;selected++;
      }
    }finally{decoder.releaseOutputBuffer(out,false);}}
   }
   if(held==null)throw new IOException("no decoded source frames");
   long end=Math.min(limit,last+interval);
   while(encoder.submitted<wanted&&encoder.submitted*STEP<end){encoder.send(held);if(!hasChosen||held.hash!=lastChosenHash){selectedChanges++;lastChosenHash=held.hash;hasChosen=true;}}
   if(decoded>2&&changes>2&&selectedChanges<2&&encoder.submitted>8)throw new IOException("moving source became static during frame selection");
   encoder.finish();
   if(output.length()>budget)throw new SizeException();
   int verified=0;long verifiedFirst=-1,verifiedLast=-1;MediaExtractor check=new MediaExtractor();try{check.setDataSource(output.getAbsolutePath());for(int i=0;i<check.getTrackCount();i++){MediaFormat f=check.getTrackFormat(i);if("video/avc".equals(f.getString(MediaFormat.KEY_MIME))){check.selectTrack(i);while(check.getSampleTime()>=0){long t=check.getSampleTime();if(verifiedFirst<0)verifiedFirst=t;verifiedLast=Math.max(verifiedLast,t);verified++;if(!check.advance())break;}break;}}}finally{check.release();}
   if(verified!=encoder.submitted||verifiedFirst!=0||Math.abs(verifiedLast-(verified-1)*STEP)>1000)throw new IOException("MP4 sample timeline verification failed");
   Result r=new Result();r.bytes=output.length();r.seconds=verified/(double)FPS;r.width=w;r.height=h;r.fps=FPS;r.timeline=new JSONObject().put("method","sequential MediaExtractor/MediaCodec").put("sourceMime",mime).put("sourceSamplesFed",packets).put("firstInputPtsUs",firstInput).put("lastInputPtsUs",lastInput).put("decodedFrames",decoded).put("lastDecodedRelativePtsUs",last).put("nonMonotonicFrames",nonMonotonic).put("decodedFrameChanges",changes).put("selectedFrameChanges",selectedChanges).put("encodedFrames",encoder.samples).put("verifiedSamples",verified).put("lastOutputPtsUs",verifiedLast).put("rotation",rotation).put("colorRange",range);return r;
  }finally{if(encoder!=null)encoder.close();if(decoder!=null){if(decoderStarted)try{decoder.stop();}catch(Exception ignored){}try{decoder.release();}catch(Exception ignored){}}extractor.release();}
 }
}
