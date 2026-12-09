package kr.local.ontongfinder;
import android.Manifest;
import android.app.*;
import android.os.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.location.*;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.text.*;
import android.view.*;
import android.widget.*;
import org.maplibre.android.MapLibre;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.geometry.LatLngBounds;
import org.maplibre.android.maps.*;
import org.maplibre.android.style.sources.*;
import org.maplibre.android.style.layers.*;
import org.maplibre.android.style.expressions.Expression;
import org.maplibre.geojson.Feature;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import static org.maplibre.android.style.layers.PropertyFactory.*;

public class MainActivity extends Activity {
 final int GREEN=0xff164d40;final ExecutorService work=Executors.newSingleThreadExecutor();final Handler handler=new Handler(Looper.getMainLooper());
 MerchantDb db;MapView mapView;MapLibreMap map;GeoJsonSource points;EditText query;Spinner district,category,radius;LinearLayout list;TextView status,summary;Button more,modeButton;
 boolean favOnly=false,loading=false,ready=false,autoLocationTried=false;volatile boolean closed=false;int limit=50;volatile int generation=0;Double lat,lon;Set<String> favorites=new HashSet<>();Map<Long,MerchantDb.Row> visible=new HashMap<>();Runnable delayed;LocationManager lm;LocationListener listener;
 int dp(int n){return (int)(getResources().getDisplayMetrics().density*n+.5f);}
 TextView text(String s,int size){TextView v=new TextView(this);v.setText(s);v.setTextSize(size);v.setTextColor(0xff20352d);v.setPadding(dp(8),dp(5),dp(8),dp(5));return v;}
 LinearLayout vertical(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
 Button button(String s,Runnable r){Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setOnClickListener(v->r.run());return b;}
 LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.HORIZONTAL);return l;}
 void equal(LinearLayout l,View v){l.addView(v,new LinearLayout.LayoutParams(0,-2,1));}
 void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
 void adapter(Spinner s,List<String> items){ArrayAdapter<String> a=new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,items);s.setAdapter(a);}
 @Override public void onCreate(Bundle state){
  super.onCreate(state);MapLibre.getInstance(this);getWindow().setStatusBarColor(GREEN);getWindow().setNavigationBarColor(GREEN);
  favorites=new HashSet<>(getPreferences(0).getStringSet("favorites",Collections.emptySet()));
  LinearLayout root=vertical();root.setBackgroundColor(0xfff4f7f5);root.setPadding(dp(8),0,dp(8),0);
  TextView title=text("온통 가맹점 찾기 · 1.0 RC3.2",21);title.setTextColor(GREEN);root.addView(title);status=text("데이터 준비 중",12);root.addView(status);
  query=new EditText(this);query.setSingleLine();query.setHint("상호명 · 도로명 · 초성 검색");root.addView(query);
  LinearLayout filter=row();district=new Spinner(this);category=new Spinner(this);radius=new Spinner(this);
  adapter(district,Arrays.asList("전체 지역","동구","중구","서구","유성구","대덕구","기타"));adapter(category,Arrays.asList("전체 업종"));adapter(radius,Arrays.asList("전체 거리","100m","500m","1km","3km"));
  equal(filter,district);equal(filter,category);equal(filter,radius);root.addView(filter);
  LinearLayout controls=row();equal(controls,button("내 위치",()->locate()));modeButton=button("즐겨찾기",()->{favOnly=!favOnly;modeButton.setText(favOnly?"전체 목록":"즐겨찾기");refresh(true);});equal(controls,modeButton);equal(controls,button("데이터",()->dataMenu()));root.addView(controls);
  root.addView(button("공식 온통대전 앱에서 조회",()->officialAppDialog()));
  mapView=new MapView(this);mapView.onCreate(state);root.addView(mapView,new LinearLayout.LayoutParams(-1,dp(220)));
  LinearLayout mapControls=row();equal(mapControls,button("지도 영역 갱신",()->refresh(true)));equal(mapControls,button("지도 숨기기/보기",()->{mapView.setVisibility(mapView.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE);refresh(true);}));root.addView(mapControls);
  summary=text("등록 목록 검색 · 실시간 결제 보장 아님",12);root.addView(summary);ScrollView sc=new ScrollView(this);list=vertical();sc.addView(list);root.addView(sc,new LinearLayout.LayoutParams(-1,0,1));more=button("더 보기",()->{limit+=50;refresh(false);});more.setVisibility(View.GONE);root.addView(more);setContentView(root);
  mapView.getMapAsync(m->{map=m;m.moveCamera(CameraUpdateFactory.newLatLngZoom(new LatLng(36.35,127.38),12));m.setStyle("https://tiles.openfreemap.org/styles/liberty",style->{
   points=new GeoJsonSource("merchant-points","{\"type\":\"FeatureCollection\",\"features\":[]}",new GeoJsonOptions().withCluster(true).withClusterRadius(45).withClusterMaxZoom(17));
   style.addSource(points);CircleLayer cluster=new CircleLayer("merchant-clusters","merchant-points");cluster.setFilter(Expression.has("point_count"));cluster.setProperties(circleColor(0xff16795f),circleRadius(18f),circleStrokeColor(Color.WHITE),circleStrokeWidth(2f));style.addLayer(cluster);
   SymbolLayer labels=new SymbolLayer("merchant-cluster-count","merchant-points");labels.setFilter(Expression.has("point_count"));labels.setProperties(textField(Expression.toString(Expression.get("point_count"))),textSize(12f),textColor(Color.WHITE));style.addLayer(labels);
   CircleLayer marker=new CircleLayer("merchant-markers","merchant-points");marker.setFilter(Expression.not(Expression.has("point_count")));marker.setProperties(circleColor(GREEN),circleRadius(7f),circleStrokeColor(Color.WHITE),circleStrokeWidth(1.5f));style.addLayer(marker);
   style.addSource(new GeoJsonSource("user-position"));style.addLayer(new CircleLayer("user-marker","user-position").withProperties(circleColor(0xff1976d2),circleRadius(8f),circleStrokeColor(Color.WHITE),circleStrokeWidth(2f)));updateUserMarker();refresh(true);
  });m.addOnCameraIdleListener(()->{if(ready&&mapView.getVisibility()==View.VISIBLE)refresh(true);});m.addOnMapClickListener(p->{List<Feature> found=m.queryRenderedFeatures(m.getProjection().toScreenLocation(p),"merchant-markers","merchant-clusters");if(found.isEmpty())return false;Feature f=found.get(0);if(f.hasProperty("point_count")){m.animateCamera(CameraUpdateFactory.newLatLngZoom(p,m.getCameraPosition().zoom+2));return true;}if(f.hasProperty("id")){MerchantDb.Row r=visible.get(f.getNumberProperty("id").longValue());if(r!=null)detail(r);}return true;});});
  query.setOnEditorActionListener((v,action,event)->{rememberSearch();return false;});query.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int a){}public void onTextChanged(CharSequence s,int st,int b,int c){schedule();}public void afterTextChanged(Editable e){}});
  AdapterView.OnItemSelectedListener selection=new AdapterView.OnItemSelectedListener(){public void onItemSelected(AdapterView<?> p,View v,int pos,long id){schedule();}public void onNothingSelected(AdapterView<?> p){}};
  district.setOnItemSelectedListener(selection);category.setOnItemSelectedListener(selection);radius.setOnItemSelectedListener(selection);handleShare(getIntent());
  work.execute(()->{try{db=new MerchantDb(this);reloadMeta();}catch(Exception e){runOnUiThread(()->{status.setText("DB 초기화 실패");toast(e.toString());});}});
 }
 void reloadMeta(){String date=db.meta("date"),count=db.meta("count"),located=db.meta("located"),mode=db.meta("mode");List<String> cats=db.categories();cats.add(0,"전체 업종");runOnUiThread(()->{if(closed)return;adapter(category,cats);status.setText(("smoke".equals(mode)?"테스트 전용 · 실제 가맹점 아님\n":"")+date+" · 등록 "+count+"건 / 좌표 "+located+"건");ready=true;loading=false;refresh(true);if(!autoLocationTried){autoLocationTried=true;if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED||checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED)locate();checkFeed(false);}if("0".equals(count))toast("데이터 → 가맹점 CSV 가져오기를 선택하세요.");});}
 void schedule(){if(delayed!=null)handler.removeCallbacks(delayed);delayed=()->refresh(true);handler.postDelayed(delayed,250);}
 String selected(Spinner s){return s.getSelectedItemPosition()<=0?"":String.valueOf(s.getSelectedItem());}
 int radiusMeters(){return new int[]{0,100,500,1000,3000}[Math.max(0,radius.getSelectedItemPosition())];}
 void refresh(boolean reset){
  if(!ready||loading||closed)return;if(reset)limit=50;int token=++generation,cap=limit;String q=query.getText().toString(),d=selected(district),c=selected(category);boolean only=favOnly;Set<String> f=new HashSet<>(favorites);Double a=lat,b=lon;int r=radiusMeters();if(r>0&&a==null){radius.setSelection(0);toast("먼저 내 위치를 확인하세요.");return;}
  double[] box=null;if(map!=null&&mapView.getVisibility()==View.VISIBLE){LatLngBounds bound=map.getProjection().getVisibleRegion().latLngBounds;box=new double[]{bound.getLatSouth(),bound.getLatNorth(),bound.getLonWest(),bound.getLonEast()};}
  final double[] bounds=box;String endpoint=searchEndpoint();boolean remote=!only&&!endpoint.isEmpty()&&cap<=500&&(a!=null||r==0);
  if(remote)summary.setText("서버 검색 중…");
  work.execute(()->{if(closed||token!=generation)return;try{
   if(remote){try{RemoteSearch.Reply reply=RemoteSearch.search(endpoint,q,d,c,a,b,r,bounds,cap,db.meta("date"));runOnUiThread(()->{if(!closed&&token==generation){render(reply.results,cap,reply.markers);summary.append(" · 서버 공개자료 "+reply.date);}});return;}catch(Exception ignored){if(closed||token!=generation)return;}}
   List<MerchantDb.Row> results=db.search(q,d,c,only,f,a,b,r,null,cap+1);List<MerchantDb.Row> markers=bounds==null?Collections.emptyList():db.search(q,d,c,only,f,a,b,r,bounds,5001);
   String date=db.meta("date");runOnUiThread(()->{if(!closed&&token==generation){render(results,cap,markers);summary.append((remote?" · 서버 연결 실패 / 로컬 ":only?" · 즐겨찾기 / 로컬 ":endpoint.isEmpty()?" · 서버 미연결 / 로컬 ":" · 로컬 ")+date);}});
  }catch(Exception e){runOnUiThread(()->{if(!closed&&token==generation)summary.setText("검색 오류: "+e.getMessage());});}});
 }
 void render(List<MerchantDb.Row> results,int cap,List<MerchantDb.Row> markers){
  list.removeAllViews();more.setVisibility(results.size()>cap?View.VISIBLE:View.GONE);summary.setText("검색 "+(results.size()>cap?cap+"건 이상":results.size()+"건")+" · 지도 "+Math.min(5000,markers.size())+"건"+(markers.size()>5000?" (확대 필요)":"")+" · 등록 기준");
  if(results.isEmpty())list.addView(text("일치하는 등록 정보가 없습니다. 미등록 또는 결제 불가를 확정하지는 않습니다.",14));
  for(MerchantDb.Row r:results.subList(0,Math.min(cap,results.size()))){LinearLayout card=vertical();card.setPadding(dp(5),dp(4),dp(5),dp(4));card.setBackgroundColor(Color.WHITE);card.addView(text((favorites.contains(r.key)?"★ ":"")+r.name,17));card.addView(text(r.category+" · "+r.address+(Double.isFinite(r.distance)?" · "+Math.round(r.distance)+"m":r.lat==null?" · 좌표 없음":""),12));card.setOnClickListener(v->detail(r));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(5);list.addView(card,p);}
  visible.clear();JSONArray features=new JSONArray();for(MerchantDb.Row r:markers.subList(0,Math.min(5000,markers.size()))){if(r.lat==null||r.lon==null)continue;visible.put(r.id,r);try{features.put(new JSONObject().put("type","Feature").put("geometry",new JSONObject().put("type","Point").put("coordinates",new JSONArray().put(r.lon).put(r.lat))).put("properties",new JSONObject().put("id",r.id)));}catch(JSONException ignored){}}
  if(points!=null)points.setGeoJson("{\"type\":\"FeatureCollection\",\"features\":"+features+"}");
 }
 void detail(MerchantDb.Row r){
  String[] choices={"네이버지도","카카오맵","Google 지도","지도에서 위치 보기"};
  new AlertDialog.Builder(this).setTitle(r.name).setMessage(r.category+"\n"+r.address+"\n등록 목록 기준 · 실시간 결제 가능 여부는 매장 확인\n"+(r.lat==null?"좌표 없음":"좌표 출처: "+r.source)+(Double.isFinite(r.distance)?"\n직선거리 "+Math.round(r.distance)+"m":"")).setPositiveButton("닫기",null).setNeutralButton(favorites.contains(r.key)?"즐겨찾기 해제":"즐겨찾기 추가",(a,b)->{if(!favorites.add(r.key))favorites.remove(r.key);getPreferences(0).edit().putStringSet("favorites",new HashSet<>(favorites)).apply();refresh(false);}).setNegativeButton("지도 / 길찾기",(a,b)->new AlertDialog.Builder(this).setItems(choices,(x,i)->{String q=Uri.encode(r.name+" "+r.address);if(i==3){if(r.lat==null){toast("확인된 좌표가 없습니다.");return;}mapView.setVisibility(View.VISIBLE);if(map!=null)map.animateCamera(CameraUpdateFactory.newLatLngZoom(new LatLng(r.lat,r.lon),17));return;}open(i==0?"https://map.naver.com/p/search/"+q:i==1?"https://map.kakao.com/?q="+q:"https://www.google.com/maps/search/?api=1&query="+q);}).show()).show();
 }
 void officialAppDialog(){new AlertDialog.Builder(this).setTitle("공식 앱에서 확인").setMessage("기존 온통대전 계정으로 공식 앱에서 직접 로그인하고 가맹점을 조회할 수 있습니다. 이 앱은 공식 앱의 로그인 세션이나 비밀번호를 받지 않으며, 공식 앱으로 이동해도 현재 앱의 검색 결과는 자동 갱신되지 않습니다.").setPositiveButton("공식 앱 열기",(d,i)->launchOfficialApp()).setNegativeButton("취소",null).show();}
 void launchOfficialApp(){try{Intent intent=getPackageManager().getLaunchIntentForPackage("kr.co.nmcs.daejeonpay");if(intent==null)throw new ActivityNotFoundException();startActivity(intent);}catch(ActivityNotFoundException|SecurityException e){new AlertDialog.Builder(this).setMessage("공식 온통대전 앱을 찾지 못했습니다. 공식 홈페이지에서 앱 설치 및 이용 방법을 확인하세요.").setPositiveButton("공식 홈페이지",(d,i)->open("https://ontongdaejeoncard.kr/")).setNegativeButton("닫기",null).show();}}
 void open(String url){try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));}catch(Exception e){toast("외부 앱을 열 수 없습니다.");}}
 void locate(){if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED&&checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION},101);return;}lm=(LocationManager)getSystemService(LOCATION_SERVICE);try{if(listener!=null)lm.removeUpdates(listener);listener=new LocationListener(){public void onLocationChanged(Location l){acceptLocation(l);lm.removeUpdates(this);listener=null;}public void onStatusChanged(String p,int s,Bundle b){}public void onProviderEnabled(String p){}public void onProviderDisabled(String p){}};String provider=lm.isProviderEnabled(LocationManager.GPS_PROVIDER)&&checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED?LocationManager.GPS_PROVIDER:LocationManager.NETWORK_PROVIDER;if(!lm.isProviderEnabled(provider)){toast("위치 서비스를 켜세요.");return;}Location last=lm.getLastKnownLocation(provider);if(last!=null&&System.currentTimeMillis()-last.getTime()<120000)acceptLocation(last);lm.requestSingleUpdate(provider,listener,Looper.getMainLooper());toast("현재 위치 확인 중");}catch(Exception e){toast("위치 확인 실패");}}
 void acceptLocation(Location l){lat=l.getLatitude();lon=l.getLongitude();updateUserMarker();if(map!=null)map.animateCamera(CameraUpdateFactory.newLatLngZoom(new LatLng(lat,lon),16));refresh(true);}
 void updateUserMarker(){if(map==null||lat==null)return;map.getStyle(s->{GeoJsonSource src=s.getSourceAs("user-position");if(src!=null)src.setGeoJson("{\"type\":\"Feature\",\"geometry\":{\"type\":\"Point\",\"coordinates\":["+lon+","+lat+"]},\"properties\":{}}");});}
 @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){super.onRequestPermissionsResult(r,p,g);if(r==101){if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED||checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED)locate();else toast("위치 권한 없이도 검색 가능합니다.");}}
 void dataMenu(){if(!ready||loading)return;new AlertDialog.Builder(this).setTitle("가맹점 데이터").setItems(new String[]{"공공데이터 다운로드 페이지","가맹점 CSV 가져오기 / 갱신","데이터 기준일 및 변경 내역","자동 갱신 주소 설정","지금 갱신 확인","최근 검색","서버 검색 주소 설정"},(a,i)->{if(i==6){configureSearch();return;}if(i==3){configureFeed();return;}if(i==4){checkFeed(true);return;}if(i==5){showRecent();return;}if(i==0)open("https://www.data.go.kr/data/15178402/fileData.do");if(i==1)new AlertDialog.Builder(this).setMessage("전체 가맹점 CSV로 목록을 교체합니다. 동일 상호·주소·업종의 좌표와 즐겨찾기는 유지됩니다. 신규/삭제는 파일 간 차이입니다.").setPositiveButton("파일 선택",(x,y)->{Intent t=new Intent(Intent.ACTION_OPEN_DOCUMENT);t.addCategory(Intent.CATEGORY_OPENABLE);t.setType("*/*");startActivityForResult(t,102);}).setNegativeButton("취소",null).show();if(i==2)work.execute(()->{String message="기준일 "+db.meta("date")+"\n등록 "+db.meta("count")+"건\n좌표 "+db.meta("located")+"건\n직전 갱신 추가 "+db.meta("added")+" / 제거 "+db.meta("removed")+"\n가맹점 목록은 영업·결제 가능 여부를 보장하지 않습니다.\n지도 © OpenStreetMap contributors · OpenFreeMap";runOnUiThread(()->{if(!closed)new AlertDialog.Builder(this).setTitle("데이터 정보").setMessage(message).setPositiveButton("닫기",null).show();});});}).show();}
 @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request!=102||result!=RESULT_OK||data==null||data.getData()==null)return;Uri uri=data.getData();String filename="";try(Cursor c=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())filename=c.getString(0);}catch(Exception ignored){}Matcher m=Pattern.compile("(20\\d{2})(\\d{2})(\\d{2})").matcher(filename);String date=m.find()?m.group(1)+"-"+m.group(2)+"-"+m.group(3):"기준일 미확인";loading=true;generation++;status.setText("CSV 검증 및 갱신 중…");work.execute(()->{try(InputStream input=getContentResolver().openInputStream(uri)){MerchantDb.ImportResult x=db.importCsv(input,date);reloadMeta();runOnUiThread(()->toast("갱신 완료: "+x.count+"건, 추가 "+x.added+" / 제거 "+x.removed));}catch(Exception e){reloadMeta();runOnUiThread(()->toast("갱신 실패 · 기존 목록 유지: "+e.getMessage()));}});}
 void handleShare(Intent i){if(i==null||!Intent.ACTION_SEND.equals(i.getAction()))return;CharSequence s=i.getCharSequenceExtra(Intent.EXTRA_TEXT);if(s==null)return;for(String line:s.toString().split("\\r?\\n")){line=line.trim();if(!line.isEmpty()&&!line.startsWith("http")&&!line.startsWith("[")){query.setText(line);rememberSearch();return;}}toast("링크만 공유되었습니다. 상호명을 입력하세요.");}
 void rememberSearch(){String s=query.getText().toString().trim();if(s.isEmpty()||s.length()>200)return;JSONArray old;try{old=new JSONArray(getPreferences(0).getString("recent","[]"));}catch(Exception e){old=new JSONArray();}JSONArray next=new JSONArray().put(s);for(int i=0;i<old.length()&&next.length()<12;i++){String t=old.optString(i);if(!s.equals(t)&&!t.isEmpty())next.put(t);}getPreferences(0).edit().putString("recent",next.toString()).apply();}
 void showRecent(){try{JSONArray x=new JSONArray(getPreferences(0).getString("recent","[]"));String[] items=new String[x.length()];for(int i=0;i<items.length;i++)items[i]=x.getString(i);if(items.length==0){toast("최근 검색이 없습니다.");return;}new AlertDialog.Builder(this).setTitle("최근 검색").setItems(items,(d,i)->query.setText(items[i])).setNeutralButton("기록 삭제",(d,i)->getPreferences(0).edit().remove("recent").apply()).setNegativeButton("닫기",null).show();}catch(Exception ignored){}}
 String searchEndpoint(){return getPreferences(0).getString("searchEndpoint",BuildConfig.DEFAULT_SEARCH_ENDPOINT);}
 void configureSearch(){EditText field=new EditText(this);field.setSingleLine();field.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);field.setText(searchEndpoint());new AlertDialog.Builder(this).setTitle("서버 우선 검색 설정").setMessage("신뢰하는 HTTPS /v1/search 주소를 설정하면 상호 검색어, 지도 영역 및 위치 권한으로 얻은 현재 좌표가 그 서버로 전달됩니다. 이 서버는 공식 온통대전 실시간 API가 아닙니다. 연결 실패 시 기기 DB로 검색합니다. 승인된 검색 서버 주소가 빌드에 설정되면 처음 실행부터 적용됩니다. 미연결 상태에서는 내장 데이터만 조회합니다. 주소를 비우면 로컬 검색을 사용합니다. 즐겨찾기는 로컬에서만 처리합니다.").setView(field).setPositiveButton("저장",(d,i)->{String value=field.getText().toString().trim();try{if(!value.isEmpty()){java.net.URL u=UpdateFeed.secure(value);if(u.getQuery()!=null||!u.getPath().endsWith("/v1/search"))throw new IOException("HTTPS /v1/search 주소 필요");}getPreferences(0).edit().putString("searchEndpoint",value).apply();refresh(true);}catch(Exception e){toast(e.getMessage());}}).setNeutralButton("기본 주소 복원",(d,i)->{getPreferences(0).edit().remove("searchEndpoint").apply();refresh(true);}).setNegativeButton("취소",null).show();}
 void configureFeed(){EditText field=new EditText(this);field.setSingleLine();field.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);field.setText(getPreferences(0).getString("feed",""));new AlertDialog.Builder(this).setTitle("자동 갱신 주소 (선택)").setMessage("신뢰하는 HTTPS 매니페스트 주소를 입력하면 앱 실행 시 하루 1회 갱신 확인합니다. 기본 서버는 제공하지 않습니다. 주소를 지우면 비활성화됩니다.").setView(field).setPositiveButton("저장",(d,i)->{String value=field.getText().toString().trim();try{if(!value.isEmpty())UpdateFeed.secure(value);getPreferences(0).edit().putString("feed",value).remove("feedLast").apply();if(!value.isEmpty())checkFeed(true);}catch(Exception e){toast(e.getMessage());}}).setNegativeButton("취소",null).show();}
 void checkFeed(boolean manual){if(!ready||loading||closed)return;String url=getPreferences(0).getString("feed","");if(url.isEmpty()){if(manual)toast("자동 갱신 주소를 먼저 설정하세요.");return;}long now=System.currentTimeMillis();if(!manual&&now-getPreferences(0).getLong("feedLast",0)<86400000)return;getPreferences(0).edit().putLong("feedLast",now).apply();loading=true;generation++;status.setText("데이터 갱신 확인 중…");work.execute(()->{try{MerchantDb.ImportResult r=UpdateFeed.check(db,url);reloadMeta();if(manual||r!=null)runOnUiThread(()->toast(r==null?"최신 데이터입니다":"갱신 완료: "+r.count+"건 · 추가 "+r.added+" / 제거 "+r.removed));}catch(Exception e){reloadMeta();if(manual)runOnUiThread(()->toast("갱신 실패 · 기존 데이터 유지: "+e.getMessage()));}});}
 @Override protected void onNewIntent(Intent i){super.onNewIntent(i);setIntent(i);handleShare(i);}
 @Override protected void onStart(){super.onStart();mapView.onStart();}
 @Override protected void onResume(){super.onResume();mapView.onResume();}
 @Override protected void onPause(){mapView.onPause();super.onPause();}
 @Override protected void onStop(){if(lm!=null&&listener!=null){lm.removeUpdates(listener);listener=null;}mapView.onStop();super.onStop();}
 @Override public void onLowMemory(){super.onLowMemory();mapView.onLowMemory();}
 @Override protected void onSaveInstanceState(Bundle state){super.onSaveInstanceState(state);mapView.onSaveInstanceState(state);}
 @Override protected void onDestroy(){closed=true;handler.removeCallbacksAndMessages(null);if(lm!=null&&listener!=null)lm.removeUpdates(listener);work.execute(()->{if(db!=null)db.db.close();});work.shutdown();mapView.onDestroy();super.onDestroy();}
}
