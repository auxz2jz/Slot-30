package com.thermalcore.hybrid;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.*;
import android.hardware.usb.*;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.ImageReader;
import android.media.Image;
import android.graphics.ImageFormat;
import android.util.Size;
import android.content.pm.PackageManager;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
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
    private volatile boolean stop, destroyed, needsDetach;
    private volatile long attempt;
    private volatile String testMode="live", lastOutcome="not_run";
    private volatile long detachCount, attachCount;
    private volatile String resultsJson="{}";
    private volatile long observationStart, observationDuration;
    private volatile boolean attemptActive;
    private volatile int displayDegrees=0;
    private volatile boolean immersive=false;
    private CameraManager phoneCameras;
    private String torchCameraId;
    private volatile boolean torchSupported,torchAvailable,torchOn,torchPending,torchOwned,torchForeground;
    private boolean torchCallbackRegistered;
    private volatile String torchMessage="Checking phone flashlight";
    private static final int PHONE_CAMERA_PERMISSION=82;
    private final Handler phoneHandler=new Handler(Looper.getMainLooper());
    private volatile String phoneInventoryJson="",phoneStatusJson="{\"status\":\"NOT RUN\",\"message\":\"Not tested\"}";
    private final AtomicReference<byte[]> phoneJpeg=new AtomicReference<>();
    private CameraDevice comparisonCamera;
    private CameraCaptureSession comparisonSession;
    private ImageReader comparisonReader;
    private int phoneGeneration;
    private boolean phoneBusy,phonePermissionPending,phoneCaptureAfterPermission,phoneRepeating,phoneWaitingTorch;
    private long phoneFrameCount,phoneLastFrameNs,phoneLastArrivalNs,phoneBytesTotal,phoneLastEventMs;
    private volatile String phoneFrameMeta="{}";
    private final Object phoneFrameLock=new Object();
    private long phoneStartMs,phoneStartPackets;
    private volatile long liveStartedAt,lastPacketAt,liveRestartCount,liveEndedAt;
    private volatile String stopReason="";
    private final String sessionId=java.util.UUID.randomUUID().toString();
    private static final String VERSION="0.3.8";
    private volatile Thread worker;
    private UsbDevice pending;
    private final AtomicReference<byte[]> latest=new AtomicReference<>();
    private final AtomicReference<byte[]> preview=new AtomicReference<>();
    private volatile long recoveredPreviews;
    private JSONArray trace=new JSONArray();
    private long seq, session=SystemClock.elapsedRealtime();
    private byte[] pendingSave;
    private volatile String messageVideoJson="{\"state\":\"idle\"}";
    private volatile File preparedVideo;
    private boolean messageVideoWorking;
    private synchronized void messageVideoState(String state,int progress,String message){try{messageVideoJson=new JSONObject().put("state",state).put("progress",progress).put("message",message).toString();}catch(Exception ignored){}}
    private synchronized void prepareMessageVideo(String b64,String mime,double recordedSeconds,int seconds,int budget){
        if(messageVideoWorking)return;
        if(b64==null||b64.length()>70_000_000||!Double.isFinite(recordedSeconds)||recordedSeconds<=0||!Arrays.asList(5,10,15,30).contains(seconds)||!Arrays.asList(300000,1000000,5000000).contains(budget)||mime==null||!(mime.startsWith("video/webm")||mime.startsWith("video/mp4"))){messageVideoState("error",0,"Invalid source or clip settings");event("message_video_error","invalid source/settings");return;}
        messageVideoWorking=true;preparedVideo=null;messageVideoState("working",0,"Preparing");final long start=SystemClock.elapsedRealtime();
        new Thread(()->{File input=null,output=null;try{File dir=new File(getCacheDir(),"message_video");if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("cache unavailable");File[] old=dir.listFiles();if(old!=null)for(File f:old)if(System.currentTimeMillis()-f.lastModified()>86400000L)f.delete();input=File.createTempFile("source-",mime.startsWith("video/mp4")?".mp4":".webm",dir);try(FileOutputStream out=new FileOutputStream(input)){out.write(Base64.decode(b64,Base64.DEFAULT));}output=new File(dir,"thermal-"+java.util.UUID.randomUUID().toString().replace("-","")+".mp4");MessageVideo.Result r=MessageVideo.convert(input,output,recordedSeconds,seconds,budget,p->messageVideoState("working",p,"Encoding"));if(destroyed)throw new IOException("activity closed");preparedVideo=output;messageVideoJson=new JSONObject().put("state","ready").put("progress",100).put("bytes",r.bytes).put("seconds",r.seconds).put("width",r.width).put("height",r.height).put("fps",r.fps).put("targetBytes",budget).put("ms",SystemClock.elapsedRealtime()-start).put("codec","video/avc").put("timeline",r.timeline).toString();event("message_video_ready","bytes="+r.bytes+" seconds="+r.seconds+" "+r.width+"x"+r.height+" ms="+(SystemClock.elapsedRealtime()-start));}catch(Exception e){if(output!=null)output.delete();preparedVideo=null;String reason=e instanceof MessageVideo.SizeException?"File exceeds target. Choose shorter clip or larger target.":"MP4 conversion failed ("+e.getClass().getSimpleName()+"). Try a short recording or a different size.";messageVideoState("error",0,reason);event("message_video_error",e.getClass().getSimpleName()+" reason="+String.valueOf(e.getMessage()).replaceAll("[\\r\\n]"," ").substring(0,Math.min(160,String.valueOf(e.getMessage()).replaceAll("[\\r\\n]"," ").length()))+" ms="+(SystemClock.elapsedRealtime()-start));}finally{if(input!=null)input.delete();synchronized(MainActivity.this){messageVideoWorking=false;}}},"thermal-message-video").start();
    }
    private void sharePreparedVideo(){File f=preparedVideo;if(f==null||!f.isFile()){event("message_video_share_error","no prepared file");return;}android.net.Uri uri=android.net.Uri.parse("content://"+getPackageName()+".messagevideo/"+f.getName());Intent i=new Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);i.setClipData(ClipData.newUri(getContentResolver(),"Thermal video",uri));try{startActivity(Intent.createChooser(i,"Share thermal video"));event("message_video_share","chooser opened bytes="+f.length());}catch(Exception e){event("message_video_share_error",e.getClass().getSimpleName());Toast.makeText(this,"Unable to open share menu",Toast.LENGTH_SHORT).show();}}
    private void savePreparedVideo(){File f=preparedVideo;if(f==null||!f.isFile()||pendingSave!=null){event("message_video_save_error","no file or picker busy");return;}try{pendingSave=java.nio.file.Files.readAllBytes(f.toPath());Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/mp4").putExtra(Intent.EXTRA_TITLE,"thermal-message-"+System.currentTimeMillis()+".mp4");startActivityForResult(i,SAVE);event("message_video_save","picker opened bytes="+f.length());}catch(Exception e){pendingSave=null;event("message_video_save_error",e.getClass().getSimpleName());}}

    private boolean receiverRegistered;

    private synchronized void event(String kind,String detail) {
        try {
            JSONObject e=new JSONObject().put("version",VERSION).put("session",sessionId).put("attempt",attempt).put("seq",++seq).put("utcMs",System.currentTimeMillis())
                .put("elapsedMs",SystemClock.elapsedRealtime()-session).put("kind",kind)
                .put("stage",stage).put("state",state).put("detail",detail);
            trace.put(e);
            while(trace.length()>600) trace.remove(0);
            getPreferences(MODE_PRIVATE).edit().putString("native_trace",trace.toString()).apply();
        } catch(Exception ignored){}
    }
    private void transition(String s,String msg) {state=s;message=msg;event("state",s+": "+msg);}
    private synchronized String diagnosticReport() {
        try{return new JSONObject().put("version",VERSION).put("environment",environment()).put("needsDetach",needsDetach).put("nativeStatus",new JSONObject(statusJson()))
                .put("phoneCameraInventory",phoneInventoryJson.isEmpty()?JSONObject.NULL:new JSONObject(phoneInventoryJson)).put("phoneCameraTest",new JSONObject(phoneStatusJson)).put("messageVideo",new JSONObject(messageVideoJson)).put("events",trace).toString();}catch(Exception e){return "{}";}
    }
    private synchronized void result(String outcome,String reason){
        try{JSONObject all=new JSONObject(resultsJson);all.put(testMode,new JSONObject().put("outcome",outcome).put("reason",reason).put("attempt",attempt).put("utcMs",System.currentTimeMillis()).put("frames",packets).put("bytes",bytes));resultsJson=all.toString();getPreferences(MODE_PRIVATE).edit().putString("isolation_results_v025",resultsJson).apply();event("isolation_ui_result",testMode+" "+outcome+" "+reason);}
        catch(Exception e){event("result_error",e.getClass().getSimpleName());}
    }
    private String statusJson() {
        try{return new JSONObject().put("state",state).put("stage",stage).put("message",message)
            .put("bytes",bytes).put("packets",packets).put("overwritten",overwritten)
            .put("badHeaders",badHeaders).put("recoveredPreviews",recoveredPreviews).put("attempt",attempt).put("needsDetach",needsDetach).put("workerActive",worker!=null).put("testMode",testMode).put("lastOutcome",lastOutcome).put("detachCount",detachCount).put("attachCount",attachCount).put("displayRotationDegrees",displayDegrees).put("immersive",immersive).put("torch",new JSONObject(torchStatusJson())).put("attemptActive",attemptActive).put("liveDurationMs",liveStartedAt==0?0:Math.max(0,(attemptActive?SystemClock.elapsedRealtime():liveEndedAt)-liveStartedAt)).put("lastPacketAgeMs",lastPacketAt==0?-1:Math.max(0,SystemClock.elapsedRealtime()-lastPacketAt)).put("liveRestarts",liveRestartCount).put("stopReason",stopReason).put("results",new JSONObject(resultsJson)).put("remainingMs",observationDuration>0?Math.max(0,observationDuration-(SystemClock.elapsedRealtime()-observationStart)):0).toString();}catch(Exception e){return "{}";}
    }
    private JSONObject environment() throws JSONException {
        JSONObject j=new JSONObject().put("androidApi",Build.VERSION.SDK_INT).put("androidRelease",Build.VERSION.RELEASE)
            .put("manufacturer",Build.MANUFACTURER).put("model",Build.MODEL).put("supportedAbis",new JSONArray(Arrays.asList(Build.SUPPORTED_ABIS)));
        if(Build.VERSION.SDK_INT>=26){android.content.pm.PackageInfo p=WebView.getCurrentWebViewPackage();if(p!=null)j.put("webViewVersion",p.versionName);}
        Intent b=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if(b!=null)j.put("phoneBatteryPercent",b.getIntExtra(BatteryManager.EXTRA_LEVEL,-1)).put("phoneBatteryScale",b.getIntExtra(BatteryManager.EXTRA_SCALE,-1)).put("phoneBatteryStatus",b.getIntExtra(BatteryManager.EXTRA_STATUS,-1)).put("phoneBatteryPlugged",b.getIntExtra(BatteryManager.EXTRA_PLUGGED,-1));
        return j;
    }
    private void inventory(UsbDevice d){
        event("usb_inventory","VID="+Integer.toHexString(d.getVendorId())+" PID="+Integer.toHexString(d.getProductId())+" usbDeviceVersion="+d.getVersion()+" deviceClass="+d.getDeviceClass()+" configurations="+d.getConfigurationCount());
        for(int i=0;i<d.getConfigurationCount();i++){
            UsbConfiguration c=d.getConfiguration(i);
            event("usb_configuration","id="+c.getId()+" maxPowerMa="+c.getMaxPower()+" selfPowered="+c.isSelfPowered()+" remoteWakeup="+c.isRemoteWakeup());
            for(int k=0;k<c.getInterfaceCount();k++){
                UsbInterface u=c.getInterface(k);StringBuilder ep=new StringBuilder();
                for(int n=0;n<u.getEndpointCount();n++){UsbEndpoint e=u.getEndpoint(n);ep.append(" addr=").append(Integer.toHexString(e.getAddress())).append(" type=").append(e.getType()).append(" maxPacket=").append(e.getMaxPacketSize()).append(" interval=").append(e.getInterval());}
                event("usb_interface","id="+u.getId()+" alt="+u.getAlternateSetting()+" class="+u.getInterfaceClass()+" subclass="+u.getInterfaceSubclass()+" protocol="+u.getInterfaceProtocol()+ep);
            }
        }
    }
    private void query(UsbDeviceConnection c,String phase,String label,int type,int req,int idx,int len){
        byte[] b=new byte[len];long t=SystemClock.elapsedRealtime();
        try{
            int n=c.controlTransfer(type,req,0,idx,b,len,350);
            StringBuilder value=new StringBuilder();
            for(int k=0;k<Math.min(n,len);k++)value.append(String.format(java.util.Locale.ROOT,"%02x",b[k]&255));
            event("usb_readonly_probe",phase+" "+label+" type="+Integer.toHexString(type)+" req="+req+" index="+idx+" requested="+len+" returned="+n+" valueHex="+value+" ms="+(SystemClock.elapsedRealtime()-t));
        }catch(Exception e){event("probe_error",phase+" "+label+" "+e.getClass().getSimpleName());}
    }
    private void probe(UsbDeviceConnection c,String phase,boolean interfaces){
        query(c,phase,"GET_CONFIGURATION",0x80,8,0,1);
        query(c,phase,"GET_STATUS device",0x80,0,0,2);
        if(interfaces){
            query(c,phase,"GET_INTERFACE 1",0x81,10,1,1);
            query(c,phase,"GET_INTERFACE 2",0x81,10,2,1);
            query(c,phase,"GET_STATUS endpoint 85",0x82,0,0x85,2);
        }
    }
    private boolean matches(UsbDevice d){return d!=null&&d.getVendorId()==VID&&d.getProductId()==PID;}
    @SuppressWarnings("deprecation")
    private final BroadcastReceiver receiver=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent i){
            UsbDevice d=i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if(PERMISSION.equals(i.getAction())){
                event("permission_callback","matchingDevice="+matches(d)+" granted="+i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED,false));
                if(pending==null)return;
                UsbDevice requested=pending;
                pending=null;
                if(!matches(d)||!requested.equals(d)||!i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED,false)||!manager.hasPermission(d)){
                    stage="permission";transition("error","USB permission denied or device unavailable");lastOutcome="permission_denied";result("NOT RUN","USB permission denied or device unavailable");attemptActive=false;return;
                }
                if(!stop&&!destroyed) startWorker(d);
            }else if(UsbManager.ACTION_USB_DEVICE_DETACHED.equals(i.getAction())&&matches(d)){
                detachCount++;needsDetach=false;event("usb_detached","FLIR detached; mode="+testMode+" workerActive="+(worker!=null));if(worker!=null)lastOutcome="detached_during_"+stage;requestStop("camera detached");
            }else if(UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction())&&matches(d)){
                attachCount++;event("usb_attached","FLIR attached; permission="+manager.hasPermission(d)+" mode="+testMode);
            }
        }
    };
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        updateDisplayRotation();
        manager=(UsbManager)getSystemService(USB_SERVICE);
        try{trace=new JSONArray(getPreferences(MODE_PRIVATE).getString("native_trace","[]"));}catch(Exception ignored){}
        try{JSONObject saved=new JSONObject(getPreferences(MODE_PRIVATE).getString("isolation_results_v025","{}"));for(String mode:Arrays.asList("open","configure","claim","stream","reference","live")){JSONObject row=saved.optJSONObject(mode);if(row!=null&&Arrays.asList("RUNNING","LIVE").contains(row.optString("outcome"))){row.put("outcome","INCOMPLETE").put("reason","Previous app session ended before completion");}}resultsJson=saved.toString();}catch(Exception ignored){}
        event("startup","Android API "+Build.VERSION.SDK_INT+"; local bundled web interface");
        try{event("environment",environment().toString());}catch(Exception e){event("environment_error",e.getClass().getSimpleName());}
        IntentFilter f=new IntentFilter(PERMISSION);f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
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
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        initPhoneTorch();
        web.loadUrl(ORIGIN);
    }
    @SuppressWarnings("deprecation") private void updateDisplayRotation(){
        int degrees=getWindowManager().getDefaultDisplay().getRotation()*90;
        if(displayDegrees!=degrees){displayDegrees=degrees;event("display_rotation","degrees="+degrees);}
    }
    @Override public void onConfigurationChanged(android.content.res.Configuration config){super.onConfigurationChanged(config);updateDisplayRotation();}
    @Override public void onWindowFocusChanged(boolean focused){super.onWindowFocusChanged(focused);if(focused)updateDisplayRotation();}
    @SuppressWarnings("deprecation") private void applyViewerImmersive(boolean enabled){
        immersive=enabled;
        getWindow().getDecorView().setSystemUiVisibility(enabled?
            View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_STABLE:0);
        event("immersive","enabled="+enabled);
    }
    @Override public void onBackPressed(){
        if(immersive){applyViewerImmersive(false);web.evaluateJavascript("window.thermalExitFullscreen && window.thermalExitFullscreen()",null);}
        else super.onBackPressed();
    }
    private final CameraManager.TorchCallback torchCallback=new CameraManager.TorchCallback(){
        @Override public void onTorchModeChanged(String id,boolean enabled){
            if(!id.equals(torchCameraId))return;
            torchAvailable=true;torchOn=enabled;torchPending=false;if(!enabled)torchOwned=false;
            torchMessage=enabled?"Phone flashlight on":"Phone flashlight off";
            event("torch_state","available=true enabled="+enabled);
            if(enabled&&torchOwned&&!torchForeground)releasePhoneTorch("not foreground");
        }
        @Override public void onTorchModeUnavailable(String id){
            if(!id.equals(torchCameraId))return;
            torchAvailable=false;torchOn=false;torchPending=false;torchOwned=false;
            torchMessage="Phone flashlight temporarily unavailable";
            event("torch_state","available=false");
        }
    };
    private String torchStatusJson(){
        try{return new JSONObject().put("supported",torchSupported).put("available",torchAvailable).put("on",torchOn).put("pending",torchPending).put("message",torchMessage).toString();}
        catch(Exception e){return "{}";}
    }
    private void initPhoneTorch(){
        try{
            phoneCameras=(CameraManager)getSystemService(CAMERA_SERVICE);
            if(phoneCameras!=null)for(String id:phoneCameras.getCameraIdList()){
                CameraCharacteristics c=phoneCameras.getCameraCharacteristics(id);
                if(Boolean.TRUE.equals(c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE))&&Integer.valueOf(CameraCharacteristics.LENS_FACING_BACK).equals(c.get(CameraCharacteristics.LENS_FACING))){torchCameraId=id;break;}
            }
            torchSupported=torchCameraId!=null;
            torchMessage=torchSupported?"Waiting for flashlight availability":"No rear flashlight available";
            if(torchSupported){phoneCameras.registerTorchCallback(torchCallback,new Handler(Looper.getMainLooper()));torchCallbackRegistered=true;}
            event("torch_inventory","rearFlashAvailable="+torchSupported);
        }catch(Exception e){torchSupported=false;torchMessage="Flashlight detection failed";event("torch_error","inventory "+e.getClass().getSimpleName());}
    }
    private void changePhoneTorch(boolean enabled){
        if(phoneBusy){event("torch_blocked","phone capture active");return;}
        if(!torchSupported||phoneCameras==null||!torchAvailable||!torchForeground){torchMessage="Phone flashlight unavailable";event("torch_blocked","available="+torchAvailable+" foreground="+torchForeground);return;}
        if(torchPending)return;
        long t=SystemClock.elapsedRealtime();torchPending=true;event("torch_request","enabled="+enabled);
        try{
            phoneCameras.setTorchMode(torchCameraId,enabled);torchOwned=enabled;torchMessage="Waiting for flashlight confirmation";
            event("torch_request_result","accepted=true ms="+(SystemClock.elapsedRealtime()-t));
            new Handler(Looper.getMainLooper()).postDelayed(()->{if(torchPending){torchPending=false;torchMessage="Flashlight confirmation timed out";event("torch_timeout","no callback");}},2000);
        }catch(Exception e){torchPending=false;torchMessage=e instanceof SecurityException?"Android denied flashlight access":"Unable to change phone flashlight";event("torch_error",e.getClass().getSimpleName()+(e instanceof CameraAccessException?" reason="+((CameraAccessException)e).getReason():"")+" ms="+(SystemClock.elapsedRealtime()-t));}
    }
    private void releasePhoneTorch(String reason){
        if(!torchOwned||phoneCameras==null||torchCameraId==null)return;
        try{phoneCameras.setTorchMode(torchCameraId,false);torchOwned=false;torchPending=false;event("torch_release",reason);}
        catch(Exception e){event("torch_error","release "+e.getClass().getSimpleName());}
    }
    private static JSONArray numbers(float[] a){JSONArray out=new JSONArray();if(a!=null)for(float x:a)try{out.put(Float.isFinite(x)?(double)x:JSONObject.NULL);}catch(Exception ignored){}return out;}
    private void phoneState(String status,String msg,long count,long sensorNs){
        try{phoneStatusJson=new JSONObject().put("status",status).put("message",msg).put("ms",phoneStartMs==0?0:SystemClock.elapsedRealtime()-phoneStartMs).put("bytes",count).put("sensorTimestampNs",sensorNs).put("preview",phoneRepeating).put("phoneFrames",phoneFrameCount).put("phoneBytesTotal",phoneBytesTotal).put("phoneArrivalElapsedNs",phoneLastArrivalNs).put("flirPacketsSinceStart",Math.max(0,packets-phoneStartPackets)).put("flirStreaming","streaming".equals(state)).toString();if(!"STREAMING".equals(status)||SystemClock.elapsedRealtime()-phoneLastEventMs>=2000){phoneLastEventMs=SystemClock.elapsedRealtime();event("phone_camera_test",status+" "+msg+" bytes="+count+" frames="+phoneFrameCount+" elapsedMs="+(phoneStartMs==0?0:SystemClock.elapsedRealtime()-phoneStartMs));}}catch(Exception ignored){}
    }
    private String scanPhoneCameras() throws Exception{
        long t=SystemClock.elapsedRealtime();CameraManager cm=(CameraManager)getSystemService(CAMERA_SERVICE);if(cm==null)throw new IllegalStateException("no camera service");
        Map<String,String> aliases=new LinkedHashMap<>();String[] logical=cm.getCameraIdList();for(String id:logical)aliases.put(id,"camera "+(aliases.size()+1));
        if(Build.VERSION.SDK_INT>=28)for(String id:logical)for(String child:cm.getCameraCharacteristics(id).getPhysicalCameraIds())if(!aliases.containsKey(child))aliases.put(child,"camera "+(aliases.size()+1));
        JSONArray cameras=new JSONArray();String chosen=null;
        for(Map.Entry<String,String> item:aliases.entrySet()){String id=item.getKey();try{
            CameraCharacteristics c=cm.getCameraCharacteristics(id);Integer facing=c.get(CameraCharacteristics.LENS_FACING);boolean rear=Integer.valueOf(CameraCharacteristics.LENS_FACING_BACK).equals(facing);
            JSONObject j=new JSONObject().put("label",item.getValue()).put("rear",rear).put("facing",facing==null?JSONObject.NULL:facing).put("orientation",c.get(CameraCharacteristics.SENSOR_ORIENTATION)).put("focalLengthsMm",numbers(c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS))).put("intrinsics",numbers(c.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION))).put("poseTranslationMeters",numbers(c.get(CameraCharacteristics.LENS_POSE_TRANSLATION))).put("poseRotationQuaternion",numbers(c.get(CameraCharacteristics.LENS_POSE_ROTATION))).put("timestampSource",c.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE));
            if(Build.VERSION.SDK_INT>=28){JSONArray children=new JSONArray();for(String child:c.getPhysicalCameraIds())children.put(aliases.get(child));j.put("physicalCameras",children).put("poseReference",c.get(CameraCharacteristics.LENS_POSE_REFERENCE)).put("distortion",numbers(c.get(CameraCharacteristics.LENS_DISTORTION))).put("syncType",c.get(CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE));}
            android.util.SizeF physical=c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);if(physical!=null)j.put("sensorSizeMm",new JSONArray().put(physical.getWidth()).put(physical.getHeight()));android.graphics.Rect rect=c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);if(rect!=null)j.put("activeArray",new JSONArray().put(rect.left).put(rect.top).put(rect.right).put(rect.bottom));
            StreamConfigurationMap map=c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);Size[] sizes=map==null?null:map.getOutputSizes(ImageFormat.JPEG);JSONArray resolutions=new JSONArray();if(sizes!=null)for(Size size:sizes)resolutions.put(size.getWidth()+"x"+size.getHeight());j.put("jpegSizes",resolutions);cameras.put(j);
            if(chosen==null&&rear&&Arrays.asList(logical).contains(id)&&sizes!=null&&sizes.length>0)chosen=id;
        }catch(Exception e){cameras.put(new JSONObject().put("label",item.getValue()).put("error",e.getClass().getSimpleName()));}}
        JSONArray concurrent=new JSONArray();if(Build.VERSION.SDK_INT>=30)for(java.util.Set<String> group:cm.getConcurrentCameraIds()){JSONArray labels=new JSONArray();for(String id:group)if(aliases.containsKey(id))labels.put(aliases.get(id));concurrent.put(labels);}
        phoneInventoryJson=new JSONObject().put("status","COMPLETE").put("permission",checkSelfPermission(android.Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED).put("cameras",cameras).put("concurrentGroups",concurrent).put("selectedRear",chosen==null?JSONObject.NULL:aliases.get(chosen)).put("ms",SystemClock.elapsedRealtime()-t).toString();event("phone_camera_inventory","count="+cameras.length()+" rearSelected="+(chosen!=null)+" ms="+(SystemClock.elapsedRealtime()-t));return chosen;
    }
    private void beginPhoneCheck(boolean capture){beginPhoneCheck(capture,false);}
    private void beginPhoneCheck(boolean capture,boolean repeat){
        if(destroyed||!torchForeground||phoneBusy||phonePermissionPending||phoneWaitingTorch)return;
        phoneRepeating=repeat;phoneFrameCount=phoneBytesTotal=phoneLastFrameNs=phoneLastArrivalNs=phoneLastEventMs=0;synchronized(phoneFrameLock){phoneJpeg.set(null);phoneFrameMeta="{}";}
        phoneStartMs=SystemClock.elapsedRealtime();phoneStartPackets=packets;
        if(checkSelfPermission(android.Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){phonePermissionPending=true;phoneCaptureAfterPermission=capture;phoneState("PERMISSION","Allow optional camera access for lens metadata and test",0,0);requestPermissions(new String[]{android.Manifest.permission.CAMERA},PHONE_CAMERA_PERMISSION);return;}
        try{String id=scanPhoneCameras();if(!capture){phoneState("COMPLETE","Camera capabilities checked; no image captured",0,0);return;}if(id==null){phoneState("UNAVAILABLE","No rear JPEG camera available",0,0);return;}if(torchOn||torchPending){phoneWaitingTorch=true;int waitToken=++phoneGeneration;phoneState("RUNNING","Turning flashlight off before camera test",0,0);waitForTorchOff(id,SystemClock.elapsedRealtime()+4000,waitToken);return;}startPhoneCapture(id);}catch(Exception e){phoneState("FAIL",e.getClass().getSimpleName(),0,0);closePhoneCapture();}
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        super.onRequestPermissionsResult(request,permissions,results);if(request!=PHONE_CAMERA_PERMISSION)return;phonePermissionPending=false;boolean capture=phoneCaptureAfterPermission;phoneCaptureAfterPermission=false;
        if(results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED){try{scanPhoneCameras();phoneState("COMPLETE",capture?"Permission granted; tap Capture comparison image again":"Camera capabilities checked",0,0);}catch(Exception e){phoneState("FAIL",e.getClass().getSimpleName(),0,0);}}else phoneState("DENIED","Phone camera permission denied; FLIR unaffected",0,0);
    }
    private void waitForTorchOff(String id,long deadline,int waitToken){if(!phoneWaitingTorch||waitToken!=phoneGeneration)return;if(!torchForeground||destroyed||SystemClock.elapsedRealtime()>deadline){phoneWaitingTorch=false;phoneState("BLOCKED","Flashlight did not turn off; turn it off and retry",0,0);return;}if(!torchPending&&torchOn){changePhoneTorch(false);}else if(!torchPending&&!torchOn){phoneWaitingTorch=false;try{startPhoneCapture(id);}catch(Exception e){phoneState("FAIL",e.getClass().getSimpleName(),0,0);closePhoneCapture();}return;}phoneHandler.postDelayed(()->waitForTorchOff(id,deadline,waitToken),150);}
    private void stopPhonePreview(String reason){if(phoneBusy||phoneWaitingTorch){phoneState(phoneFrameCount>0?"ENDED":"INCOMPLETE",reason,0,phoneLastFrameNs);closePhoneCapture();}}
    private void closePhoneCapture(){phoneWaitingTorch=false;phoneBusy=false;phoneRepeating=false;phoneGeneration++;if(comparisonSession!=null){comparisonSession.close();comparisonSession=null;}if(comparisonCamera!=null){comparisonCamera.close();comparisonCamera=null;}if(comparisonReader!=null){comparisonReader.close();comparisonReader=null;}}
    @SuppressWarnings("deprecation") private void startPhoneCapture(String id) throws Exception{
        CameraManager cm=(CameraManager)getSystemService(CAMERA_SERVICE);CameraCharacteristics c=cm.getCameraCharacteristics(id);Size[] sizes=c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP).getOutputSizes(ImageFormat.JPEG);Size best=sizes[0];for(Size z:sizes){long a=(long)z.getWidth()*z.getHeight(),b=(long)best.getWidth()*best.getHeight();if(Math.abs(a-640L*480)<Math.abs(b-640L*480))best=z;}
        phoneBusy=true;phoneJpeg.set(null);int token=++phoneGeneration;phoneState("RUNNING",phoneRepeating?"Opening rear camera for repeated preview":"Opening rear camera for one comparison image",0,0);
        comparisonReader=ImageReader.newInstance(best.getWidth(),best.getHeight(),ImageFormat.JPEG,2);
        comparisonReader.setOnImageAvailableListener(reader->{if(token!=phoneGeneration)return;boolean received=false;try(Image image=reader.acquireLatestImage()){if(image==null)return;java.nio.ByteBuffer buffer=image.getPlanes()[0].getBuffer();if(buffer.remaining()>8*1024*1024)throw new IOException("image too large");byte[] jpeg=new byte[buffer.remaining()];buffer.get(jpeg);phoneFrameCount++;phoneBytesTotal+=jpeg.length;phoneLastFrameNs=image.getTimestamp();phoneLastArrivalNs=SystemClock.elapsedRealtimeNanos();synchronized(phoneFrameLock){phoneFrameMeta=new JSONObject().put("sequence",phoneFrameCount).put("sensorTimestampNs",phoneLastFrameNs).put("arrivalElapsedNs",phoneLastArrivalNs).put("bytes",jpeg.length).put("width",image.getWidth()).put("height",image.getHeight()).toString();phoneJpeg.set(jpeg);}received=true;phoneState(phoneRepeating?"STREAMING":"PASS",phoneRepeating?"Repeated JPEG preview — unsynchronized":"Single phone image captured; not synchronized to FLIR",jpeg.length,phoneLastFrameNs);}catch(Exception e){phoneState("FAIL",e.getClass().getSimpleName(),0,0);closePhoneCapture();return;}if(received&&token==phoneGeneration){if(phoneRepeating)phoneHandler.postDelayed(()->requestPhoneFrame(token),500);else closePhoneCapture();}},phoneHandler);
        cm.openCamera(id,new CameraDevice.StateCallback(){
            @Override public void onOpened(CameraDevice camera){if(token!=phoneGeneration||!torchForeground){camera.close();return;}comparisonCamera=camera;try{camera.createCaptureSession(Collections.singletonList(comparisonReader.getSurface()),new CameraCaptureSession.StateCallback(){
                @Override public void onConfigured(CameraCaptureSession session){if(token!=phoneGeneration){session.close();return;}comparisonSession=session;requestPhoneFrame(token);}
                @Override public void onConfigureFailed(CameraCaptureSession session){session.close();if(token==phoneGeneration){phoneState("FAIL","Camera session configuration failed",0,0);closePhoneCapture();}}
            },phoneHandler);}catch(Exception e){phoneState("FAIL",e.getClass().getSimpleName(),0,0);closePhoneCapture();}}
            @Override public void onDisconnected(CameraDevice camera){camera.close();if(token==phoneGeneration){phoneState("FAIL","Phone camera disconnected",0,0);closePhoneCapture();}}
            @Override public void onError(CameraDevice camera,int error){camera.close();if(token==phoneGeneration){phoneState("FAIL","Phone camera error "+error,0,0);closePhoneCapture();}}
        },phoneHandler);phoneHandler.postDelayed(()->{if(token==phoneGeneration&&phoneBusy&&phoneFrameCount==0){phoneState("FAIL","Phone camera first frame timed out",0,0);closePhoneCapture();}},10000);
    }
    private void requestPhoneFrame(int token){if(token!=phoneGeneration||!phoneBusy||comparisonCamera==null||comparisonSession==null)return;long before=phoneFrameCount;try{CaptureRequest.Builder b=comparisonCamera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);b.addTarget(comparisonReader.getSurface());b.set(CaptureRequest.CONTROL_MODE,CaptureRequest.CONTROL_MODE_AUTO);b.set(CaptureRequest.FLASH_MODE,CaptureRequest.FLASH_MODE_OFF);comparisonSession.capture(b.build(),null,phoneHandler);phoneHandler.postDelayed(()->{if(token==phoneGeneration&&phoneBusy&&phoneFrameCount==before){phoneState("FAIL","Phone preview frame timed out",0,0);closePhoneCapture();}},10000);}catch(Exception e){phoneState("FAIL",e.getClass().getSimpleName(),0,0);closePhoneCapture();}}
    public final class Bridge {
        @JavascriptInterface public void startPhonePreview(){runOnUiThread(()->beginPhoneCheck(true,true));}
        @JavascriptInterface public void stopPhonePreview(){runOnUiThread(()->MainActivity.this.stopPhonePreview("user stopped phone preview"));}
        @JavascriptInterface public String takePhoneFrame(){synchronized(phoneFrameLock){byte[] jpeg=phoneJpeg.getAndSet(null);if(jpeg==null)return "";try{return new JSONObject().put("meta",new JSONObject(phoneFrameMeta)).put("jpeg",Base64.encodeToString(jpeg,Base64.NO_WRAP)).toString();}catch(Exception e){return "";}}}
        @JavascriptInterface public String phoneCameraStatus(){return phoneStatusJson;}
        @JavascriptInterface public String phoneCameraInventory(){return phoneInventoryJson;}
        @JavascriptInterface public void checkPhoneCameras(boolean capture){runOnUiThread(()->beginPhoneCheck(capture));}
        @JavascriptInterface public String takePhoneJpeg(){byte[] jpeg=phoneJpeg.getAndSet(null);return jpeg==null?"":Base64.encodeToString(jpeg,Base64.NO_WRAP);}
        @JavascriptInterface public String phoneBattery(){try{Intent b=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));if(b==null)return "{}";int level=b.getIntExtra(BatteryManager.EXTRA_LEVEL,-1),scale=b.getIntExtra(BatteryManager.EXTRA_SCALE,-1),status=b.getIntExtra(BatteryManager.EXTRA_STATUS,-1);if(level<0||scale<=0||level>scale)return "{}";String state=status==BatteryManager.BATTERY_STATUS_CHARGING?"charging":status==BatteryManager.BATTERY_STATUS_FULL?"full":status==BatteryManager.BATTERY_STATUS_DISCHARGING||status==BatteryManager.BATTERY_STATUS_NOT_CHARGING?"not charging":"unknown";return new JSONObject().put("percent",Math.round(level*100.0/scale)).put("status",state).put("plugged",b.getIntExtra(BatteryManager.EXTRA_PLUGGED,-1)).toString();}catch(Exception e){return "{}";}}
        @JavascriptInterface public String torchStatus(){return torchStatusJson();}
        @JavascriptInterface public void setPhoneTorch(boolean enabled){runOnUiThread(()->changePhoneTorch(enabled));}
        @JavascriptInterface public void fullscreen(boolean enabled){runOnUiThread(()->applyViewerImmersive(enabled));}
        @JavascriptInterface public int displayRotation(){return displayDegrees;}
        @JavascriptInterface public void connect(String mode){if(Arrays.asList("open","configure","claim","stream","reference","live").contains(mode))runOnUiThread(()->begin(mode));}
        @JavascriptInterface public void disconnect(){runOnUiThread(()->requestStop("user disconnect"));}
        @JavascriptInterface public String status(){return statusJson();}
        @JavascriptInterface public String takeFrame(){
            byte[] p=latest.getAndSet(null);
            return p==null?"":Base64.encodeToString(p,Base64.NO_WRAP);
        }
        @JavascriptInterface public String takePreview(){byte[] p=preview.getAndSet(null);return p==null?"":Base64.encodeToString(p,Base64.NO_WRAP);}
        @JavascriptInterface public String diagnostics(){return diagnosticReport();}
        @JavascriptInterface public void officialResult(String result){if(Arrays.asList("works","fails","not_tested").contains(result))event("official_app_manual_result",result); }
        @JavascriptInterface public void copy(String s){
            if(s==null||s.length()>2_000_000)return;
            runOnUiThread(()->{
                ((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText("ThermalCore diagnostics",s));
                event("copy_result","diagnostics copied");
            });
        }
        @JavascriptInterface public void prepareMessageVideo(String b64,String mime,double recordedSeconds,int seconds,int budget){MainActivity.this.prepareMessageVideo(b64,mime,recordedSeconds,seconds,budget);}
        @JavascriptInterface public String messageVideoStatus(){return messageVideoJson;}
        @JavascriptInterface public void resetMessageVideo(){synchronized(MainActivity.this){if(!messageVideoWorking){preparedVideo=null;messageVideoState("idle",0,"");}}}
        @JavascriptInterface public void shareMessageVideo(){runOnUiThread(()->sharePreparedVideo());}
        @JavascriptInterface public void saveMessageVideo(){runOnUiThread(()->savePreparedVideo());}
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
    private void begin(String mode){
        if(destroyed||pending!=null||worker!=null||attemptActive){event("connect_blocked","capture or permission already active");return;}
        attempt++;testMode=mode;lastOutcome="running";attemptActive=true;observationDuration=0;liveStartedAt=lastPacketAt=liveRestartCount=liveEndedAt=0;stopReason="";event("isolation_start","mode="+mode+"; no forced claims or failure probes; close-only teardown");
        stop=false;bytes=packets=overwritten=badHeaders=recoveredPreviews=0;latest.set(null);preview.set(null);
        stage="detect";result("RUNNING","Checking USB connection");event("user_action","connect");
        UsbDevice d=null;
        for(UsbDevice x:manager.getDeviceList().values())if(matches(x)){d=x;break;}
        if(d==null){needsDetach=false;event("usb_scan","deviceCount="+manager.getDeviceList().size()+" matching=false");transition("error","FLIR ONE not found. Plug in, power on, close official app.");lastOutcome="not_connected";result("NOT RUN","Camera not detected");attemptActive=false;return;}
        if(needsDetach){event("connect_blocked","previous USB shutdown failed; disconnect/power-cycle required");transition("error","Unplug FLIR and power it off, then reconnect before trying again.");lastOutcome="blocked";result("NOT RUN","Power-cycle required");attemptActive=false;return;}
        inventory(d);event("permission_state","alreadyGranted="+manager.hasPermission(d));
        event("detected","VID=09cb PID=1996 configurations="+d.getConfigurationCount());
        if(manager.hasPermission(d)){startWorker(d);return;}
        pending=d;stage="permission";transition("permission","Allow Android USB access");
        try{
            Intent i=new Intent(PERMISSION).setPackage(getPackageName());
            int flags=PendingIntent.FLAG_UPDATE_CURRENT;
            if(Build.VERSION.SDK_INT>=31)flags|=PendingIntent.FLAG_MUTABLE;
            manager.requestPermission(d,PendingIntent.getBroadcast(this,0,i,flags));
        }catch(Exception e){pending=null;transition("error","Permission request failed: "+e.getClass().getSimpleName());lastOutcome="permission_error";result("NOT RUN","Permission request failed");attemptActive=false;}
    }
    private void startWorker(UsbDevice d){
        transition("opening","Opening FLIR USB device");
        Thread t=new Thread(()->capture(d),"flir-capture");worker=t;t.start();
    }
    private void requestStop(String reason){
        stopReason=reason;stop=true;pending=null;latest.set(null);event("stop_request",reason);
        if(worker==null){if(attemptActive){lastOutcome="cancelled";result("INCOMPLETE",reason);attemptActive=false;}stage="idle";transition("idle",reason);}else transition("stopping",reason);
    }
    private void require(boolean ok,String why)throws IOException{if(!ok)throw new IOException(why);}
    private void control(UsbDeviceConnection c,int id,int alt,byte[] data,boolean required)throws IOException{
        if(stop)throw new IOException("capture cancelled");
        stage="SET_INTERFACE "+id+" alt "+alt;
        int count=data==null?0:data.length;
        event("operation_start",stage+" payloadBytes="+count);
        long t=SystemClock.elapsedRealtime();int result=c.controlTransfer(0x01,0x0b,alt,id,data,count,1000);
        event("operation_result","return="+result+" ms="+(SystemClock.elapsedRealtime()-t)+" requestType=01 request=0b value="+alt+" index="+id+" timeoutMs=1000");
        if(required)require(result==count,"USB control transfer returned "+result+" expected "+count);
    }
    // Independent implementation of publicly documented FLIR transport facts.
    // No third-party driver source or SDK is embedded.
    private void referenceCommand(UsbDeviceConnection c,int iface,int alt,int len)throws IOException {
        require(!stop,"Cancelled");stage="reference control "+iface+"/"+alt;
        long t=SystemClock.elapsedRealtime();
        int rc=c.controlTransfer(0x01,0x0b,alt,iface,len==0?null:new byte[len],len,200);
        event("reference_control","interface="+iface+" alt="+alt+" dataLength="+len+" return="+rc+" ms="+(SystemClock.elapsedRealtime()-t));
    }
    private void referenceStart(UsbDeviceConnection c,UsbEndpoint telemetry,byte[] side,boolean initial)throws IOException {
        referenceCommand(c,2,0,0);
        referenceCommand(c,1,0,0);
        referenceCommand(c,1,1,0);
        // Give the auxiliary channel a bounded opportunity to deliver boot metadata.
        stage="reference telemetry startup";
        long total=0;int reads=0;boolean geometry=false;
        String carry="";
        long until=SystemClock.elapsedRealtime()+(initial?1200:250);
        while(!stop&&SystemClock.elapsedRealtime()<until&&reads<60&&!geometry){
            int n=c.bulkTransfer(telemetry,side,side.length,20);reads++;
            if(n>0){total+=n;String s=carry+new String(side,0,n,java.nio.charset.StandardCharsets.ISO_8859_1);geometry=s.contains("sledInformation");carry=s.substring(Math.max(0,s.length()-32));}
        }
        event("reference_boot_telemetry","initial="+initial+" reads="+reads+" bytes="+total+" geometryMarkerSeen="+geometry);
        referenceCommand(c,2,1,2);
    }
    private void observe(UsbDevice d,String phase,long duration)throws IOException {
        stage=phase;transition("observing","USB isolation: "+phase+" — observing attachment");
        long start=SystemClock.elapsedRealtime();observationStart=start;observationDuration=duration;
        for(long next=0;!stop&&SystemClock.elapsedRealtime()-start<duration;){
            long elapsed=SystemClock.elapsedRealtime()-start;
            boolean present=manager.getDeviceList().containsValue(d);
            if(elapsed>=next){event("isolation_observation",phase+" elapsedMs="+elapsed+" present="+present+" permission="+manager.hasPermission(d));next=elapsed+1000;}
            if(!present)throw new IOException("Device disappeared during "+phase);
            SystemClock.sleep(100);
        }
        if(stop)throw new IOException("Observation interrupted");
        observationDuration=0;event("isolation_stage_pass",phase+" stableMs="+duration);
    }
    private boolean referenceCapture(UsbDevice d,UsbDeviceConnection c,UsbEndpoint framesIn,UsbEndpoint telemetry,UsbEndpoint status,PacketAssembler initialAssembler,boolean continuous)throws IOException {
        byte[] data=new byte[65536],sideA=new byte[16384],sideB=new byte[16384];
        PacketAssembler current=initialAssembler;
        event("reference_read_config","frame=65536/100ms auxiliary=16384/10ms each loop; initial telemetry drain; bounded restarts=2");
        referenceStart(c,telemetry,sideA,true);
        long start=SystemClock.elapsedRealtime(),lastWhole=start,lastLog=start,sideBytesA=0,sideBytesB=0,readCount=0,errors=0;
        int restarts=0;
        observationStart=start;observationDuration=continuous?0:30000;
        if(continuous){liveStartedAt=start;event("live_session_start","same verified reference transport; no automatic test cutoff");}
        boolean qualified=false;
        stage="reference streaming";transition("streaming","Reference transport: waiting for Gen 3 packets");
        while(!stop){
            require(manager.getDeviceList().containsValue(d)&&manager.hasPermission(d),"USB disconnected or permission lost");
            int n=c.bulkTransfer(framesIn,data,data.length,100);readCount++;
            if(readCount<=12)event("reference_frame_read","requested="+data.length+" returned="+n);
            if(n>0){bytes+=n;long before=packets;
                current.push(data,n,p->{packets++;if(latest.getAndSet(p)!=null)overwritten++;if(packets==1)event("first_packet","reference complete packet bytes="+p.length);});
                if(packets>before){lastWhole=SystemClock.elapsedRealtime();lastPacketAt=lastWhole;message="Receiving complete reference packets";}
                badHeaders=current.bad;
            }else if(n<0)errors++;
            if(stop)break;
            int a=c.bulkTransfer(telemetry,sideA,sideA.length,10);
            int b=c.bulkTransfer(status,sideB,sideB.length,10);
            if(a>0)sideBytesA+=a;if(b>0)sideBytesB+=b;
            long now=SystemClock.elapsedRealtime();
            if(now-lastLog>=(continuous&&qualified?10000:1000)){event("reference_progress","bytes="+bytes+" packets="+packets+" telemetry81="+sideBytesA+" status83="+sideBytesB+" reads="+readCount+" negative="+errors+" restarts="+restarts+" buffered="+current.buffered()+" devicePresent="+manager.getDeviceList().containsValue(d));lastLog=now;}
            if(!qualified&&now-start>=10000&&packets>=10&&now-lastWhole<2000){event("stream_test_threshold","reference complete packets="+packets);if(!continuous)return true;qualified=true;result("LIVE","Initial packet reception threshold met; streaming continues until disconnected");}
            if(!qualified&&now-start>=30000)throw new IOException("Reference stream did not pass within 30 seconds");
            long stall=packets==0?800:3000;
            if(now-lastWhole>=stall){
                if(restarts>=2){byte[] p=current.imagePreview();if(p!=null){preview.set(p);recoveredPreviews++;event("recovered_preview","reference incomplete still bytes="+p.length);}throw new IOException("Reference stream stalled after two bounded restarts");}
                restarts++;if(continuous)liveRestartCount=restarts;event("reference_restart","number="+restarts+" packets="+packets+" buffered="+current.buffered());
                current=new PacketAssembler();referenceStart(c,telemetry,sideA,false);
                lastWhole=SystemClock.elapsedRealtime();stage="reference streaming";
            }
        }
        return false;
    }
    private void capture(UsbDevice d){
        UsbDeviceConnection c=null;UsbInterface one=null,two=null;boolean claimed1=false,claimed2=false,started=false;
        PacketAssembler assembler=new PacketAssembler();
        final String mode=testMode;boolean testPassed=false,failed=false;
        final long detachAtStart=detachCount;
        try{
            stage="configuration 3";
            UsbConfiguration config=null;
            for(int i=0;i<d.getConfigurationCount();i++)if(d.getConfiguration(i).getId()==3){config=d.getConfiguration(i);break;}
            require(config!=null,"Configuration 3 missing");
            UsbEndpoint in=null,fileIn=null,telemetryIn=null;UsbInterface zeroInterface=null;
            for(int i=0;i<config.getInterfaceCount();i++){
                UsbInterface u=config.getInterface(i);
                if(u.getAlternateSetting()!=0)continue;
                if(u.getId()==0){zeroInterface=u;for(int j=0;j<u.getEndpointCount();j++)if(u.getEndpoint(j).getAddress()==0x81)telemetryIn=u.getEndpoint(j);}
                if(u.getId()==1){one=u;for(int j=0;j<u.getEndpointCount();j++)if(u.getEndpoint(j).getAddress()==0x83)fileIn=u.getEndpoint(j);}
                if(u.getId()==2){two=u;for(int j=0;j<u.getEndpointCount();j++)if(u.getEndpoint(j).getAddress()==0x85)in=u.getEndpoint(j);}
            }
            require(one!=null&&two!=null&&in!=null&&in.getType()==UsbConstants.USB_ENDPOINT_XFER_BULK,"Required interfaces or endpoint missing");
            stage="open";c=manager.openDevice(d);require(c!=null,"openDevice returned null");event("operation_result","opened");
            if(mode.equals("open")){observe(d,"open only",15000);testPassed=true;return;}
            if(mode.equals("reference")||mode.equals("live")){
                require(zeroInterface!=null&&telemetryIn!=null&&fileIn!=null,"Reference auxiliary endpoints missing");
                event("reference_config","Using already active configuration; no setConfiguration call");
                for(UsbInterface u:new UsbInterface[]{zeroInterface,one,two}){stage="reference claim "+u.getId();boolean ok=c.claimInterface(u,false);event("reference_claim","id="+u.getId()+" alt="+u.getAlternateSetting()+" claimed="+ok);require(ok,"Unable to claim interface "+u.getId()+" without forcing");}
                testPassed=referenceCapture(d,c,in,telemetryIn,fileIn,assembler,mode.equals("live"));return;
            }
            stage="configuration 3";long cfgStart=SystemClock.elapsedRealtime();boolean configured=c.setConfiguration(config);event("operation_result","setConfiguration="+configured+" ms="+(SystemClock.elapsedRealtime()-cfgStart));
            require(configured,"setConfiguration failed; unplug and power-cycle FLIR");
            if(mode.equals("configure")){observe(d,"configuration only",15000);testPassed=true;return;}
            stage="claim 1";claimed1=c.claimInterface(one,false);require(claimed1,"claim interface 1 failed");event("operation_result","claimed");
            stage="claim 2";claimed2=c.claimInterface(two,false);require(claimed2,"claim interface 2 failed");event("operation_result","claimed");
            if(mode.equals("claim")){observe(d,"interfaces claimed",15000);testPassed=true;return;}
            control(c,2,0,null,true);control(c,1,0,null,false);
            control(c,1,1,null,true);control(c,2,1,new byte[2],true);started=true;
            stage="bulk endpoint 0x85";transition("streaming","Waiting for complete Gen 3 frames");
            byte[] chunk=new byte[16384],drain=new byte[512];
            event("read_config","fixedRead=16384 timeoutMs=1000 endpointMaxPacket="+in.getMaxPacketSize()+"; no sub-packet tail requests");
            long last=SystemClock.elapsedRealtime(),lastPacket=last,progress=last;
            long reads=0,negative=0,zero=0,drainBytes=0; boolean headerLogged=false;
            final long streamStart=last; observationStart=last;observationDuration=30000;
            while(!stop){
                int requested=chunk.length;
                long readStart=SystemClock.elapsedRealtime();
                int n=c.bulkTransfer(in,chunk,requested,1000);
                reads++;
                if(reads<=12)event("bulk_read","requested="+requested+" returned="+n+" ms="+(SystemClock.elapsedRealtime()-readStart));
                long now=SystemClock.elapsedRealtime();
                if(n>0){
                    if(bytes==0){boolean magic=n>=4&&(chunk[0]&255)==239&&(chunk[1]&255)==190&&chunk[2]==0&&chunk[3]==0;event("first_bulk_data","length="+n+" knownFrameMagic="+magic);if(magic&&n>=28){java.nio.ByteBuffer q=java.nio.ByteBuffer.wrap(chunk).order(java.nio.ByteOrder.LITTLE_ENDIAN);event("first_header_fields","payload="+Integer.toUnsignedLong(q.getInt(8))+" thermal="+Integer.toUnsignedLong(q.getInt(12))+" jpeg="+Integer.toUnsignedLong(q.getInt(16))+" status="+Integer.toUnsignedLong(q.getInt(20)));}}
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
                if(!manager.getDeviceList().containsValue(d))throw new IOException("USB device disappeared during read");
                if(now-last>20000)throw new IOException("No USB bytes for 20 seconds; buffered="+assembler.buffered());
                if(now-lastPacket>25000)throw new IOException("No complete supported Gen 3 packet for 25 seconds");
                if(now-streamStart>=10000&&packets>=10&&now-lastPacket<2000){testPassed=true;event("stream_test_threshold","10s observed; frames="+packets+" recent packet ageMs="+(now-lastPacket));return;}
                if(now-streamStart>=30000)throw new IOException("Stream test did not meet frame threshold in 30 seconds");
            }
        }catch(Exception e){
            failed=true;if(!stop){lastOutcome="failed_"+stage;byte[] partial=assembler.imagePreview();if(partial!=null){preview.set(partial);recoveredPreviews++;event("recovered_preview","bytes="+partial.length+" "+assembler.headerInfo()+"; metadata incomplete; shutter state unknown; not live");}event("error",e.getClass().getSimpleName()+": "+e.getMessage());if(c!=null){event("failure_snapshot","devicePresent="+manager.getDeviceList().containsValue(d)+" permission="+manager.hasPermission(d)+" fdOpen="+(c.getFileDescriptor()>=0));event("isolation_probe_skipped","No post-failure USB control requests in isolation build");}needsDetach=manager.getDeviceList().containsValue(d);transition("error",stage+": "+e.getMessage()+(needsDetach?" — unplug and power-cycle before retry":""));}
        }finally{
            if(c!=null){
                String previousStage=stage;
                stage="close only";event("isolation_cleanup_start","mode="+mode+" previousStage="+previousStage+"; skipping explicit stop and release requests");
                try{c.close();event("isolation_close_result","closed");}catch(Exception e){failed=true;event("cleanup_error",e.getClass().getSimpleName());}
                if(!stop){
                    try{observe(d,"post-close",5000);}catch(IOException e){failed=true;lastOutcome="detached_or_interrupted_after_close";event("isolation_observation_failed",e.getMessage());}
                }
            }
            latest.set(null);
            boolean detached=detachCount!=detachAtStart;
            if(detached){lastOutcome="usb_detach_observed";transition("error","USB disconnected during "+mode+" isolation test");}
            else if(testPassed&&!failed&&!stop){lastOutcome="pass_"+mode;stage="idle";transition("idle",mode+" isolation passed; export diagnostics or select next stage");}
            else if(stop){if(lastOutcome.equals("running"))lastOutcome="cancelled";stage="idle";transition("idle","Disconnected");}
            else{if(lastOutcome.equals("running"))lastOutcome="failed_"+mode;transition("error","Isolation failed: "+lastOutcome+"; unplug and power-cycle before retry");}
            observationDuration=0;liveEndedAt=SystemClock.elapsedRealtime();
            if(mode.equals("live")&&stop&&!detached&&!failed){lastOutcome="live_ended";transition("idle","Live session ended — "+stopReason);}
            String verdict=lastOutcome.equals("live_ended")?"ENDED":lastOutcome.startsWith("pass_")?"PASS":(detached||failed&&!stop?"FAIL":"INCOMPLETE");
            result(verdict,verdict.equals("PASS")?((mode.equals("stream")||mode.equals("reference"))?"At least 10 complete packets, observed 10 seconds and stable after close":"15 seconds stable plus 5 seconds after close"):(verdict.equals("ENDED")?stopReason+"; "+packets+" complete packets":lastOutcome));
            if(mode.equals("live"))event("live_session_end","outcome="+verdict+" reason="+stopReason+" durationMs="+(liveStartedAt==0?0:liveEndedAt-liveStartedAt)+" packets="+packets+" restarts="+liveRestartCount);
            worker=null;attemptActive=false;
            event("isolation_result","mode="+mode+" outcome="+lastOutcome+" detachDelta="+(detachCount-detachAtStart)+" attachTotal="+attachCount+" bytes="+bytes+" frames="+packets);
            event("worker_finished","USB resources closed; needsDetach="+needsDetach);
        }
    }
    @Override protected void onStart(){super.onStart();torchForeground=true;event("lifecycle","onStart");}
    @Override protected void onStop(){torchForeground=false;if(phoneBusy||phoneWaitingTorch){phoneState("INCOMPLETE","App backgrounded during phone capture",0,phoneLastFrameNs);closePhoneCapture();}phoneJpeg.set(null);releasePhoneTorch("app background");super.onStop();event("lifecycle","onStop mode="+testMode+" stage="+stage);if(worker!=null)requestStop("app moved to background");}
    @Override protected void onDestroy(){
        torchForeground=false;closePhoneCapture();phoneJpeg.set(null);releasePhoneTorch("activity destroyed");if(torchCallbackRegistered){phoneCameras.unregisterTorchCallback(torchCallback);torchCallbackRegistered=false;}
        destroyed=true;requestStop("activity destroyed");
        if(receiverRegistered)unregisterReceiver(receiver);
        if(web!=null){web.removeJavascriptInterface("ThermalNative");web.destroy();}
        super.onDestroy();
    }
}
