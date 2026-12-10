from pathlib import Path
p=Path('android-gles-preview')
j=p/'app/src/main/java/org/independent/beauty'
g=p/'app/build.gradle'
s=g.read_text().replace("versionCode 20","versionCode 21").replace("versionName '2.0-preview'","versionName '2.1-preview'")
s+="\ndependencies {\n implementation 'androidx.activity:activity:1.9.3'\n implementation 'androidx.camera:camera-camera2:1.4.2'\n implementation 'androidx.camera:camera-lifecycle:1.4.2'\n}\n"
g.write_text(s)
m=p/'app/src/main/AndroidManifest.xml'
s=m.read_text().replace('<application','<uses-permission android:name="android.permission.CAMERA"/>\n<uses-feature android:name="android.hardware.camera.front" android:required="false"/>\n<application',1).replace('</application>','<activity android:name=".CameraActivity" android:exported="false" android:screenOrientation="portrait"/>\n</application>')
m.write_text(s)
(j/'CameraActivity.java').write_text((p/'CameraActivity.java').read_text())
a=j/'PreviewActivity.java'
s=a.read_text().replace('setContentView(v);','Button camera=new Button(this);camera.setText("Live camera");camera.setOnClickListener(x->startActivity(new Intent(this,CameraActivity.class)));v.addView(camera);\n  setContentView(v);',1).replace('GlesBridge.render(w,h,px,mask,mesh(w,h,p,s),s,.28f,0)','GlesBridge.renderPhoto(w,h,px,mask,mesh(w,h,p,s),s,.28f,0)')
a.write_text(s)
a=j/'GlesBridge.java'
s=a.read_text()
s=s[:s.rfind('}')]+''' public static native void releaseSession();
 public static int[] renderPhoto(int w,int h,int[] p,float[] mask,float[] mesh,float s,float r,float t){
  try{return render(w,h,p,mask,mesh,s,r,t);}finally{releaseSession();}
 }
}
'''
a.write_text(s)
f=p/'app/src/main/cpp/gles_jni.cpp'
s=f.read_text().replace('#include <cstdint>','#include <cstdint>\n#include <memory>\n#include <mutex>')
# Ref-count EGL initialization across worker sessions.
s=s.replace('struct Context {','static std::mutex displayMutex;\nstatic unsigned displayUsers=0;\nstruct Context {\n bool registered=false;')
s=s.replace('if(d==EGL_NO_DISPLAY||!eglInitialize(d,nullptr,nullptr)||!eglBindAPI(EGL_OPENGL_ES_API))throw std::runtime_error("EGL init");','''{
   std::lock_guard<std::mutex> lock(displayMutex);
   if(d==EGL_NO_DISPLAY||(!displayUsers&&!eglInitialize(d,nullptr,nullptr)))throw std::runtime_error("EGL init");
   ++displayUsers;registered=true;
  }
  if(!eglBindAPI(EGL_OPENGL_ES_API))throw std::runtime_error("EGL bind");''')
s=s.replace('eglTerminate(d);}}','if(registered){std::lock_guard<std::mutex> lock(displayMutex);if(--displayUsers==0)eglTerminate(d);}}}')
marker='extern "C" JNIEXPORT jintArray JNICALL Java_org_independent_beauty_GlesBridge_render'
i=s.index(marker)
s=s[:i]+'''struct Session {
 Context ctx;GLuint t[5]={},fb[4]={},vao=0,vbo=0,p=0,q=0,r=0;int w=0,h=0;
 void init(){
  ctx.init();glGenTextures(5,t);glGenFramebuffers(4,fb);
  glGenVertexArrays(1,&vao);glBindVertexArray(vao);glGenBuffers(1,&vbo);
  p=program(warp);q=program(skin);r=program(mixShader);
 }
 void resize(int W,int H,const void* data){
  glActiveTexture(GL_TEXTURE0);
  if(w==W&&h==H){glBindTexture(GL_TEXTURE_2D,t[0]);glTexSubImage2D(GL_TEXTURE_2D,0,0,0,W,H,GL_RGBA,GL_UNSIGNED_BYTE,data);return;}
  GLint maxTex=0;glGetIntegerv(GL_MAX_TEXTURE_SIZE,&maxTex);
  if(W>maxTex||H>maxTex)throw std::runtime_error("texture limit");
  tex(t[0],W,H,data);
  for(int i=0;i<4;i++){tex(t[i+1],W,H,nullptr);glBindFramebuffer(GL_FRAMEBUFFER,fb[i]);glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,t[i+1],0);if(glCheckFramebufferStatus(GL_FRAMEBUFFER)!=GL_FRAMEBUFFER_COMPLETE)throw std::runtime_error("FBO");}
  w=W;h=H;
 }
 ~Session(){if(ctx.c!=EGL_NO_CONTEXT&&ctx.s!=EGL_NO_SURFACE){
  glDeleteProgram(p);glDeleteProgram(q);glDeleteProgram(r);glDeleteBuffers(1,&vbo);glDeleteVertexArrays(1,&vao);glDeleteFramebuffers(4,fb);glDeleteTextures(5,t);
 }}
};
static thread_local std::unique_ptr<Session> session;
extern "C" JNIEXPORT void JNICALL Java_org_independent_beauty_GlesBridge_releaseSession(JNIEnv*,jclass){session.reset();}
'''+s[i:]
a=s.index('  Context ctx;ctx.init();')
b=s.index('  std::vector<float> full=',a)
s=s[:a]+'''  if(!session){auto next=std::make_unique<Session>();next->init();session=std::move(next);}
  auto& ss=*session;ss.resize(w,h,rgba.data());
  auto* t=ss.t;auto* fb=ss.fb;GLuint vbo=ss.vbo,p=ss.p,q=ss.q,r=ss.r;glBindVertexArray(ss.vao);
'''+s[b:]
s=s.replace('  glDeleteProgram(p);glDeleteProgram(q);glDeleteProgram(r);glDeleteBuffers(1,&vbo);glDeleteVertexArrays(1,&vao);glDeleteFramebuffers(4,fb);glDeleteTextures(5,t);\n  jintArray out=', '  jintArray out=')
s=s.replace(' }catch(const std::exception& ex){e->ThrowNew',' }catch(const std::exception& ex){session.reset();e->ThrowNew')
f.write_text(s)
