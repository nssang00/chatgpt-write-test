package kr.example.gpssim;
import android.app.*;
import android.content.*;
import android.location.*;
import android.os.*;
import android.content.pm.ServiceInfo;
import com.google.android.gms.location.*;
import com.google.android.gms.common.*;
import com.google.android.gms.tasks.Task;
import java.util.*;

public class SimulationService extends Service {
    static final String START="start", PAUSE="pause", RESUME="resume", STOP="stop";
    static Engine pending,current;
    static boolean pendingFused=false,pendingPlatform=true,pendingDiagnostics=false;
    static int pendingInterval=250;
    static Double pendingAltitude=null;
    static String status="정지", injection="주입 대기";
    static boolean running=false,paused=false,starting=false,cleaning=false;
    private boolean fusedMode,platformMode,diagnosticMode,closed,ending,inFlight;
    private LiveDiagnostics monitor;
    private Task<Void> locationTask;
    private String modeName(){return fusedMode?(platformMode?"GPS / Network + Fused":"Fused"):"GPS / Network";}
    private FusedLocationProviderClient fused;
    private Task<Void> enableTask;
    private LocationManager manager;
    private PowerManager.WakeLock lock;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final List<String> providers=new ArrayList<>();
    private long last;
    private int interval, sent;
    private Double altitude;
    private final Runnable timeout=()->fail("Fused API 응답 시간 초과");
    private final Runnable tick=()->tickOnce();
    private void tickOnce(){
        if(closed||ending||!running||current==null||inFlight)return;
        long now=SystemClock.elapsedRealtimeNanos(); double dt=(now-last)/1e9;last=now;
        try{
            if(!paused&&dt>5){paused=true;status="실행 지연으로 일시정지";updateNotice();}
            if(!paused)current.advance(dt);
            publish(paused?0:current.speed,()->{
                if(current.done){finish("도착 · 모의 위치 종료");return;}
                handler.postDelayed(tick,paused?1000:interval);
            });
        }catch(Exception e){fail(e.toString());}
    }
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent i,int flags,int id){
        String action=i==null?STOP:i.getAction();
        if(START.equals(action)){
            if(running||starting||cleaning){pending=null;return START_NOT_STICKY;}
            current=pending;pending=null;
            if(current==null){stopSelf();return START_NOT_STICKY;}
            fusedMode=pendingFused;platformMode=pendingPlatform;diagnosticMode=pendingDiagnostics;interval=pendingInterval;altitude=pendingAltitude;
            starting=true;sent=0;injection="주입 대기";status="시작 준비";
            try{
                createChannel();
                if(diagnosticMode&&checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)!=android.content.pm.PackageManager.PERMISSION_GRANTED)throw new SecurityException("실시간 진단에 정확한 위치 권한 필요");
                if(Build.VERSION.SDK_INT>=34)startForeground(7,notice(),ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE|(diagnosticMode?ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION:0));
                else if(diagnosticMode)startForeground(7,notice(),ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);else startForeground(7,notice(),0);
                lock=((PowerManager)getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"gpssim:route");lock.acquire();
                manager=(LocationManager)getSystemService(LOCATION_SERVICE);
                if(platformMode){add(LocationManager.GPS_PROVIDER);add(LocationManager.NETWORK_PROVIDER);}
                if(fusedMode){
                    int code=GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this);
                    if(code!=ConnectionResult.SUCCESS)throw new IllegalStateException("Google Play 서비스 상태 "+code);
                    fused=LocationServices.getFusedLocationProviderClient(this);
                    enableTask=fused.setMockMode(true);
                    handler.postDelayed(timeout,15000);
                    enableTask.addOnCompleteListener(task->{
                        handler.removeCallbacks(timeout);
                        if(closed||ending)return;
                        if(task.isSuccessful())begin();else fail("Fused 모의 모드 시작 실패: "+task.getException());
                    });
                }else{begin();}
            }catch(Exception e){fail(e.toString());}
        }else if(PAUSE.equals(action)&&running){
            paused=true;status="일시정지";if(current.auto)current.speed=0;
            handler.removeCallbacks(tick);last=SystemClock.elapsedRealtimeNanos();
            if(!inFlight)handler.post(tick);updateNotice();
        }else if(RESUME.equals(action)&&running&&paused){
            paused=false;status="주행 중";last=SystemClock.elapsedRealtimeNanos();
            handler.removeCallbacks(tick);if(!inFlight)handler.post(tick);updateNotice();
        }else if(STOP.equals(action)){finish("사용자 종료 · 모의 위치 종료");}
        return START_NOT_STICKY;
    }
    private void begin(){
        starting=false;running=true;paused=false;status="주행 중 ("+modeName()+")";
        if(diagnosticMode){LiveDiagnostics.reset(modeName()+" interval_ms="+interval);try{monitor=new LiveDiagnostics(this);monitor.start(interval);}catch(Exception e){LiveDiagnostics.event("diagnostic","start error "+e.getClass().getSimpleName());}}
        last=SystemClock.elapsedRealtimeNanos();updateNotice();
        try{publish(current.speed,()->handler.postDelayed(tick,interval));}catch(Exception e){fail(e.toString());}
    }
    private void add(String provider){
        manager.addTestProvider(provider,false,false,false,false,altitude!=null,true,true,Criteria.POWER_LOW,Criteria.ACCURACY_FINE);
        providers.add(provider);manager.setTestProviderEnabled(provider,true);
    }
    private Location sample(String provider,double speed){
        Engine.Point p=current.point();Location l=new Location(provider);
        l.setLatitude(p.lat);l.setLongitude(p.lon);l.setAccuracy(8);
        l.setSpeed((float)speed);l.setSpeedAccuracyMetersPerSecond(1);
        if(speed>0){l.setBearing((float)current.heading());l.setBearingAccuracyDegrees(10);}
        if(altitude!=null){l.setAltitude(altitude);l.setVerticalAccuracyMeters(15);}
        l.setTime(System.currentTimeMillis());l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
        if(Build.VERSION.SDK_INT>=31)l.setMock(true);
        return l;
    }
    private void publish(double speed,Runnable next){
        for(String p:providers)manager.setTestProviderLocation(p,sample(p,speed));
        if(fusedMode){
            inFlight=true;handler.postDelayed(timeout,15000);
            locationTask=fused.setMockLocation(sample("fused",speed));locationTask.addOnCompleteListener(t->{
                handler.removeCallbacks(timeout);inFlight=false;
                if(closed||ending)return;
                if(!t.isSuccessful()){fail("Fused 위치 주입 실패: "+t.getException());return;}
                injection=modeName()+" 주입 성공 "+(++sent)+"회 (수신 확인은 별도 진단)";
                if(diagnosticMode)LiveDiagnostics.event("inject",modeName()+" success="+sent);
                next.run();
            });
        }else{
            injection="GPS / Network 주입 성공 "+(++sent)+"회 (수신 확인은 별도 진단)";
            if(diagnosticMode)LiveDiagnostics.event("inject",modeName()+" success="+sent);
            next.run();
        }
    }
    private void fail(String message){if(diagnosticMode)LiveDiagnostics.event("error",message);injection="오류: "+message;finish("실행 실패 · "+message);}
    private void finish(String message){if(ending)return;ending=true;status=message;handler.removeCallbacksAndMessages(null);stopSelf();}
    private void createChannel(){getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("sim","모의 위치 테스트",NotificationManager.IMPORTANCE_LOW));}
    private PendingIntent command(String action,int code){return PendingIntent.getService(this,code,new Intent(this,SimulationService.class).setAction(action),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);}
    private Notification notice(){return new Notification.Builder(this,"sim").setSmallIcon(android.R.drawable.ic_menu_mylocation).setContentTitle("GPS 모의 위치 테스트").setContentText(status).setOngoing(true).setContentIntent(PendingIntent.getActivity(this,4,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT)).addAction(new Notification.Action.Builder(null,paused?"재개":"일시정지",command(paused?RESUME:PAUSE,1)).build()).addAction(new Notification.Action.Builder(null,"종료",command(STOP,2)).build()).build();}
    private void updateNotice(){getSystemService(NotificationManager.class).notify(7,notice());}
    private void disableFused(){
        try{fused.setMockMode(false).addOnCompleteListener(t->{cleaning=false;if(!t.isSuccessful())status+=" · Fused 종료 실패: 개발자 옵션 확인";else status+=" · Fused 모드 해제 확인";});}
        catch(Exception e){cleaning=false;status+=" · Fused 종료 실패: "+e;}
    }
    @Override public void onDestroy(){
        closed=true;handler.removeCallbacksAndMessages(null);if(monitor!=null)monitor.stop();
        boolean failed=false;for(String p:providers){try{manager.removeTestProvider(p);}catch(Exception e){failed=true;}}
        providers.clear();if(failed)status+=" · 공급자 제거 실패";
        if(fused!=null&&enableTask!=null){cleaning=true;if(!enableTask.isComplete())enableTask.addOnCompleteListener(t->disableFused());else if(locationTask!=null&&!locationTask.isComplete())locationTask.addOnCompleteListener(t->disableFused());else disableFused();}
        if(lock!=null&&lock.isHeld())lock.release();running=false;starting=false;paused=false;pending=null;
        stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy();
    }
}
