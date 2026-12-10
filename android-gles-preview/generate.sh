#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")"
mkdir -p app/src/main/cpp app/src/main/java/org/independent/beauty app/src/main/assets
cat > settings.gradle <<'EOF'
pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { google(); mavenCentral() } }
rootProject.name = 'BeautyGlesPreview'
include ':app'
EOF
cat > build.gradle <<'EOF'
plugins { id 'com.android.application' version '8.7.3' apply false }
EOF
cat > app/build.gradle <<'EOF'
plugins { id 'com.android.application' }
android {
 namespace 'org.independent.beauty'
 compileSdk 35
 ndkVersion '27.0.12077973'
 defaultConfig {
   applicationId 'org.independent.beauty.glespreview'
   minSdk 29
   targetSdk 35
   versionCode 20
   versionName '2.0-preview'
   ndk { abiFilters 'arm64-v8a', 'x86_64' }
   externalNativeBuild { cmake { cppFlags '-std=c++17' } }
 }
 externalNativeBuild { cmake { path file('src/main/cpp/CMakeLists.txt'); version '3.22.1' } }
 compileOptions { sourceCompatibility JavaVersion.VERSION_17; targetCompatibility JavaVersion.VERSION_17 }
 androidResources { noCompress += ['task'] }
}
dependencies { implementation 'com.google.mediapipe:tasks-vision:0.10.26' }
EOF
cat > app/src/main/AndroidManifest.xml <<'EOF'
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
 <uses-feature android:glEsVersion="0x00030000" android:required="true"/>
 <application android:label="Beauty GLES Preview" android:theme="@android:style/Theme.Material.Light.NoActionBar" android:allowBackup="false">
  <activity android:name=".PreviewActivity" android:exported="true">
   <intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter>
  </activity>
 </application>
</manifest>
EOF
cat > app/src/main/cpp/CMakeLists.txt <<'EOF'
cmake_minimum_required(VERSION 3.22.1)
project(beauty_gles LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 17)
add_library(beauty_gles SHARED gles_jni.cpp)
target_link_libraries(beauty_gles EGL GLESv3)
EOF
cat > app/src/main/cpp/gles_jni.cpp <<'EOF'
#include <jni.h>
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <vector>
#include <string>
#include <stdexcept>
#include <algorithm>
#include <cmath>
#include <cstdint>
struct Context {
 EGLDisplay d=EGL_NO_DISPLAY; EGLContext c=EGL_NO_CONTEXT; EGLSurface s=EGL_NO_SURFACE;
 void init(){
  d=eglGetDisplay(EGL_DEFAULT_DISPLAY);
  if(d==EGL_NO_DISPLAY||!eglInitialize(d,nullptr,nullptr)||!eglBindAPI(EGL_OPENGL_ES_API))throw std::runtime_error("EGL init");
  EGLint a[]={EGL_SURFACE_TYPE,EGL_PBUFFER_BIT,EGL_RENDERABLE_TYPE,0x40,EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,EGL_NONE};
  EGLConfig cfg;EGLint n=0;
  if(!eglChooseConfig(d,a,&cfg,1,&n)||n<1)throw std::runtime_error("EGL config");
  EGLint ca[]={EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE},sa[]={EGL_WIDTH,1,EGL_HEIGHT,1,EGL_NONE};
  c=eglCreateContext(d,cfg,EGL_NO_CONTEXT,ca);s=eglCreatePbufferSurface(d,cfg,sa);
  if(c==EGL_NO_CONTEXT||s==EGL_NO_SURFACE||!eglMakeCurrent(d,s,s,c))throw std::runtime_error("EGL context");
 }
 ~Context(){if(d!=EGL_NO_DISPLAY){eglMakeCurrent(d,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);if(s!=EGL_NO_SURFACE)eglDestroySurface(d,s);if(c!=EGL_NO_CONTEXT)eglDestroyContext(d,c);eglTerminate(d);}}
};
static const char* vert=R"(#version 300 es
layout(location=0) in vec2 position;
layout(location=1) in vec2 uv;
out vec2 texCoord;
void main(){gl_Position=vec4(position,0,1);texCoord=uv;}
)";
static const char* warp=R"(#version 300 es
precision highp float;
in vec2 texCoord;uniform sampler2D source;out vec4 color;
void main(){color=texture(source,texCoord);}
)";
static const char* skin=R"(#version 300 es
precision highp float;
in vec2 texCoord;uniform sampler2D source;uniform sampler2D guide;
uniform vec2 stepUV;out vec4 color;
void main(){vec4 c=texture(guide,texCoord);vec3 acc=vec3(0);float sum=0.;
for(int i=-5;i<=5;i++){float k=float(i);vec2 p=texCoord+stepUV*k;vec3 d=texture(guide,p).rgb-c.rgb;
float v=exp(-k*k/12.5-dot(d,d)/.0288);acc+=texture(source,p).rgb*v;sum+=v;}
color=vec4(acc/max(sum,1e-6),c.a);}
)";
static const char* mixShader=R"(#version 300 es
precision highp float;
in vec2 texCoord;uniform sampler2D source;uniform sampler2D blurred;
uniform float strength,retention,tone;out vec4 color;
void main(){vec4 s=texture(source,texCoord);vec3 b=texture(blurred,texCoord).rgb;
vec3 target=b+(s.rgb-b)*retention+tone*vec3(.09,.075,.06);
color=vec4(clamp(mix(s.rgb,target,s.a*strength),0.,1.),s.a);}
)";
static GLuint compile(GLenum kind,const char* src){
 GLuint s=glCreateShader(kind);glShaderSource(s,1,&src,nullptr);glCompileShader(s);GLint ok=0;glGetShaderiv(s,GL_COMPILE_STATUS,&ok);
 if(!ok){char log[2048]={};glGetShaderInfoLog(s,sizeof(log),nullptr,log);glDeleteShader(s);throw std::runtime_error(log);}return s;
}
static GLuint program(const char* frag){
 GLuint v=compile(GL_VERTEX_SHADER,vert),f=compile(GL_FRAGMENT_SHADER,frag),p=glCreateProgram();
 glAttachShader(p,v);glAttachShader(p,f);glLinkProgram(p);glDeleteShader(v);glDeleteShader(f);
 GLint ok=0;glGetProgramiv(p,GL_LINK_STATUS,&ok);if(!ok){char log[2048]={};glGetProgramInfoLog(p,sizeof(log),nullptr,log);throw std::runtime_error(log);}return p;
}
static void tex(GLuint t,int w,int h,const void* data){
 glBindTexture(GL_TEXTURE_2D,t);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
 glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
 glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,w,h,0,GL_RGBA,GL_UNSIGNED_BYTE,data);
}
static void bind(GLuint p,const char* name,GLuint t,int unit){
 glActiveTexture(GL_TEXTURE0+unit);glBindTexture(GL_TEXTURE_2D,t);glUniform1i(glGetUniformLocation(p,name),unit);
}
static void draw(GLuint p,GLuint f,GLuint vbo,const std::vector<float>& v,int w,int h){
 glBindFramebuffer(GL_FRAMEBUFFER,f);glViewport(0,0,w,h);glClearColor(0,0,0,0);glClear(GL_COLOR_BUFFER_BIT);
 glUseProgram(p);glBindBuffer(GL_ARRAY_BUFFER,vbo);glBufferData(GL_ARRAY_BUFFER,v.size()*sizeof(float),v.data(),GL_STREAM_DRAW);
 glEnableVertexAttribArray(0);glVertexAttribPointer(0,2,GL_FLOAT,GL_FALSE,16,(void*)0);
 glEnableVertexAttribArray(1);glVertexAttribPointer(1,2,GL_FLOAT,GL_FALSE,16,(void*)8);
 glDrawArrays(GL_TRIANGLES,0,v.size()/4);
 if(glGetError()!=GL_NO_ERROR)throw std::runtime_error("GLES draw failed");
}
extern "C" JNIEXPORT jintArray JNICALL Java_org_independent_beauty_GlesBridge_render(JNIEnv* e,jclass,jint w,jint h,jintArray pixels,jfloatArray mask,jfloatArray mesh,jfloat strength,jfloat retention,jfloat tone){
 try{
  if(w<2||h<2||1LL*w*h>4000000||!pixels||!mask||!mesh||e->GetArrayLength(pixels)!=w*h||e->GetArrayLength(mask)!=w*h||e->GetArrayLength(mesh)%12||e->GetArrayLength(mesh)<12||e->GetArrayLength(mesh)>2400000)throw std::invalid_argument("buffers");
  if(!std::isfinite(strength)||!std::isfinite(retention)||!std::isfinite(tone)||strength<0||strength>1||retention<0||retention>1||tone<-1||tone>1)throw std::invalid_argument("settings");
  std::vector<jint> argb(w*h);std::vector<float> m(w*h),tri(e->GetArrayLength(mesh));
  e->GetIntArrayRegion(pixels,0,w*h,argb.data());e->GetFloatArrayRegion(mask,0,w*h,m.data());e->GetFloatArrayRegion(mesh,0,tri.size(),tri.data());
  std::vector<uint8_t> rgba(w*h*4);for(size_t i=0;i<argb.size();i++){uint32_t x=argb[i];if(!std::isfinite(m[i]))throw std::invalid_argument("mask");rgba[i*4]=(x>>16)&255;rgba[i*4+1]=(x>>8)&255;rgba[i*4+2]=x&255;rgba[i*4+3]=uint8_t(std::lround(std::clamp(m[i],0.f,1.f)*255));}
  std::vector<float> vertices;vertices.reserve(tri.size());
  for(size_t i=0;i<tri.size();i+=12)for(int j=0;j<3;j++){
   float x=tri[i+2*j],y=tri[i+2*j+1],a=tri[i+6+2*j],b=tri[i+7+2*j];
   if(!std::isfinite(x)||!std::isfinite(y)||!std::isfinite(a)||!std::isfinite(b)||x<0||x>w-1||y<0||y>h-1||a<-1||a>w||b<-1||b>h)throw std::invalid_argument("mesh coordinates");
   if(x==0)x=a=-.5f;else if(x==w-1)x=a=w-.5f;if(y==0)y=b=-.5f;else if(y==h-1)y=b=h-.5f;
   vertices.insert(vertices.end(),{2*(a+.5f)/w-1,2*(b+.5f)/h-1,(x+.5f)/w,(y+.5f)/h});
  }
  Context ctx;ctx.init();GLint maxTex=0;glGetIntegerv(GL_MAX_TEXTURE_SIZE,&maxTex);if(w>maxTex||h>maxTex)throw std::runtime_error("texture limit");
  GLuint t[5],fb[4],vao,vbo;glGenTextures(5,t);glGenFramebuffers(4,fb);glGenVertexArrays(1,&vao);glBindVertexArray(vao);glGenBuffers(1,&vbo);
  tex(t[0],w,h,rgba.data());
  for(int i=0;i<4;i++){tex(t[i+1],w,h,nullptr);glBindFramebuffer(GL_FRAMEBUFFER,fb[i]);glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,t[i+1],0);if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw std::runtime_error("FBO");}
  GLuint p=program(warp),q=program(skin),r=program(mixShader);
  std::vector<float> full={-1,-1,0,0,1,-1,1,0,1,1,1,1,-1,-1,0,0,1,1,1,1,-1,1,0,1};
  glUseProgram(p);bind(p,"source",t[0],0);draw(p,fb[0],vbo,vertices,w,h);
  float k=std::max(1.f,std::min(w,h)/320.f);
  glUseProgram(q);bind(q,"source",t[1],0);bind(q,"guide",t[1],1);glUniform2f(glGetUniformLocation(q,"stepUV"),k/w,0);draw(q,fb[1],vbo,full,w,h);
  glUseProgram(q);bind(q,"source",t[2],0);bind(q,"guide",t[1],1);glUniform2f(glGetUniformLocation(q,"stepUV"),0,k/h);draw(q,fb[2],vbo,full,w,h);
  glUseProgram(r);bind(r,"source",t[1],0);bind(r,"blurred",t[3],1);glUniform1f(glGetUniformLocation(r,"strength"),strength);glUniform1f(glGetUniformLocation(r,"retention"),retention);glUniform1f(glGetUniformLocation(r,"tone"),tone);draw(r,fb[3],vbo,full,w,h);
  glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,rgba.data());if(glGetError()!=GL_NO_ERROR)throw std::runtime_error("readback");
  for(size_t i=0;i<argb.size();i++)argb[i]=jint(0xff000000u|(uint32_t(rgba[4*i])<<16)|(uint32_t(rgba[4*i+1])<<8)|rgba[4*i+2]);
  glDeleteProgram(p);glDeleteProgram(q);glDeleteProgram(r);glDeleteBuffers(1,&vbo);glDeleteVertexArrays(1,&vao);glDeleteFramebuffers(4,fb);glDeleteTextures(5,t);
  jintArray out=e->NewIntArray(argb.size());if(out)e->SetIntArrayRegion(out,0,argb.size(),argb.data());return out;
 }catch(const std::exception& ex){e->ThrowNew(e->FindClass("java/lang/IllegalStateException"),ex.what());return nullptr;}
}
EOF
cat > app/src/main/java/org/independent/beauty/GlesBridge.java <<'EOF'
package org.independent.beauty;
public final class GlesBridge {
 static { System.loadLibrary("beauty_gles"); }
 public static native int[] render(int w,int h,int[] pixels,float[] mask,float[] mesh,float strength,float retention,float tone);
}
EOF
cat > app/src/main/java/org/independent/beauty/PreviewActivity.java <<'EOF'
package org.independent.beauty;
import android.app.Activity;
import android.os.Bundle;
import android.content.Intent;
import android.graphics.*;
import android.widget.*;
import android.view.*;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import java.util.*;
import java.util.concurrent.*;
public class PreviewActivity extends Activity {
 final ExecutorService worker=Executors.newSingleThreadExecutor();
 ImageView image;TextView status;Button open,toggle,render;SeekBar strength;Bitmap src,out;List<NormalizedLandmark> pts;
 boolean showResult=true;
 static final int[] OVAL={10,338,297,332,284,251,389,356,454,323,361,288,397,365,379,378,400,377,152,148,176,149,150,136,172,58,132,93,234,127,162,21,54,103,67,109};
 static final int[][] HOLES={{33,7,163,144,145,153,154,155,133,173,157,158,159,160,161,246},{362,382,381,380,374,373,390,249,263,466,388,387,386,385,384,398},{61,185,40,39,37,0,267,269,270,409,291,375,321,405,314,17,84,181,91,146}};
 public void onCreate(Bundle b){
  super.onCreate(b);LinearLayout v=new LinearLayout(this);v.setOrientation(1);v.setPadding(24,50,24,24);
  status=new TextView(this);status.setText("Beauty GLES v2.0 preview | Select portrait");v.addView(status);
  image=new ImageView(this);image.setScaleType(ImageView.ScaleType.FIT_CENTER);v.addView(image,new LinearLayout.LayoutParams(-1,0,1));
  open=new Button(this);open.setText("Open photo");v.addView(open);open.setOnClickListener(x->{Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("image/*");i.addCategory(Intent.CATEGORY_OPENABLE);startActivityForResult(i,10);});
  strength=new SeekBar(this);strength.setMax(100);strength.setProgress(65);v.addView(strength);
  render=new Button(this);render.setText("Apply GLES beauty");render.setEnabled(false);v.addView(render);render.setOnClickListener(x->apply());
  toggle=new Button(this);toggle.setText("Original / result");v.addView(toggle);toggle.setOnClickListener(x->{showResult=!showResult;image.setImageBitmap(showResult&&out!=null?out:src);});
  setContentView(v);
 }
 protected void onActivityResult(int request,int result,Intent data){
  super.onActivityResult(request,result,data);if(request!=10||result!=RESULT_OK||data==null||data.getData()==null)return;
  open.setEnabled(false);render.setEnabled(false);status.setText("MediaPipe face detection...");
  worker.execute(()->{try{
   Bitmap b=ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(),data.getData()),(d,i,s)->{
    d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);int w=i.getSize().getWidth(),h=i.getSize().getHeight();float k=Math.min(1,960f/Math.max(w,h));d.setTargetSize(Math.max(2,Math.round(w*k)),Math.max(2,Math.round(h*k)));
   }).copy(Bitmap.Config.ARGB_8888,false);
   var options=FaceLandmarker.FaceLandmarkerOptions.builder().setBaseOptions(BaseOptions.builder().setModelAssetPath("face_landmarker.task").build()).setRunningMode(RunningMode.IMAGE).setNumFaces(1).build();
   var lm=FaceLandmarker.createFromOptions(this,options);var mp=new BitmapImageBuilder(b).build();List<NormalizedLandmark> pp;
   try{var faces=lm.detect(mp).faceLandmarks();if(faces.isEmpty())throw new IllegalArgumentException("No face");pp=new ArrayList<>(faces.get(0));}finally{mp.close();lm.close();}
   runOnUiThread(()->{src=b;pts=pp;out=null;image.setImageBitmap(src);open.setEnabled(true);render.setEnabled(true);apply();});
  }catch(Exception e){runOnUiThread(()->{status.setText(e.toString());open.setEnabled(true);});}});
 }
 static Path path(List<NormalizedLandmark> p,int[] ids,int w,int h){Path a=new Path();a.moveTo(p.get(ids[0]).x()*w,p.get(ids[0]).y()*h);for(int j=1;j<ids.length;j++)a.lineTo(p.get(ids[j]).x()*w,p.get(ids[j]).y()*h);a.close();return a;}
 static float area(float[] a,int i){return (a[i+2]-a[i])*(a[i+5]-a[i+1])-(a[i+3]-a[i+1])*(a[i+4]-a[i]);}
 static float[] mesh(int w,int h,List<NormalizedLandmark> p,float strength){
  // Independent coarse-grid validation fixture, not the full v1.9 CPU core.
  float l=w,r=0,t=h,b=0;
  for(var x:p){l=Math.min(l,x.x()*w);r=Math.max(r,x.x()*w);t=Math.min(t,x.y()*h);b=Math.max(b,x.y()*h);}
  float cx=(l+r)/2,cy=(t+b)/2,fw=Math.max(20,r-l),fh=Math.max(20,b-t);
  int nx=48,ny=48;float[] base=new float[nx*ny*12*2];int at=0;
  for(int y=0;y<ny;y++)for(int x=0;x<nx;x++){
   float x0=x*(w-1f)/nx,x1=(x+1)*(w-1f)/nx,y0=y*(h-1f)/ny,y1=(y+1)*(h-1f)/ny;
   for(float[] s:new float[][]{{x0,y0,x1,y0,x1,y1},{x0,y0,x1,y1,x0,y1}}){
    System.arraycopy(s,0,base,at,6);
    for(int j=0;j<6;j+=2){float px=s[j],py=s[j+1],u=(px-cx)/(fw*.65f),v=(py-cy)/(fh*.65f),q=u*u+v*v;
     float d=q<1?strength*.13f*(1-q)*(1-q):0;
     if(px==0||px==w-1||py==0||py==h-1)d=0;
     base[at+6+j]=px-(px-cx)*d;base[at+7+j]=py;
    }at+=12;
   }
  }
  for(int i=0;i<base.length;i+=12)if(area(base,i+6)<.25f*area(base,i))throw new IllegalArgumentException("unsafe mesh");
  return base;
 }
 void apply(){
  Bitmap b=src;List<NormalizedLandmark> p=pts;if(b==null||p==null)return;float s=strength.getProgress()/100f;
  open.setEnabled(false);render.setEnabled(false);status.setText("Native EGL / OpenGL ES...");
  worker.execute(()->{try{
   int w=b.getWidth(),h=b.getHeight();Bitmap mb=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);Canvas c=new Canvas(mb);c.drawColor(Color.BLACK);
   Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);paint.setColor(Color.WHITE);c.drawPath(path(p,OVAL,w,h),paint);paint.setColor(Color.BLACK);for(int[] ids:HOLES)c.drawPath(path(p,ids,w,h),paint);
   int[] px=new int[w*h],mp=new int[w*h];float[] mask=new float[w*h];b.getPixels(px,0,w,0,0,w,h);mb.getPixels(mp,0,w,0,0,w,h);for(int i=0;i<mask.length;i++)mask[i]=Color.red(mp[i])/255f;
   long start=System.nanoTime();int[] q=GlesBridge.render(w,h,px,mask,mesh(w,h,p,s),s,.28f,0);long ms=(System.nanoTime()-start)/1000000;
   Bitmap result=Bitmap.createBitmap(q,w,h,Bitmap.Config.ARGB_8888);
   runOnUiThread(()->{out=result;showResult=true;image.setImageBitmap(result);status.setText(p.size()+" landmarks | Native GLES | "+ms+" ms (mesh + render)");open.setEnabled(true);render.setEnabled(true);});
  }catch(Exception e){runOnUiThread(()->{status.setText("GLES failed: "+e);open.setEnabled(true);render.setEnabled(true);});}});
 }
 @Override protected void onDestroy(){worker.shutdownNow();super.onDestroy();}
}
EOF
