package kr.example.gpssim;
import android.app.*;
import android.content.*;
import android.location.*;
import android.os.*;
import android.content.pm.ServiceInfo;
import java.util.*;

public class SimulationService extends Service {
    static final String START="start", PAUSE="pause", RESUME="resume", STOP="stop";
    static Engine pending, current;
    static String status="정지"; static boolean running=false, paused=false;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private LocationManager manager; private PowerManager.WakeLock lock;
    private final List<String> providers=new ArrayList<>();
    private long last;
    private final Runnable tick=new Runnable(){public void run(){
        if(!running||current==null)return;
        if(paused){try{publish(0);handler.postDelayed(this,1000);}catch(Exception e){status="모의 위치 오류: "+e.getMessage();stopSelf();}return;}
        long now=SystemClock.elapsedRealtimeNanos();double dt=(now-last)/1e9;last=now;
        try {
            // A long interruption must not teleport the test device.
            if(dt>5){paused=true;status="실행 지연으로 일시정지";publish(0);updateNotice();handler.postDelayed(this,1000);return;}
            current.advance(dt);publish(current.speed);
            if(current.done){status="도착 · 실제 위치 복원";stopSelf();return;}
            status="주행 중";handler.postDelayed(this,250);
        }catch(Exception e){status="모의 위치 오류: "+e.getMessage();stopSelf();}
    }};
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent i,int flags,int id){
        String action=i==null?STOP:i.getAction();
        if(START.equals(action)){
            if(running)return START_NOT_STICKY;
            current=pending;pending=null;
            if(current==null){stopSelf();return START_NOT_STICKY;}
            try {
                createChannel();Notification n=notice();
                if(Build.VERSION.SDK_INT>=34)startForeground(7,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);else startForeground(7,n);
                manager=(LocationManager)getSystemService(LOCATION_SERVICE);
                add(LocationManager.GPS_PROVIDER);add(LocationManager.NETWORK_PROVIDER);
                lock=((PowerManager)getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"gpssim:route");lock.acquire();
                running=true;paused=false;status="주행 중";publish(current.speed);last=SystemClock.elapsedRealtimeNanos();handler.postDelayed(tick,250);updateNotice();
            }catch(Exception e){status="시작 실패: 개발자 옵션의 모의 위치 앱 선택 확인 · "+e.getMessage();stopSelf();}
        }else if(PAUSE.equals(action)&&running){paused=true;handler.removeCallbacks(tick);status="일시정지";if(current.auto)current.speed=0;try{publish(0);handler.postDelayed(tick,1000);}catch(Exception e){status="모의 위치 오류: "+e.getMessage();stopSelf();}updateNotice();}
        else if(RESUME.equals(action)&&running&&paused){paused=false;status="주행 중";handler.removeCallbacks(tick);last=SystemClock.elapsedRealtimeNanos();handler.postDelayed(tick,250);updateNotice();}
        else if(STOP.equals(action)){status="사용자 종료 · 실제 위치 복원";stopSelf();}
        return START_NOT_STICKY;
    }
    private void add(String provider){
        manager.addTestProvider(provider,false,false,false,false,true,true,true,android.location.Criteria.POWER_LOW,android.location.Criteria.ACCURACY_FINE);
        providers.add(provider);manager.setTestProviderEnabled(provider,true);
    }
    private void publish(double speed){Engine.Point p=current.point();for(String provider:providers){Location l=new Location(provider);l.setLatitude(p.lat);l.setLongitude(p.lon);l.setAccuracy(8);l.setSpeed((float)speed);l.setBearing((float)current.heading());l.setTime(System.currentTimeMillis());l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());manager.setTestProviderLocation(provider,l);}}
    private void createChannel(){getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("sim","모의 위치 테스트",NotificationManager.IMPORTANCE_LOW));}
    private PendingIntent command(String action,int code){return PendingIntent.getService(this,code,new Intent(this,SimulationService.class).setAction(action),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);}
    private Notification notice(){return new Notification.Builder(this,"sim").setSmallIcon(android.R.drawable.ic_menu_mylocation).setContentTitle("GPS 모의 위치 테스트").setContentText(status).setOngoing(true).setContentIntent(PendingIntent.getActivity(this,4,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT)).addAction(new Notification.Action.Builder(null,paused?"재개":"일시정지",command(paused?RESUME:PAUSE,1)).build()).addAction(new Notification.Action.Builder(null,"종료",command(STOP,2)).build()).build();}
    private void updateNotice(){getSystemService(NotificationManager.class).notify(7,notice());}
    @Override public void onDestroy(){handler.removeCallbacksAndMessages(null);boolean failed=false;for(String p:providers){try{manager.removeTestProvider(p);}catch(Exception e){failed=true;}}providers.clear();if(lock!=null&&lock.isHeld())lock.release();running=false;paused=false;pending=null;if(failed)status+=" (모의 공급자 제거 실패: 개발자 옵션 확인)";stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy();}
}
