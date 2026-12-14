package kr.example.gpssim;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private EditText from,to,speed,fallback;private Switch auto;private Spinner provider,period;private EditText altitude;private TextView routeInfo,live,diagnostics,permissionState;private RouteView map;
    private Button start,fetch,load,save,pause,stop,cameraLoad; private List<Engine.Point> cameras=Collections.emptyList();private Engine.Route route;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();private final Handler ui=new Handler(Looper.getMainLooper());private boolean busy=false;
    private final Runnable refresh=new Runnable(){public void run(){render();ui.postDelayed(this,300);}};
    @Override public void onCreate(Bundle b){super.onCreate(b);
        ScrollView scroll=new ScrollView(this);LinearLayout root=new LinearLayout(this);root.setOrientation(1);root.setPadding(dp(20),dp(18),dp(20),dp(24));scroll.setFillViewport(true);scroll.addView(root);setContentView(scroll); if(Build.VERSION.SDK_INT>=35)scroll.setOnApplyWindowInsetsListener((v,insets)->{android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars());v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return insets;});
        TextView title=text("GPS 주행 테스트 v0.2",25);title.setTypeface(null,Typeface.BOLD);root.addView(title);
        root.addView(text("개발자용 모의 위치 · 실제 운전용 아님",14));
        Button settings=button("개발자 옵션 열기",root);settings.setOnClickListener(v->{try{startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));}catch(Exception e){toast("설정에서 개발자 옵션을 활성화하세요.");}});
        permissionState=text("",13);root.addView(permissionState);
        from=field(root,"출발지 주소 또는 위도,경도",false,"서울역");to=field(root,"목적지 주소 또는 위도,경도",false,"강남역");
        fetch=button("도로 경로 검색 (온라인)",root);fetch.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("외부 경로 서비스").setMessage("주소는 기기 지오코더로, 좌표는 FOSSGIS/OSRM 공개 서버로 전송됩니다. 소규모 테스트용이며 경로의 법정 제한속도는 제공되지 않습니다.").setNegativeButton("취소",null).setPositiveButton("검색",(d,w)->fetch()).show());
        LinearLayout files=new LinearLayout(this);root.addView(files);load=button("경로 CSV 불러오기",files);save=button("CSV 내보내기",files);
        load.setOnClickListener(v->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),10));
        save.setOnClickListener(v->startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/csv").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"route.csv"),11));
        cameraLoad=button("공공데이터 단속카메라 CSV 불러오기 (참고 표시)",root);cameraLoad.setOnClickListener(v->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),12));
        routeInfo=text("경로를 검색하거나 CSV를 불러오세요.",14);root.addView(routeInfo);map=new RouteView();root.addView(map,new LinearLayout.LayoutParams(-1,dp(190)));
        speed=field(root,"설정 속도 / 최고속도 (km/h)",true,"50");auto=new Switch(this);auto.setText("자동주행: 등록된 도로 제한속도 적용");auto.setChecked(true);root.addView(auto);fallback=field(root,"제한속도 미상 구간의 테스트 상한 (km/h)",true,"30");
        root.addView(text("미상 구간의 상한은 법정 제한속도가 아닙니다. 고정속도 모드는 테스트 중 초과를 표시합니다.",13));
        root.addView(text("모의 위치 공급자 (각각 독립 테스트)",14));
        provider=new Spinner(this);provider.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{"Android GPS / Network","Google Fused Location"}));root.addView(provider);
        root.addView(text("갱신 주기",14));period=new Spinner(this);period.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{"250 ms","500 ms","1000 ms"}));root.addView(period);
        altitude=field(root,"테스트 고도(m, 비우면 미제공)",false,"");altitude.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL|android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
        root.addView(text("고도·정확도는 시험용 입력/가정값이며 실제 센서 측정값이 아닙니다. 모의 위치 표시는 유지됩니다.",12));
        start=button("모의 위치 시작",root);start.setOnClickListener(v->start());
        LinearLayout controls=new LinearLayout(this);root.addView(controls);pause=button("일시정지",controls);stop=button("종료 / 실제 위치 복원",controls);pause.setOnClickListener(v->send(SimulationService.paused?SimulationService.RESUME:SimulationService.PAUSE));stop.setOnClickListener(v->send(SimulationService.STOP));
        live=text("정지",17);root.addView(live);Button diag=button("위치 공급자 수신 진단",root);diagnostics=text("진단 미실행",13);root.addView(diagnostics);diag.setOnClickListener(v->diagnose());root.addView(text("경로: © OpenStreetMap contributors · routing.openstreetmap.de (온라인 검색 시)\n제한속도: 불러온 CSV의 사용자 제공 자료. 현장 표지 및 최신 정보와 다를 수 있음.",12));
        TextView attribution=text("OpenStreetMap 지도 오류 수정 / 데이터 출처",12);attribution.setTextColor(0xff2467bb);attribution.setOnClickListener(v->{try{startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://www.openstreetmap.org/")));}catch(Exception ignored){}});root.addView(attribution);
        if(SimulationService.current!=null)route=SimulationService.current.route;
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=PackageManager.PERMISSION_GRANTED)requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},20);
        ui.post(refresh);
    }
    private int dp(int n){return (int)(n*getResources().getDisplayMetrics().density+.5f);}
    private TextView text(String t,int sp){TextView v=new TextView(this);v.setText(t);v.setTextSize(sp);v.setPadding(0,dp(5),0,dp(5));return v;}
    private Button button(String t,LinearLayout l){Button b=new Button(this);b.setText(t);b.setAllCaps(false);l.addView(b,l.getOrientation()==LinearLayout.HORIZONTAL?new LinearLayout.LayoutParams(0,-2,1):new LinearLayout.LayoutParams(-1,-2));return b;}
    private EditText field(LinearLayout l,String label,boolean num,String value){l.addView(text(label,14));EditText e=new EditText(this);e.setSingleLine();if(num)e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);e.setText(value);l.addView(e);return e;}
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    private void send(String action){startService(new Intent(this,SimulationService.class).setAction(action));}
    private boolean mockAllowed(){android.app.AppOpsManager a=getSystemService(android.app.AppOpsManager.class);try{return a.unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_MOCK_LOCATION,android.os.Process.myUid(),getPackageName())==android.app.AppOpsManager.MODE_ALLOWED;}catch(Exception e){return false;}}
    private void start(){try{if(route==null)return;if(!mockAllowed()){toast("개발자 옵션에서 이 앱을 모의 위치 앱으로 선택하세요.");startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));return;}String h=altitude.getText().toString().trim();Double alt=h.isEmpty()?null:Double.valueOf(h);if(alt!=null&&(!Double.isFinite(alt)||alt<-500||alt>10000))throw new IllegalArgumentException("테스트 고도 범위 -500~10000m");SimulationService.pendingAltitude=alt;SimulationService.pendingFused=provider.getSelectedItemPosition()==1;SimulationService.pendingInterval=new int[]{250,500,1000}[period.getSelectedItemPosition()];double v=Double.parseDouble(speed.getText().toString()),f=Double.parseDouble(fallback.getText().toString());SimulationService.pending=new Engine(route,v,auto.isChecked(),f);startForegroundService(new Intent(this,SimulationService.class).setAction(SimulationService.START));}catch(Exception e){SimulationService.pending=null;toast(e.getMessage());}}
    private void fetch(){String a=from.getText().toString().trim(),b=to.getText().toString().trim();if(a.isEmpty()||b.isEmpty()){toast("출발지와 목적지를 입력하세요.");return;}busy=true;render();worker.execute(()->{try{Engine.Route r=RouteIO.route(RouteIO.resolve(this,a),RouteIO.resolve(this,b));ui.post(()->accept(r));}catch(Exception e){error(e);}});}
    private void accept(Engine.Route r){if(isDestroyed())return;route=r;busy=false;render();}
    private void error(Exception e){ui.post(()->{if(isDestroyed())return;busy=false;toast("처리 실패: "+e.getMessage());render();});}
    @Override protected void onActivityResult(int req,int result,Intent data){super.onActivityResult(req,result,data);if(result!=RESULT_OK||data==null||data.getData()==null)return;android.net.Uri uri=data.getData();if(req==10){busy=true;render();worker.execute(()->{try(InputStream in=getContentResolver().openInputStream(uri)){if(in==null)throw new IOException("파일 열기 실패");Engine.Route r=RouteIO.csv(in);ui.post(()->accept(r));}catch(Exception e){error(e);}});}else if(req==12){busy=true;render();worker.execute(()->{try(InputStream in=getContentResolver().openInputStream(uri)){if(in==null)throw new IOException("파일 열기 실패");List<Engine.Point> loadedCameras=CameraData.load(in);ui.post(()->{if(isDestroyed())return;cameras=loadedCameras;busy=false;toast("카메라 좌표 "+loadedCameras.size()+"건 로드");render();});}catch(Exception e){error(e);}});}else if(req==11&&route!=null){Engine.Route r=route;worker.execute(()->{try(OutputStream out=getContentResolver().openOutputStream(uri)){if(out==null)throw new IOException("파일 쓰기 실패");RouteIO.write(out,r);ui.post(()->toast("CSV 저장 완료"));}catch(Exception e){error(e);}});}}
    private void render(){boolean active=SimulationService.running||SimulationService.starting||SimulationService.cleaning||SimulationService.pending!=null;boolean editable=!active&&!busy;fetch.setEnabled(editable);load.setEnabled(editable);cameraLoad.setEnabled(editable);save.setEnabled(route!=null&&!busy);start.setEnabled(editable&&route!=null);pause.setEnabled(SimulationService.running);stop.setEnabled(active);from.setEnabled(editable);to.setEnabled(editable);speed.setEnabled(editable);fallback.setEnabled(editable);auto.setEnabled(editable);provider.setEnabled(editable);period.setEnabled(editable);altitude.setEnabled(editable);permissionState.setText("모의 위치 권한: "+(mockAllowed()?"허용":"미허용")+" · "+SimulationService.injection);pause.setText(SimulationService.paused?"재개":"일시정지");
        if(busy)routeInfo.setText("경로 처리 중…");else if(route!=null){double known=0;for(int i=0;i<route.end.length;i++)if(route.limitKmh[i]>0)known+=route.end[i]-route.start(i);routeInfo.setText(String.format(Locale.KOREA,"경로 %.2f km · 제한속도 데이터 %.0f%%",route.total/1000,100*known/route.total));}
        Engine e=SimulationService.current;String status=SimulationService.status;if(e!=null&&e.route==route){Engine.Point p=e.point();double v=!SimulationService.running||SimulationService.paused?0:e.speed*3.6;String limit=e.limit()>0?String.format(Locale.KOREA,"%.0f km/h",e.limit()):"미상";live.setText(String.format(Locale.KOREA,"%s\n현재 %.1f km/h | 제한 %s%s\n이동 %.2f / %.2f km\n%.6f, %.6f",status,v,limit,SimulationService.running&&!SimulationService.paused&&e.overLimit()?" · 제한속도 초과":"",e.travelled/1000,e.route.total/1000,p.lat,p.lon)+(cameras.isEmpty()?"":"\n반경 150m 카메라 좌표 "+CameraData.countNear(cameras,p,150)+"건 (다른 도로 포함 가능)"));}else live.setText(status);map.invalidate();}
    private String reading(String name,android.location.Location l){if(l==null)return name+": 수신 기록 없음";boolean mock=Build.VERSION.SDK_INT>=31?l.isMock():l.isFromMockProvider();double age=Math.max(0,(SystemClock.elapsedRealtimeNanos()-l.getElapsedRealtimeNanos())/1e9);return String.format(Locale.KOREA,"%s: %s · %.1f초 전 · 정확도 %.1fm · %.6f, %.6f",name,mock?"모의 위치":"모의 표시 없음",age,l.getAccuracy(),l.getLatitude(),l.getLongitude());}
    private int diagnosticGeneration=0;
    private void diagnose(){
        if(checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION,android.Manifest.permission.ACCESS_COARSE_LOCATION},21);return;}
        int gen=++diagnosticGeneration;
        android.location.LocationManager m=getSystemService(android.location.LocationManager.class);
        StringBuilder report=new StringBuilder("최근 수신 기록 (실시간 수신을 보장하지 않음)\n");
        for(String p:new String[]{"gps","network"}){try{report.append(reading(p,m.getLastKnownLocation(p))).append("\n");}catch(Exception e){report.append(p).append(": ").append(e.getMessage()).append("\n");}}
        String base=report.toString();diagnostics.setText(base+"Fused 조회 중");
        try{com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(this).getLastLocation().addOnCompleteListener(this,t->{if(gen!=diagnosticGeneration)return;diagnostics.setText(base+(t.isSuccessful()?reading("Fused",t.getResult()):"Fused 오류: "+t.getException()));});}catch(Exception e){diagnostics.setText(base+"Fused 오류: "+e);}
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){super.onRequestPermissionsResult(request,permissions,results);if(request==21){if(checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED)diagnose();else diagnostics.setText("정확한 위치 권한을 허용해야 수신 진단 가능");}}
    @Override protected void onDestroy(){ui.removeCallbacksAndMessages(null);worker.shutdownNow();super.onDestroy();}
    private class RouteView extends View {
        Paint paint=new Paint(3);RouteView(){super(MainActivity.this);setContentDescription("경로 모식도");}
        @Override protected void onDraw(Canvas c){super.onDraw(c);c.drawColor(0xffedf2f6);if(route==null)return;double minX=180,maxX=-180,minY=90,maxY=-90;for(Engine.Point p:route.points){minX=Math.min(minX,p.lon);maxX=Math.max(maxX,p.lon);minY=Math.min(minY,p.lat);maxY=Math.max(maxY,p.lat);}double cos=Math.max(.01,Math.cos(Math.toRadians((minY+maxY)/2)));double scale=Math.min((getWidth()-dp(30))/Math.max(1e-8,(maxX-minX)*cos),(getHeight()-dp(30))/Math.max(1e-8,maxY-minY));double cx=(minX+maxX)/2,cy=(minY+maxY)/2;Path path=new Path();for(int i=0;i<route.points.length;i++){Engine.Point p=route.points[i];float x=(float)(getWidth()/2+(p.lon-cx)*cos*scale),y=(float)(getHeight()/2-(p.lat-cy)*scale);if(i==0)path.moveTo(x,y);else path.lineTo(x,y);}paint.setStyle(Paint.Style.STROKE);paint.setColor(0xff2467bb);paint.setStrokeWidth(dp(3));c.drawPath(path,paint);paint.setStyle(Paint.Style.FILL);Engine.Point[] marks={route.points[0],route.points[route.points.length-1]};int[] colors={0xff20835b,0xffb83b3b};for(int i=0;i<2;i++){paint.setColor(colors[i]);c.drawCircle((float)(getWidth()/2+(marks[i].lon-cx)*cos*scale),(float)(getHeight()/2-(marks[i].lat-cy)*scale),dp(5),paint);}Engine e=SimulationService.current;if(e!=null&&e.route==route){Engine.Point p=e.point();paint.setColor(0xff2467bb);c.drawCircle((float)(getWidth()/2+(p.lon-cx)*cos*scale),(float)(getHeight()/2-(p.lat-cy)*scale),dp(6),paint);}}
    }
}
