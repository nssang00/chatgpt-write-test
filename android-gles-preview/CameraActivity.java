package org.independent.beauty;
import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.os.Bundle;
import android.util.Size;
import android.view.Surface;
import android.widget.*;
import androidx.activity.ComponentActivity;
import androidx.camera.core.*;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.content.ContextCompat;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public final class CameraActivity extends ComponentActivity {
 final ExecutorService worker=Executors.newSingleThreadExecutor();
 final AtomicBoolean uiPending=new AtomicBoolean();
 final AtomicInteger generation=new AtomicInteger();
 volatile boolean active=false,showBeauty=true;
 volatile float strength=.65f;
 ProcessCameraProvider provider; ImageAnalysis analysis;
 FaceLandmarker detector; long lastTs=-1,lastEnd=0;
 float[] previous; long previousTs=-1;
 ImageView preview; TextView status;
 @Override public void onCreate(Bundle b){
  super.onCreate(b);
  LinearLayout root=new LinearLayout(this);root.setOrientation(1);root.setPadding(16,40,16,16);
  status=new TextView(this);status.setText("Camera preview | local processing");root.addView(status);
  preview=new ImageView(this);preview.setScaleType(ImageView.ScaleType.FIT_CENTER);root.addView(preview,new LinearLayout.LayoutParams(-1,0,1));
  SeekBar bar=new SeekBar(this);bar.setMax(100);bar.setProgress(65);root.addView(bar);
  bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
   public void onProgressChanged(SeekBar s,int p,boolean u){strength=p/100f;}
   public void onStartTrackingTouch(SeekBar s){} public void onStopTrackingTouch(SeekBar s){}
  });
  Button toggle=new Button(this);toggle.setText("Beauty / Original");toggle.setOnClickListener(v->showBeauty=!showBeauty);root.addView(toggle);
  Button close=new Button(this);close.setText("Back");close.setOnClickListener(v->finish());root.addView(close);
  setContentView(root);
 }
 @Override protected void onResume(){super.onResume();if(checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)startCamera();else requestPermissions(new String[]{Manifest.permission.CAMERA},7);}
 @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){super.onRequestPermissionsResult(r,p,g);if(r==7&&g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED&&!isFinishing())startCamera();else if(r==7)status.setText("Camera permission denied");}
 void startCamera(){
  if(active||isFinishing())return;
  active=true;int id=generation.incrementAndGet();
  var future=ProcessCameraProvider.getInstance(this);
  future.addListener(()->{
   if(!active||id!=generation.get())return;
   try{
    provider=future.get();
    analysis=new ImageAnalysis.Builder().setTargetResolution(new Size(640,480))
       .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
       .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build();
    analysis.setAnalyzer(worker,frame->analyze(frame,id));
    provider.bindToLifecycle(this,CameraSelector.DEFAULT_FRONT_CAMERA,analysis);
    status.setText("Front camera | initializing face tracking");
   }catch(Exception e){active=false;status.setText("Camera unavailable: "+e.getMessage());}
  },ContextCompat.getMainExecutor(this));
 }
 void stopCamera(){
  active=false;generation.incrementAndGet();
  if(analysis!=null){analysis.clearAnalyzer();if(provider!=null)provider.unbind(analysis);analysis=null;}
  worker.execute(()->{if(detector!=null){detector.close();detector=null;}previous=null;previousTs=-1;lastTs=-1;lastEnd=0;GlesBridge.releaseSession();});
 }
 @Override protected void onPause(){stopCamera();super.onPause();}
 @Override protected void onDestroy(){worker.shutdown();super.onDestroy();}
 static Bitmap frameBitmap(ImageProxy frame){
  Bitmap b=frame.toBitmap();int rot=frame.getImageInfo().getRotationDegrees();
  if(rot!=0){Matrix m=new Matrix();m.postRotate(rot);Bitmap next=Bitmap.createBitmap(b,0,0,b.getWidth(),b.getHeight(),m,true);if(next!=b)b.recycle();b=next;}
  int w=b.getWidth(),h=b.getHeight();float s=Math.min(1,640f/Math.max(w,h));
  if(s<1){Bitmap next=Bitmap.createScaledBitmap(b,Math.max(2,Math.round(w*s)),Math.max(2,Math.round(h*s)),true);if(next!=b)b.recycle();b=next;}
  return b;
 }
 void analyze(ImageProxy frame,int id){
  Bitmap b=null,shown=null;long begin=System.nanoTime();
  try{
   if(!active||id!=generation.get())return;
   b=frameBitmap(frame);
   long ts=Math.max(lastTs+1,frame.getImageInfo().getTimestamp()/1000000L);lastTs=ts;
   if(detector==null){
    var options=FaceLandmarker.FaceLandmarkerOptions.builder().setBaseOptions(BaseOptions.builder().setModelAssetPath("face_landmarker.task").build()).setRunningMode(RunningMode.VIDEO).setNumFaces(1).build();
    detector=FaceLandmarker.createFromOptions(this,options);
   }
   var mp=new BitmapImageBuilder(b).build();List<NormalizedLandmark> points=null;
   try{var faces=detector.detectForVideo(mp,ts).faceLandmarks();if(!faces.isEmpty())points=faces.get(0);}finally{mp.close();}
   int count=points==null?0:points.size();
   shown=b;
   if(count>=468&&showBeauty){
    int w=b.getWidth(),h=b.getHeight();float s=strength;
    List<NormalizedLandmark> filtered=smooth(points,ts);
    Bitmap maskImage=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
    Canvas c=new Canvas(maskImage);c.drawColor(Color.BLACK);Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);paint.setColor(Color.WHITE);
    c.drawPath(PreviewActivity.path(filtered,PreviewActivity.OVAL,w,h),paint);paint.setColor(Color.BLACK);
    for(int[] ids:PreviewActivity.HOLES)c.drawPath(PreviewActivity.path(filtered,ids,w,h),paint);
    int[] px=new int[w*h],mpx=new int[w*h];float[] mask=new float[w*h];b.getPixels(px,0,w,0,0,w,h);maskImage.getPixels(mpx,0,w,0,0,w,h);maskImage.recycle();
    for(int i=0;i<mask.length;i++)mask[i]=Color.red(mpx[i])/255f;
    float[] mesh=PreviewActivity.mesh(w,h,filtered,s);
    int[] q=GlesBridge.render(w,h,px,mask,mesh,s,.4f,.02f);
    shown=Bitmap.createBitmap(q,w,h,Bitmap.Config.ARGB_8888);
   }else{previous=null;previousTs=-1;}
   Matrix mirror=new Matrix();mirror.setScale(-1,1);
   Bitmap display=Bitmap.createBitmap(shown,0,0,shown.getWidth(),shown.getHeight(),mirror,true);
   long end=System.nanoTime();double fps=lastEnd==0?0:1e9/(end-lastEnd);lastEnd=end;
   long ms=(end-begin)/1000000;String msg=count+" landmarks | "+(showBeauty?"Beauty":"Original")+" | "+ms+" ms | "+String.format(Locale.US,"%.1f FPS",fps);
   if(uiPending.compareAndSet(false,true))runOnUiThread(()->{try{if(active&&generation.get()==id){preview.setImageBitmap(display);status.setText(msg);}else display.recycle();}finally{uiPending.set(false);}});
   else display.recycle();
  }catch(Exception|LinkageError e){
   previous=null;previousTs=-1;
   if(uiPending.compareAndSet(false,true))runOnUiThread(()->{try{if(active&&id==generation.get())status.setText("Frame error: "+e.getMessage());}finally{uiPending.set(false);}});
  }finally{if(shown!=null&&shown!=b)shown.recycle();if(b!=null)b.recycle();frame.close();}
 }
 List<NormalizedLandmark> smooth(List<NormalizedLandmark> p,long ts){
  float[] now=new float[p.size()*3];for(int i=0;i<p.size();i++){now[3*i]=p.get(i).x();now[3*i+1]=p.get(i).y();now[3*i+2]=p.get(i).z();}
  if(previous!=null&&previous.length==now.length&&ts>previousTs&&ts-previousTs<250){
   float shift=(float)Math.hypot(now[3]-previous[3],now[4]-previous[4]);
   if(shift<.09f){
    float a=Math.min(.98f,.55f+shift*8);
    for(int i=0;i<now.length;i++)now[i]=a*now[i]+(1-a)*previous[i];
   }
  }
  previous=now;previousTs=ts;List<NormalizedLandmark> q=new ArrayList<>();
  for(int i=0;i<p.size();i++)q.add(NormalizedLandmark.create(now[3*i],now[3*i+1],now[3*i+2]));
  return q;
 }
}
