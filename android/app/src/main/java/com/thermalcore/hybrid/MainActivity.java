package com.thermalcore.hybrid;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.*;
import android.hardware.usb.*;
import android.os.*;
import android.webkit.*;
import android.view.*;
import android.widget.Toast;
import android.util.Base64;
import org.json.*;
import java.io.*;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

public final class MainActivity extends Activity {
    private static final String ORIGIN="https://thermalcore.invalid/index.html";
    private static final String PERMISSION="com.thermalcore.hybrid.USB_PERMISSION";
    private static final int VID=0x09cb, PID=0x1996, SAVE=41;
    private UsbManager manager;
    private WebView web;
    private volatile String state="idle", stage="idle", message="";
    private volatile long bytes, packets, overwritten, badHeaders;
    private volatile boolean stop, destroyed;
    private volatile Thread worker;
    private UsbDevice pending;
    private final AtomicReference<byte[]> latest=new AtomicReference<>();
    private JSONArray trace=new JSONArray();
    private long seq, session=SystemClock.elapsedRealtime();
    private byte[] pendingSave;
    private boolean receiverRegistered;

    private synchronized void event(String kind,String detail) {
        try {
            JSONObject e=new JSONObject().put("seq",++seq).put("utcMs",System.currentTimeMillis())
                .put("elapsedMs",SystemClock.elapsedRealtime()-session).put("kind",kind)
                .put("stage",stage).put("state",state).put("detail",detail);
            trace.put(e);
            while(trace.length()>300) trace.remove(0);
            getPreferences(MODE_PRIVATE).edit().putString("native_trace",trace.toString()).apply();
        } catch(Exception ignored){}
    }
    private void transition(String s,String msg) {state=s;message=msg;event("state",s+": "+msg);}
    private synchronized String diagnosticReport() {
        try{return new JSONObject().put("version","0.2.1").put("nativeStatus",new JSONObject(statusJson()))
                .put("events",trace).toString();}catch(Exception e){return "{}";}
    }
    private String statusJson() {
        try{return new JSONObject().put("state",state).put("stage",stage).put("message",message)
            .put("bytes",bytes).put("packets",packets).put("overwritten",overwritten)
            .put("badHeaders",badHeaders).toString();}catch(Exception e){return "{}";}
    }
    private boolean matches(UsbDevice d){return d!=null&&d.getVendorId()==VID&&d.getProductId()==PID;}
    @SuppressWarnings("deprecation")
    private final BroadcastReceiver receiver=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent i){
            UsbDevice d=i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if(PERMISSION.equals(i.getAction())){
                if(pending==null)return;
                UsbDevice requested=pending;
                pending=null;
                if(!matches(d)||!requested.equals(d)||!i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED,false)||!manager.hasPermission(d)){
                    stage="permission";transition("error","USB permission denied or device unavailable");return;
                }
                if(!stop&&!destroyed) startWorker(d);
            }else if(UsbManager.ACTION_USB_DEVICE_DETACHED.equals(i.getAction())&&matches(d)){
                requestStop("camera detached");
            }
        }
    };
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        manager=(UsbManager)getSystemService(USB_SERVICE);
        try{trace=new JSONArray(getPreferences(MODE_PRIVATE).getString("native_trace","[]"));}catch(Exception ignored){}
        event("startup","Android API "+Build.VERSION.SDK_INT+"; local bundled web interface");
        IntentFilter f=new IntentFilter(PERMISSION);f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,f,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(receiver,f);
        receiverRegistered=true;
        web=new WebView(this);
        web.setBackgroundColor(0xff10151e);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        web.getSettings().setJavaScriptCanOpenWindowsAutomatically(false);
        web.getSettings().setSupportMultipleWindows(false);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}
            @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r){
                if(ORIGIN.equals(r.getUrl().toString())){
                    try{return new WebResourceResponse("text/html","UTF-8",getAssets().open("index.html"));}
                    catch(IOException e){event("asset_error",e.getClass().getSimpleName());}
                }
                return new WebResourceResponse("text/plain","UTF-8",403,"Forbidden",java.util.Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));
            }
        });
        web.addJavascriptInterface(new Bridge(),"ThermalNative");
        setContentView(web);
        web.loadUrl(ORIGIN);
    }
    public final class Bridge {
        @JavascriptInterface public void connect(){runOnUiThread(()->begin());}
        @JavascriptInterface public void disconnect(){runOnUiThread(()->requestStop("user disconnect"));}
        @JavascriptInterface public String status(){return statusJson();}
        @JavascriptInterface public String takeFrame(){
            byte[] p=latest.getAndSet(null);
            return p==null?"":Base64.encodeToString(p,Base64.NO_WRAP);
        }
        @JavascriptInterface public String diagnostics(){return diagnosticReport();}
        @JavascriptInterface public void copy(String s){
            if(s==null||s.length()>2_000_000)return;
            runOnUiThread(()->{
                ((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText("ThermalCore diagnostics",s));
                event("copy_result","diagnostics copied");
            });
        }
        @JavascriptInterface public void save(String name,String mime,String b64){
            if(b64==null||b64.length()>70_000_000||name==null||!name.matches("[A-Za-z0-9._-]{1,100}")){
                event("save_error","invalid name or size");return;
            }
            if(!Arrays.asList("application/json","image/png","video/webm","video/mp4","application/octet-stream").contains(mime))mime="application/octet-stream";
            final String type=mime;
            final byte[] data;
            try{data=Base64.decode(b64,Base64.DEFAULT);}catch(Exception e){event("save_error","invalid base64");return;}
            runOnUiThread(()->{
                if(pendingSave!=null){event("save_error","file picker already active");return;}
                pendingSave=data;
                Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type).putExtra(Intent.EXTRA_TITLE,name);
                try{startActivityForResult(i,SAVE);event("save_request","bytes="+data.length);}
                catch(Exception e){pendingSave=null;event("save_error",e.getClass().getSimpleName());}
            });
        }
    }
    @Override protected void onActivityResult(int req,int result,Intent data){
        super.onActivityResult(req,result,data);
        if(req!=SAVE)return;
        byte[] out=pendingSave;pendingSave=null;
        if(result!=RESULT_OK||data==null||data.getData()==null||out==null){event("save_cancel","No file saved");return;}
        android.net.Uri uri=data.getData();
        new Thread(()->{
            try(OutputStream s=getContentResolver().openOutputStream(uri)){
                if(s==null)throw new IOException("no output");s.write(out);s.flush();
            }catch(Exception e){event("save_error",e.getClass().getSimpleName());return;}
            event("save_result","bytes="+out.length);
            runOnUiThread(()->Toast.makeText(this,"File saved",Toast.LENGTH_SHORT).show());
        },"thermal-save").start();
    }
    private void begin(){
        if(destroyed||pending!=null||worker!=null)return;
        stop=false;bytes=packets=overwritten=badHeaders=0;latest.set(null);
        stage="detect";event("user_action","connect");
        UsbDevice d=null;
        for(UsbDevice x:manager.getDeviceList().values())if(matches(x)){d=x;break;}
        if(d==null){transition("error","FLIR ONE not found. Plug in, power on, close official app.");return;}
        event("detected","VID=09cb PID=1996 configurations="+d.getConfigurationCount());
        if(manager.hasPermission(d)){startWorker(d);return;}
        pending=d;stage="permission";transition("permission","Allow Android USB access");
        try{
            Intent i=new Intent(PERMISSION).setPackage(getPackageName());
            int flags=PendingIntent.FLAG_UPDATE_CURRENT;
            if(Build.VERSION.SDK_INT>=31)flags|=PendingIntent.FLAG_MUTABLE;
            manager.requestPermission(d,PendingIntent.getBroadcast(this,0,i,flags));
        }catch(Exception e){pending=null;transition("error","Permission request failed: "+e.getClass().getSimpleName());}
    }
    private void startWorker(UsbDevice d){
        transition("opening","Opening FLIR USB device");
        Thread t=new Thread(()->capture(d),"flir-capture");worker=t;t.start();
    }
    private void requestStop(String reason){
        stop=true;pending=null;latest.set(null);event("stop_request",reason);
        if(worker==null){stage="idle";transition("idle",reason);}else transition("stopping",reason);
    }
    private void require(boolean ok,String why)throws IOException{if(!ok)throw new IOException(why);}
    private void control(UsbDeviceConnection c,int id,int alt,byte[] data,boolean required)throws IOException{
        if(stop)throw new IOException("capture cancelled");
        stage="SET_INTERFACE "+id+" alt "+alt;
        int count=data==null?0:data.length;
        event("operation_start",stage+" payloadBytes="+count);
        int result=c.controlTransfer(0x01,0x0b,alt,id,data,count,1000);
        event("operation_result","return="+result);
        if(required)require(result==count,"USB control transfer returned "+result+" expected "+count);
    }
    private void capture(UsbDevice d){
        UsbDeviceConnection c=null;UsbInterface one=null,two=null;boolean claimed1=false,claimed2=false,started=false;
        try{
            stage="configuration 3";
            UsbConfiguration config=null;
            for(int i=0;i<d.getConfigurationCount();i++)if(d.getConfiguration(i).getId()==3){config=d.getConfiguration(i);break;}
            require(config!=null,"Configuration 3 missing");
            UsbEndpoint in=null,fileIn=null;
            for(int i=0;i<config.getInterfaceCount();i++){
                UsbInterface u=config.getInterface(i);
                if(u.getAlternateSetting()!=0)continue;
                if(u.getId()==1){one=u;for(int j=0;j<u.getEndpointCount();j++)if(u.getEndpoint(j).getAddress()==0x83)fileIn=u.getEndpoint(j);}
                if(u.getId()==2){two=u;for(int j=0;j<u.getEndpointCount();j++)if(u.getEndpoint(j).getAddress()==0x85)in=u.getEndpoint(j);}
            }
            require(one!=null&&two!=null&&in!=null&&in.getType()==UsbConstants.USB_ENDPOINT_XFER_BULK,"Required interfaces or endpoint missing");
            stage="open";c=manager.openDevice(d);require(c!=null,"openDevice returned null");event("operation_result","opened");
            stage="configuration 3";event("operation_result","setConfiguration="+c.setConfiguration(config));
            stage="claim 1";claimed1=c.claimInterface(one,true);require(claimed1,"claim interface 1 failed");event("operation_result","claimed");
            stage="claim 2";claimed2=c.claimInterface(two,true);require(claimed2,"claim interface 2 failed");event("operation_result","claimed");
            control(c,2,0,null,true);control(c,1,0,null,false);
            control(c,1,1,null,true);control(c,2,1,new byte[2],true);started=true;
            stage="bulk endpoint 0x85";transition("streaming","Waiting for complete Gen 3 frames");
            byte[] chunk=new byte[16384],drain=new byte[512];
            event("read_config","maxRead=16384 timeoutMs=1000 endpointMaxPacket="+in.getMaxPacketSize());
            PacketAssembler assembler=new PacketAssembler();
            long last=SystemClock.elapsedRealtime(),lastPacket=last,progress=last;
            long reads=0,negative=0,zero=0,drainBytes=0; boolean headerLogged=false;
            while(!stop){
                int requested=assembler.nextReadLength(chunk.length);
                long readStart=SystemClock.elapsedRealtime();
                int n=c.bulkTransfer(in,chunk,requested,1000);
                reads++;
                if(reads<=12)event("bulk_read","requested="+requested+" returned="+n+" ms="+(SystemClock.elapsedRealtime()-readStart));
                long now=SystemClock.elapsedRealtime();
                if(n>0){
                    bytes+=n;last=now;
                    long before=packets;
                    assembler.push(chunk,n,p->{
                        packets++;
                        if(latest.getAndSet(p)!=null)overwritten++;
                        if(packets==1)event("first_packet","complete Gen 3 packet bytes="+p.length);
                    });
                    badHeaders=assembler.bad;
                    if(!headerLogged&&assembler.headerInfo()!=null){headerLogged=true;event("frame_header",assembler.headerInfo());}
                    if(packets>before){lastPacket=now;message="Receiving thermal packets";}
                }else {
                    if(n<0)negative++;else zero++;
                    if(fileIn!=null){int drained=c.bulkTransfer(fileIn,drain,drain.length,5);if(drained>0)drainBytes+=drained;}
                }
                if(now-progress>=2000){event("progress","bytes="+bytes+" packets="+packets+" overwritten="+overwritten+" invalidHeaders="+badHeaders+" reads="+reads+" negative="+negative+" zero="+zero+" fileioBytes="+drainBytes+" buffered="+assembler.buffered()+" devicePresent="+manager.getDeviceList().containsValue(d));progress=now;}
                if(now-last>8000)throw new IOException("No USB bytes for 8 seconds; buffered="+assembler.buffered()+"; devicePresent="+manager.getDeviceList().containsValue(d));
                if(now-lastPacket>12000)throw new IOException("No complete supported Gen 3 packet for 12 seconds");
            }
        }catch(Exception e){
            if(!stop){event("error",e.getClass().getSimpleName()+": "+e.getMessage());transition("error",stage+": "+e.getMessage());}
        }finally{
            if(c!=null){
                try{if(started||claimed2){int k=c.controlTransfer(0x01,0x0b,0,2,null,0,500);event("cleanup","stop frame result="+k);}}catch(Exception e){event("cleanup_error",e.getClass().getSimpleName());}
                try{if(claimed1)c.controlTransfer(0x01,0x0b,0,1,null,0,500);}catch(Exception ignored){}
                try{if(claimed2)c.releaseInterface(two);if(claimed1)c.releaseInterface(one);}catch(Exception ignored){}
                try{c.close();}catch(Exception ignored){}
            }
            latest.set(null);
            if(stop){stage="idle";transition("idle","Disconnected");}
            worker=null;
            event("worker_finished","USB resources closed");
        }
    }
    @Override protected void onStop(){super.onStop();if(worker!=null)requestStop("app moved to background");}
    @Override protected void onDestroy(){
        destroyed=true;requestStop("activity destroyed");
        if(receiverRegistered)unregisterReceiver(receiver);
        if(web!=null){web.removeJavascriptInterface("ThermalNative");web.destroy();}
        super.onDestroy();
    }
}
