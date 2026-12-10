from pathlib import Path
import shutil
p=Path('full/android')
preview=Path('android-gles-preview')
j=p/'app/src/main/java/org/independent/beauty'
q=preview/'app/src/main/java/org/independent/beauty'
for name in ['GlesBridge.java','PreviewActivity.java','CameraActivity.java']:
 shutil.copy2(q/name,j/name)
shutil.copy2(preview/'app/src/main/cpp/gles_jni.cpp',p/'app/src/main/cpp/gles_jni.cpp')
g=p/'app/build.gradle'
s=g.read_text().replace("versionCode 20","versionCode 21").replace("versionName '2.0-preview'","versionName '2.1-preview'").replace("abiFilters 'arm64-v8a', 'x86_64'","abiFilters 'arm64-v8a'")
s+="\ndependencies {\n implementation 'androidx.activity:activity:1.9.3'\n implementation 'androidx.camera:camera-camera2:1.4.2'\n implementation 'androidx.camera:camera-lifecycle:1.4.2'\n}\n"
g.write_text(s)
m=p/'app/src/main/AndroidManifest.xml'
s=m.read_text().replace('<application','<uses-permission android:name="android.permission.CAMERA"/>\n<uses-feature android:name="android.hardware.camera.front" android:required="false"/>\n<application',1).replace('</application>','<activity android:name=".CameraActivity" android:exported="false" android:screenOrientation="portrait"/>\n</application>')
m.write_text(s)
a=j/'MainActivity.java'
s=a.read_text().replace('setContentView(root);','Button camera=new Button(this);camera.setText("실시간 카메라");camera.setOnClickListener(v->startActivity(new Intent(this,CameraActivity.class)));root.addView(camera);\n        setContentView(root);',1).replace('GlesBridge.render(w,h,pix,mask,r.mesh,','GlesBridge.renderPhoto(w,h,pix,mask,r.mesh,')
a.write_text(s)
a=j/'CameraActivity.java'
s=a.read_text().replace('float[] mesh=PreviewActivity.mesh(w,h,filtered,s);','float[] mesh=coreMesh(w,h,filtered,s);')
# Remove the old standalone fixture from the full camera rendering path.
insert=""" static float[] coreMesh(int w,int h,List<NormalizedLandmark> p,float s){
  float l=w,r=0,t=h,b=0;
  for(var a:p){l=Math.min(l,a.x()*w);r=Math.max(r,a.x()*w);t=Math.min(t,a.y()*h);b=Math.max(b,a.y()*h);}
  float bw=Math.max(20,r-l);
  float[] profile={l,t,bw,Math.max(20,b-t),
   (p.get(33).x()+p.get(133).x())*w*.5f,(p.get(33).y()+p.get(133).y())*h*.5f,
   (p.get(362).x()+p.get(263).x())*w*.5f,(p.get(362).y()+p.get(263).y())*h*.5f,
   s,s*.72f,s*.65f,p.get(1).x()*w,p.get(1).y()*h,
   (p.get(13).x()+p.get(14).x())*w*.5f,(p.get(13).y()+p.get(14).y())*h*.5f};
  return NativeBridge.generateMesh(w,h,Math.max(4,Math.round(bw/48)),profile);
 }
"""
s=s.replace(' List<NormalizedLandmark> smooth(',insert+' List<NormalizedLandmark> smooth(')
# Preserve original fallback in camera if inference/render fails.
s=s.replace('previous=null;previousTs=-1;\n   if(uiPending.compareAndSet(false,true))runOnUiThread(()->{try{if(active&&id==generation.get())status.setText("Frame error: "+e.getMessage());}finally{uiPending.set(false);}});','''previous=null;previousTs=-1;
   Bitmap fallback=null;
   if(b!=null){Matrix mir=new Matrix();mir.setScale(-1,1);fallback=Bitmap.createBitmap(b,0,0,b.getWidth(),b.getHeight(),mir,true);}
   final Bitmap display=fallback;
   if(uiPending.compareAndSet(false,true))runOnUiThread(()->{try{if(active&&id==generation.get()){if(display!=null)preview.setImageBitmap(display);else preview.setImageDrawable(null);status.setText("Frame error: "+e.getMessage());}else if(display!=null)display.recycle();}finally{uiPending.set(false);}});
   else if(display!=null)display.recycle();''')
s=s.replace('active=false;generation.incrementAndGet();','active=false;generation.incrementAndGet();preview.setImageDrawable(null);')
# Avoid repeating permission prompts on each resume after denial.
s=s.replace('volatile boolean active=false,showBeauty=true;','volatile boolean active=false,showBeauty=true; boolean permissionAsked=false;')
s=s.replace('else requestPermissions(new String[]{Manifest.permission.CAMERA},7);','else if(!permissionAsked){permissionAsked=true;requestPermissions(new String[]{Manifest.permission.CAMERA},7);}')
# Use the camera FPS display, and allow toggling optional original 2D glasses.
s=s.replace('volatile float strength=.65f;','volatile float strength=.65f; volatile boolean glasses=false; Bitmap glassesTexture;')
s=s.replace('Button close=new Button(this);','CheckBox item=new CheckBox(this);item.setText("2D glasses");item.setOnCheckedChangeListener((v,on)->glasses=on);root.addView(item);\n  try(var in=getAssets().open("glasses.png")){glassesTexture=BitmapFactory.decodeStream(in);}catch(Exception e){item.setEnabled(false);}\n  Button close=new Button(this);',1)
s=s.replace('shown=Bitmap.createBitmap(q,w,h,Bitmap.Config.ARGB_8888);','''shown=Bitmap.createBitmap(q,w,h,Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888,true);
    if(glasses&&glassesTexture!=null){
     float[] a={(filtered.get(33).x()+filtered.get(133).x())*w*.5f,(filtered.get(33).y()+filtered.get(133).y())*h*.5f,
      (filtered.get(362).x()+filtered.get(263).x())*w*.5f,(filtered.get(362).y()+filtered.get(263).y())*h*.5f,filtered.get(168).x()*w,filtered.get(168).y()*h};
     for(int i=0;i<a.length;i++)a[i]=Math.max(0,Math.min((i%2==0?w:h)-1,a[i]));
     float[] v=NativeBridge.fitGlasses(mesh,a);
     Matrix mat=new Matrix();mat.setValues(new float[]{v[0],v[1],v[2],v[3],v[4],v[5],0,0,1});
     new Canvas(shown).drawBitmap(glassesTexture,mat,new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG));
    }''')
a.write_text(s)
