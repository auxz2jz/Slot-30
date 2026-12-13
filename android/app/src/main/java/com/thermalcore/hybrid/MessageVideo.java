package com.thermalcore.hybrid;
import android.graphics.*;
import android.media.*;
import android.os.Build;
import android.os.SystemClock;
import java.io.*;
import java.nio.ByteBuffer;

final class MessageVideo {
 interface Progress {void set(int percent);}
 static final class SizeException extends IOException {}
 static final class Result {long bytes;double seconds;int width,height,fps;}
 static Result convert(File input,File output,double recordedSeconds,int requestedSeconds,int budget,Progress progress)throws Exception{
  MediaMetadataRetriever retriever=new MediaMetadataRetriever();
  MediaCodec codec=null;MediaMuxer mux=null;boolean started=false,muxStarted=false;
  try{
   retriever.setDataSource(input.getAbsolutePath());
   long actualMs=parse(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
   long clipUs=Math.min(requestedSeconds*1000000L,actualMs>0?actualMs*1000L:(long)(recordedSeconds*1000000));
   if(clipUs<125000)throw new IOException("clip too short");
   int sw=(int)parse(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)),sh=(int)parse(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
   int rotation=(int)parse(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
   if(rotation==90||rotation==270){int temp=sw;sw=sh;sh=temp;}
   if(sw<=0||sh<=0)throw new IOException("video geometry unavailable");
   int max=budget<=300000?320:budget<=1000000?480:640;
   double ratio=(double)sw/sh;int w=ratio>=1?max:Math.max(16,((int)(max*ratio)/16)*16),h=ratio>=1?Math.max(16,((int)(max/ratio)/16)*16):max;
   int fps=8,n=Math.max(1,(int)Math.ceil(clipUs*fps/1000000.0));double seconds=n/(double)fps;
   int bitrate=(int)Math.max(24000,Math.min(1500000,(budget-12000)*8*.72/seconds));
   MediaFormat format=MediaFormat.createVideoFormat("video/avc",w,h);format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);format.setInteger(MediaFormat.KEY_BIT_RATE,bitrate);format.setInteger(MediaFormat.KEY_FRAME_RATE,fps);format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1);
   String name=new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format);if(name==null)throw new IOException("AVC encoder unavailable");
   codec=MediaCodec.createByCodecName(name);codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);codec.start();started=true;
   mux=new MediaMuxer(output.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
   MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();int track=-1,index=0,samples=0;boolean eosIn=false,eosOut=false;long deadline=SystemClock.elapsedRealtime()+Math.max(90000,n*1400L);
   int[] argb=new int[w*h];Bitmap canvasBitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);Canvas canvas=new Canvas(canvasBitmap);Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
   try{
    while(!eosOut){
     if(SystemClock.elapsedRealtime()>deadline)throw new IOException("encode deadline");
     if(!eosIn){int in=codec.dequeueInputBuffer(10000);if(in>=0){
      if(index>=n){codec.queueInputBuffer(in,0,0,index*1000000L/fps,MediaCodec.BUFFER_FLAG_END_OF_STREAM);eosIn=true;}
      else{
       long pts=index*1000000L/fps,t=Math.min(pts,clipUs-1);
       Bitmap frame=Build.VERSION.SDK_INT>=27?retriever.getScaledFrameAtTime(t,MediaMetadataRetriever.OPTION_CLOSEST,w,h):retriever.getFrameAtTime(t,MediaMetadataRetriever.OPTION_CLOSEST);
       if(frame==null)throw new IOException("source frame unavailable");
       try{canvas.drawColor(Color.BLACK);float k=Math.min(w/(float)frame.getWidth(),h/(float)frame.getHeight()),fw=frame.getWidth()*k,fh=frame.getHeight()*k;canvas.drawBitmap(frame,null,new RectF((w-fw)/2,(h-fh)/2,(w+fw)/2,(h+fh)/2),paint);}finally{frame.recycle();}
       canvasBitmap.getPixels(argb,0,w,0,0,w,h);
       Image image=codec.getInputImage(in);if(image==null||image.getFormat()!=ImageFormat.YUV_420_888)throw new IOException("encoder input format");
       writeYuv(image,argb,w,h);
       codec.queueInputBuffer(in,0,w*h*3/2,pts,0);index++;if(index%8==0||index==n)progress.set(Math.min(95,index*95/n));
      }
     }}
     int out=codec.dequeueOutputBuffer(info,10000);
     if(out==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){if(muxStarted)throw new IOException("format changed");track=mux.addTrack(codec.getOutputFormat());mux.start();muxStarted=true;}
     else if(out>=0){try{if(info.size>0&&(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){if(!muxStarted)throw new IOException("mux not started");ByteBuffer b=codec.getOutputBuffer(out);if(b==null)throw new IOException("missing output");b.position(info.offset);b.limit(info.offset+info.size);mux.writeSampleData(track,b,info);samples++;}eosOut=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;}finally{codec.releaseOutputBuffer(out,false);}}
    }
   }finally{canvasBitmap.recycle();}
   if(!muxStarted||samples<1)throw new IOException("no video samples");mux.stop();muxStarted=false;mux.release();mux=null;
   if(output.length()>budget)throw new SizeException();
   MediaExtractor check=new MediaExtractor();try{check.setDataSource(output.getAbsolutePath());boolean valid=false;for(int i=0;i<check.getTrackCount();i++){MediaFormat f=check.getTrackFormat(i);if("video/avc".equals(f.getString(MediaFormat.KEY_MIME))){check.selectTrack(i);valid=check.getSampleTime()>=0;break;}}if(!valid)throw new IOException("MP4 verification failed");}finally{check.release();}
   Result r=new Result();r.bytes=output.length();r.seconds=seconds;r.width=w;r.height=h;r.fps=fps;return r;
  }finally{if(mux!=null){if(muxStarted)try{mux.stop();}catch(Exception ignored){}try{mux.release();}catch(Exception ignored){}}if(codec!=null){if(started)try{codec.stop();}catch(Exception ignored){}try{codec.release();}catch(Exception ignored){}}retriever.release();}
 }
 private static long parse(String s){try{return Long.parseLong(s);}catch(Exception e){return 0;}}
 private static int clamp(int x){return Math.min(255,Math.max(0,x));}
 private static final class PlaneWriter {final ByteBuffer b;final int base,row,pixel;PlaneWriter(Image.Plane p){b=p.getBuffer();base=b.position();row=p.getRowStride();pixel=p.getPixelStride();}void put(int x,int y,int v){b.put(base+y*row+x*pixel,(byte)clamp(v));}}
 private static void writeYuv(Image img,int[] p,int w,int h){
  Image.Plane[] planes=img.getPlanes();PlaneWriter yPlane=new PlaneWriter(planes[0]),uPlane=new PlaneWriter(planes[1]),vPlane=new PlaneWriter(planes[2]);
  for(int y=0;y<h;y++)for(int x=0;x<w;x++){int c=p[y*w+x],r=(c>>16)&255,g=(c>>8)&255,b=c&255;yPlane.put(x,y,((66*r+129*g+25*b+128)>>8)+16);}
  for(int y=0;y<h;y+=2)for(int x=0;x<w;x+=2){int r=0,g=0,b=0;for(int dy=0;dy<2;dy++)for(int dx=0;dx<2;dx++){int c=p[(y+dy)*w+x+dx];r+=(c>>16)&255;g+=(c>>8)&255;b+=c&255;}r/=4;g/=4;b/=4;uPlane.put(x/2,y/2,((-38*r-74*g+112*b+128)>>8)+128);vPlane.put(x/2,y/2,((112*r-94*g-18*b+128)>>8)+128);}
 }
}
