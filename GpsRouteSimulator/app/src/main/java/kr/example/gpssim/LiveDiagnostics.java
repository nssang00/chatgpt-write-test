package kr.example.gpssim;

import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.location.GnssStatus;
import android.os.*;
import com.google.android.gms.location.*;
import java.util.*;

final class LiveDiagnostics {
    private static final int MAX_LOG=3000;
    private static final ArrayDeque<String> log=new ArrayDeque<>();
    private static final String[] names={"GPS","Network","Fused"};
    private static final int[] counts=new int[3],mockCounts=new int[3];
    private static final long[] last=new long[3],sampleTime=new long[3];
    private static final String[] state={"대기","대기","대기"};
    private static String gnss="콜백 없음",session="진단 미실행";
    private static long gnssTime,started;
    private final LocationManager manager;
    private final FusedLocationProviderClient fused;
    private final List<android.location.LocationListener> listeners=new ArrayList<>();
    private LocationCallback fusedCallback;
    private GnssStatus.Callback gnssCallback;
    private boolean closed=false;
    LiveDiagnostics(Context c){
        manager=c.getSystemService(LocationManager.class);
        fused=LocationServices.getFusedLocationProviderClient(c);
    }
    static synchronized void reset(String mode){
        log.clear();Arrays.fill(counts,0);Arrays.fill(mockCounts,0);Arrays.fill(last,0);Arrays.fill(sampleTime,0);Arrays.fill(state,"대기");
        gnss="콜백 없음";gnssTime=0;started=SystemClock.elapsedRealtime();session="진단 실행 중";event("session",mode);
    }
    static synchronized void event(String tag,String value){
        if(started==0)return;
        if(log.size()>=MAX_LOG)log.removeFirst();
        log.addLast(String.format(Locale.US,"%.3f\t%s\t%s",(SystemClock.elapsedRealtime()-started)/1000.0,tag,value.replace('\n',' ').replace('\t',' ')));
    }
    static synchronized void record(int i,Location l){
        if(l==null)return;
        long now=SystemClock.elapsedRealtime();
        long stamp=l.getElapsedRealtimeNanos()/1000000;
        boolean mock=Build.VERSION.SDK_INT>=31?l.isMock():l.isFromMockProvider();
        long gap=last[i]==0?-1:now-last[i];
        if(stamp==sampleTime[i]&&counts[i]>0){event(names[i],"duplicate timestamp");return;}
        counts[i]++;if(mock)mockCounts[i]++;last[i]=now;sampleTime[i]=stamp;
        state[i]=mock?"모의 위치":"모의 표시 없음";
        event(names[i],String.format(Locale.US,"count=%d mock=%s age_ms=%d gap_ms=%d accuracy_m=%.1f speed_mps=%s",counts[i],mock,now-stamp,gap,l.getAccuracy(),l.hasSpeed()?String.format(Locale.US,"%.2f",l.getSpeed()):"unknown"));
    }
    static synchronized void gnssState(String s){gnss=s;gnssTime=SystemClock.elapsedRealtime();event("GNSS",s);}
    static synchronized void error(int i,String s){state[i]=s;event(names[i],s);}
    static synchronized String summary(){
        long now=SystemClock.elapsedRealtime();StringBuilder b=new StringBuilder(session);
        for(int i=0;i<3;i++){
            b.append("\n").append(names[i]).append(": ").append(counts[i]).append("회 (모의 ").append(mockCounts[i]).append("회) · ").append(state[i]);
            if(last[i]>0)b.append(String.format(Locale.KOREA," · 마지막 %.1f초 전 / 위치 나이 %.1f초",(now-last[i])/1000.0,(now-sampleTime[i])/1000.0));
        }
        b.append("\nGNSS 실제 콜백: ").append(gnss);if(gnssTime>0)b.append(String.format(Locale.KOREA," (%.1f초 전)",(now-gnssTime)/1000.0));
        return b.toString();
    }
    static synchronized String export(){StringBuilder b=new StringBuilder("GPS Route Simulator 0.3 diagnostic log\n좌표/주소 미기록 · 최근 최대 3000개 이벤트 · 앱 자체 수신만 측정\n").append(summary()).append("\n\nelapsed_s\tsource\tevent\n");for(String line:log)b.append(line).append('\n');return b.toString();}
    void start(int interval){
        String[] providers={LocationManager.GPS_PROVIDER,LocationManager.NETWORK_PROVIDER};
        for(int i=0;i<2;i++){
            final int index=i;
            android.location.LocationListener listener=new android.location.LocationListener(){
                @Override public void onLocationChanged(Location l){if(!closed)record(index,l);}
                @Override public void onProviderDisabled(String p){if(!closed)error(index,"공급자 비활성");}
                @Override public void onProviderEnabled(String p){if(!closed)event(names[index],"provider enabled");}
                @Override public void onStatusChanged(String p,int s,Bundle b){}
            };
            try{manager.requestLocationUpdates(providers[i],interval,0f,listener,Looper.getMainLooper());listeners.add(listener);}
            catch(Exception e){error(i,"등록 실패: "+e.getClass().getSimpleName());}
        }
        fusedCallback=new LocationCallback(){
            @Override public void onLocationResult(LocationResult result){if(!closed)for(Location l:result.getLocations())record(2,l);}
            @Override public void onLocationAvailability(LocationAvailability a){if(!closed)event("Fused","availability="+a.isLocationAvailable());}
        };
        final LocationCallback cb=fusedCallback;
        try{
            com.google.android.gms.location.LocationRequest req=new com.google.android.gms.location.LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY,interval).setMinUpdateIntervalMillis(interval).setMaxUpdateDelayMillis(0).build();
            fused.requestLocationUpdates(req,cb,Looper.getMainLooper()).addOnCompleteListener(t->{if(closed){fused.removeLocationUpdates(cb);return;}if(!t.isSuccessful())error(2,"등록 실패: "+t.getException());});
        }catch(Exception e){error(2,"등록 실패: "+e.getClass().getSimpleName());}
        gnssCallback=new GnssStatus.Callback(){
            @Override public void onStarted(){if(!closed)gnssState("시작");}
            @Override public void onStopped(){if(!closed)gnssState("중지");}
            @Override public void onFirstFix(int ms){if(!closed)gnssState("첫 fix "+ms+"ms");}
            @Override public void onSatelliteStatusChanged(GnssStatus s){if(closed)return;int used=0;for(int i=0;i<s.getSatelliteCount();i++)if(s.usedInFix(i))used++;gnssState("보고 위성 "+s.getSatelliteCount()+" / fix 사용 "+used);}
        };
        try{if(!manager.registerGnssStatusCallback(gnssCallback,new Handler(Looper.getMainLooper())))gnssState("등록 거부");}
        catch(Exception e){gnssState("등록 실패: "+e.getClass().getSimpleName());}
    }
    void stop(){
        closed=true;
        for(android.location.LocationListener l:listeners){try{manager.removeUpdates(l);}catch(Exception ignored){}}
        listeners.clear();
        if(fusedCallback!=null)try{fused.removeLocationUpdates(fusedCallback);}catch(Exception ignored){}
        if(gnssCallback!=null)try{manager.unregisterGnssStatusCallback(gnssCallback);}catch(Exception ignored){}
        synchronized(LiveDiagnostics.class){session="진단 종료 · 마지막 기록";event("session","stopped");}
    }
}
