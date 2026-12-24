package com.rydolabs.merchantlookup;

import android.Manifest;
import android.app.*;
import android.os.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import android.text.InputType;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

public class MainActivity extends Activity {
    private static final String HOST="https://appapi.nmcs.co.kr/";
    private static final String[] PATH={"appApi/searchMerchantList.do","appApi/distanceMerchantList.do","appApi/eventMerchantList.do"};
    private static final String[] MODES={"전체 가맹점","내 주변","혜택 가맹점"};
    private static final int NAVY=Color.rgb(23,45,65), BLUE=Color.rgb(36,93,161), INK=Color.rgb(27,40,53), MUTED=Color.rgb(93,109,123), BG=Color.rgb(242,246,250);
    private final ArrayList<Merchant> csvRows=new ArrayList<>();
    private final String[] requestFields={"","",""};
    private final ArrayList<Merchant> displayed=new ArrayList<>();
    private LinearLayout root,tabs,results;
    private EditText search;
    private Spinner category;
    private TextView status,source,description;
    private Button run,more;
    private int mode=0, limit=60, serial=0;
    private boolean online=false,busy=false,closed=false,categoryUpdating=false;
    private Location location;
    private LocationManager manager;
    private LocationListener listener;
    private final Handler handler=new Handler();
    private static class Merchant {
        String name,addr,category,phone,id;
        double lat,lng,distance=Double.NaN;
        Merchant(String n,String a,String c,String p,String i,double la,double ln){name=n;addr=a;category=c;phone=p;id=i;lat=la;lng=ln;}
        boolean hasCoords(){return !Double.isNaN(lat)&&!Double.isNaN(lng)&&Math.abs(lat)<=90&&Math.abs(lng)<=180;}
    }
    private int dp(int x){return Math.round(x*getResources().getDisplayMetrics().density);}
    private TextView label(String s,int size,int color,boolean bold){TextView v=new TextView(this);v.setText(s);v.setTextSize(size);v.setTextColor(color);if(bold)v.setTypeface(null,Typeface.BOLD);return v;}
    private GradientDrawable shape(int c,int r){GradientDrawable g=new GradientDrawable();g.setColor(c);g.setCornerRadius(dp(r));return g;}
    private LinearLayout col(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private void pad(View v,int a,int b,int c,int d){v.setPadding(dp(a),dp(b),dp(c),dp(d));}
    private void addGap(LinearLayout l,int n){View v=new View(this);l.addView(v,new LinearLayout.LayoutParams(1,dp(n)));}
    private Button button(String s){Button b=new Button(this);b.setText(s);b.setAllCaps(false);return b;}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);getWindow().setStatusBarColor(NAVY);getWindow().setNavigationBarColor(NAVY);
        ScrollView sc=new ScrollView(this);root=col();root.setBackgroundColor(BG);sc.addView(root);setContentView(sc);
        LinearLayout header=col();header.setBackgroundColor(NAVY);pad(header,20,22,20,20);root.addView(header);
        LinearLayout line=new LinearLayout(this);line.setGravity(Gravity.CENTER_VERTICAL);
        TextView title=label("대전 가맹점",27,Color.WHITE,true);line.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        Button settings=button("연결 설정");settings.setTextColor(Color.WHITE);settings.setBackground(shape(BLUE,12));line.addView(settings);header.addView(line);
        source=label("CSV 미연결",13,Color.rgb(184,208,231),false);header.addView(source);addGap(header,14);
        tabs=new LinearLayout(this);header.addView(tabs);settings.setOnClickListener(v->configure());
        LinearLayout controls=col();pad(controls,18,18,18,12);root.addView(controls);
        description=label("",14,MUTED,false);controls.addView(description);addGap(controls,10);
        LinearLayout searchLine=new LinearLayout(this);searchLine.setGravity(Gravity.CENTER_VERTICAL);
        search=new EditText(this);search.setSingleLine(true);search.setHint("상호명 또는 주소");search.setTextSize(16);search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);searchLine.addView(search,new LinearLayout.LayoutParams(0,-2,1));
        run=button("검색");run.setTextColor(Color.WHITE);run.setBackground(shape(BLUE,10));searchLine.addView(run,new LinearLayout.LayoutParams(dp(78),dp(48)));controls.addView(searchLine);
        addGap(controls,8);category=new Spinner(this);controls.addView(category);setCategories(Collections.emptyList());
        category.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onItemSelected(AdapterView<?> p,View v,int i,long id){if(!categoryUpdating&&!busy)filterCurrent();}public void onNothingSelected(AdapterView<?> p){}});
        addGap(controls,12);status=label("",14,INK,true);controls.addView(status);
        results=col();pad(results,16,0,16,12);root.addView(results);
        more=button("더 보기");LinearLayout.LayoutParams mp=new LinearLayout.LayoutParams(-1,dp(50));mp.setMargins(dp(16),0,dp(16),dp(16));root.addView(more,mp);more.setOnClickListener(v->{limit+=60;render();});more.setVisibility(View.GONE);
        run.setOnClickListener(v->find());search.setOnEditorActionListener((v,a,e)->{find();return true;});
        setMode(0);
        String saved=getPreferences(0).getString("csvUri",null);
        if(saved!=null)loadCsv(Uri.parse(saved));
    }
    private void setMode(int m){mode=m;serial++;if(listener!=null&&manager!=null){manager.removeUpdates(listener);listener=null;}handler.removeCallbacksAndMessages(null);busy=false;run.setEnabled(true);apiRows.clear();tabs.removeAllViews();
        for(int i=0;i<MODES.length;i++){final int j=i;TextView b=label(MODES[i],14,Color.WHITE,true);b.setGravity(Gravity.CENTER);pad(b,6,12,6,12);
            b.setBackground(shape(i==mode?BLUE:Color.rgb(44,64,84),10));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);p.setMargins(dp(3),0,dp(3),0);tabs.addView(b,p);b.setOnClickListener(v->setMode(j));}
        description.setText(m==0?"대전 지역 가맹점을 상호명·주소·업종으로 검색합니다.":m==1?"위치 정보와 좌표가 있는 조회 결과를 가까운 순으로 표시합니다.":"혜택 가맹점은 이벤트 조회 API 응답이 필요합니다.");
        if(online){setCategories(Collections.emptyList());}else{TreeSet<String> cats=new TreeSet<>();for(Merchant item:csvRows)if(!item.category.isEmpty())cats.add(item.category);setCategories(new ArrayList<>(cats));}limit=60;displayed.clear();results.removeAllViews();more.setVisibility(View.GONE);status.setText(m==0?"검색어를 입력하세요.":"검색 버튼으로 조회하세요.");updateSource();
        if(m==0&&!online&&!csvRows.isEmpty())filterCurrent();
    }
    private void updateSource(){source.setText(online?"승인된 API 연결 모드":csvRows.isEmpty()?"CSV 미연결 · 연결 설정에서 선택":"CSV 오프라인 · "+csvRows.size()+"개 항목");}
    private void setCategories(List<String> items){categoryUpdating=true;String previous=category.getSelectedItem()==null?"전체 업종":category.getSelectedItem().toString();ArrayList<String> data=new ArrayList<>();data.add("전체 업종");data.addAll(items);ArrayAdapter<String>a=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,data);a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);category.setAdapter(a);int i=data.indexOf(previous);category.setSelection(Math.max(0,i));categoryUpdating=false;}
    private void configure(){
        LinearLayout form=col();pad(form,20,6,20,8);
        TextView msg=label("CSV는 기기에만 저장합니다. API는 이용 권한과 공식 규격에 맞는 최종 전송 필드를 확보한 경우에만 사용하세요.",14,MUTED,false);form.addView(msg);
        Button csv=button("가맹점 CSV 파일 선택");form.addView(csv);
        CheckBox use=new CheckBox(this);use.setText("승인된 API 사용");use.setChecked(online);form.addView(use);
        form.addView(label("현재 조회 유형: "+MODES[mode],14,INK,true));
        form.addView(label(HOST+PATH[mode],12,MUTED,false));
        EditText json=new EditText(this);json.setMinLines(3);json.setHint("최종 전송용 JSON 필드");json.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);json.setText(requestFields[mode]);json.setSaveEnabled(false);
        if(Build.VERSION.SDK_INT>=26)json.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);form.addView(json);
        form.addView(label("입력값은 앱 실행 중에만 유지됩니다. 암호화 및 로그인 절차를 자동 재현하지 않습니다. 검색어와 업종은 수신 결과에 적용됩니다. 위치는 기기에서 거리 정렬에만 사용됩니다.",12,MUTED,false));
        ScrollView sc=new ScrollView(this);sc.addView(form);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("데이터 연결").setView(sc).setPositiveButton("적용",(d,w)->{online=use.isChecked();requestFields[mode]=json.getText().toString();setMode(mode);}).setNegativeButton("취소",null).create();
        csv.setOnClickListener(v->{dialog.dismiss();Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");i.addCategory(Intent.CATEGORY_OPENABLE);i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);startActivityForResult(i,22);});
        dialog.show();
    }
    @Override protected void onActivityResult(int request,int resultCode,Intent data){super.onActivityResult(request,resultCode,data);if(request==22&&resultCode==RESULT_OK&&data!=null){Uri uri=data.getData();if(uri==null)return;try{getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);getPreferences(0).edit().putString("csvUri",uri.toString()).apply();}catch(Exception ignored){}online=false;loadCsv(uri);}}
    private void loadCsv(Uri uri){final int seq=++serial;busy=true;run.setEnabled(false);status.setText("CSV 불러오는 중…");
        new Thread(()->{try{
            ArrayList<Merchant> rows=new ArrayList<>();TreeSet<String> cats=new TreeSet<>();
            try(BufferedReader reader=new BufferedReader(new InputStreamReader(getContentResolver().openInputStream(uri),StandardCharsets.UTF_8))){
                String header=reader.readLine();if(header==null)throw new IOException();List<String> h=csvLine(header.replace("\uFEFF",""));
                int ni=h.indexOf("가맹점명"),ai=h.indexOf("주소"),ci=h.indexOf("업종명");if(ni<0||ai<0||ci<0)throw new IOException();
                String line;while((line=reader.readLine())!=null&&rows.size()<200000){List<String> cols=csvLine(line);if(cols.size()<=Math.max(ni,Math.max(ai,ci)))continue;String name=cols.get(ni),addr=cols.get(ai),cat=cols.get(ci);if(name.isEmpty())continue;rows.add(new Merchant(name,addr,cat,"","",Double.NaN,Double.NaN));if(!cat.isEmpty())cats.add(cat);}
            }
            runOnUiThread(()->{if(closed||seq!=serial)return;csvRows.clear();csvRows.addAll(rows);busy=false;run.setEnabled(true);setCategories(new ArrayList<>(cats));updateSource();filterCurrent();});
        }catch(Exception ex){runOnUiThread(()->{if(closed||seq!=serial)return;busy=false;run.setEnabled(true);status.setText("CSV를 읽지 못했습니다. UTF-8 가맹점명, 주소, 업종명 열을 확인하세요.");});}}).start();
    }
    private static List<String> csvLine(String s){ArrayList<String> out=new ArrayList<>();StringBuilder b=new StringBuilder();boolean quote=false;for(int i=0;i<s.length();i++){char c=s.charAt(i);if(c=='"'){if(quote&&i+1<s.length()&&s.charAt(i+1)=='"'){b.append('"');i++;}else quote=!quote;}else if(c==','&&!quote){out.add(b.toString());b.setLength(0);}else b.append(c);}out.add(b.toString());return out;}
    private void find(){
        if(busy)return;
        if(!online){if(mode!=0){status.setText("CSV에는 좌표·혜택 정보가 없습니다. 승인된 API 연결이 필요합니다.");displayed.clear();renderRows();return;}filterCurrent();return;}
        if(requestFields[mode].trim().isEmpty()){status.setText("연결 설정에서 승인된 요청 필드를 입력하세요.");return;}
        if(mode==1&&location==null){locate();return;}fetch();
    }
    private void locate(){
        if(checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)!=PackageManager.PERMISSION_GRANTED&&checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION},31);return;}
        try{
            manager=(LocationManager)getSystemService(LOCATION_SERVICE);
            Location best=null;for(String provider:manager.getProviders(true)){Location l=manager.getLastKnownLocation(provider);if(l!=null&&(best==null||l.getTime()>best.getTime())) best=l;}
            if(best!=null&&System.currentTimeMillis()-best.getTime()<120000){location=best;fetch();return;}
            String provider=manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)?LocationManager.NETWORK_PROVIDER:LocationManager.GPS_PROVIDER;status.setText("현재 위치 확인 중…");busy=true;run.setEnabled(false);
            final int seq=serial;listener=new LocationListener(){public void onLocationChanged(Location l){if(closed||seq!=serial)return;manager.removeUpdates(this);listener=null;location=l;busy=false;run.setEnabled(true);fetch();}public void onProviderEnabled(String p){}public void onProviderDisabled(String p){}public void onStatusChanged(String p,int s,Bundle b){}};
            manager.requestSingleUpdate(provider,listener,getMainLooper());
            handler.postDelayed(()->{if(listener!=null){manager.removeUpdates(listener);listener=null;if(seq==serial){busy=false;run.setEnabled(true);status.setText("현재 위치를 확인하지 못했습니다.");}}},15000);
        }catch(Exception e){busy=false;run.setEnabled(true);status.setText("위치 서비스를 확인하세요.");}
    }
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){super.onRequestPermissionsResult(r,p,g);if(r==31&&mode==1){for(int v:g)if(v==PackageManager.PERMISSION_GRANTED){locate();return;}status.setText("주변 조회에 위치 권한이 필요합니다.");}}
    private String currentCategory(){return category.getSelectedItem()==null?"전체 업종":category.getSelectedItem().toString();}
    private final ArrayList<Merchant> apiRows=new ArrayList<>();
    private void filterCurrent(){
        if(!online&&mode!=0)return;
        List<Merchant> data=online?apiRows:csvRows;String q=search.getText().toString().trim().toLowerCase(Locale.ROOT),cat=currentCategory();displayed.clear();
        for(Merchant m:data){if(!cat.equals("전체 업종")&&!cat.equals(m.category))continue;if(!q.isEmpty()&&!((m.name+" "+m.addr).toLowerCase(Locale.ROOT).contains(q)))continue;displayed.add(m);}
        if(mode==1){if(location==null){displayed.clear();status.setText("현재 위치를 먼저 확인하세요.");renderRows();return;}Iterator<Merchant> it=displayed.iterator();while(it.hasNext()){Merchant m=it.next();if(!m.hasCoords()){it.remove();continue;}float[] dis=new float[1];Location.distanceBetween(location.getLatitude(),location.getLongitude(),m.lat,m.lng,dis);m.distance=dis[0];}Collections.sort(displayed,(a,b)->Double.compare(a.distance,b.distance));}
        limit=60;render();
    }
    private void fetch(){final int requestedMode=mode,seq=++serial;final String form;
        try{JSONObject obj=new JSONObject(requestFields[mode]);if(obj.length()==0)throw new IOException();StringBuilder out=new StringBuilder();Iterator<String> keys=obj.keys();while(keys.hasNext()){String k=keys.next();Object value=obj.get(k);if(!(value instanceof String))throw new IOException();if(out.length()>0)out.append('&');out.append(URLEncoder.encode(k,"UTF-8")).append('=').append(URLEncoder.encode((String)value,"UTF-8"));}form=out.toString();if(form.length()>16384)throw new IOException();}
        catch(Exception e){status.setText("연결 설정의 JSON 요청 필드를 확인하세요.");return;}
        busy=true;run.setEnabled(false);status.setText("API 조회 중…");apiRows.clear();displayed.clear();renderRows();
        new Thread(()->{HttpURLConnection conn=null;try{
            conn=(HttpURLConnection)new URL(HOST+PATH[requestedMode]).openConnection();conn.setInstanceFollowRedirects(false);conn.setRequestMethod("POST");conn.setConnectTimeout(12000);conn.setReadTimeout(15000);conn.setDoOutput(true);conn.setRequestProperty("Content-Type","application/x-www-form-urlencoded; charset=UTF-8");conn.setRequestProperty("Accept","application/json");
            byte[] bytes=form.getBytes(StandardCharsets.UTF_8);conn.setFixedLengthStreamingMode(bytes.length);try(OutputStream out=conn.getOutputStream()){out.write(bytes);}int code=conn.getResponseCode();if(code<200||code>=300)throw new IOException("HTTP "+code);
            ByteArrayOutputStream buf=new ByteArrayOutputStream();try(InputStream in=conn.getInputStream()){byte[] chunk=new byte[4096];int n;while((n=in.read(chunk))!=-1){if(buf.size()+n>4*1024*1024)throw new IOException();buf.write(chunk,0,n);}}
            ArrayList<Merchant> fetched=new ArrayList<>();collect(new JSONTokener(new String(buf.toByteArray(),StandardCharsets.UTF_8)).nextValue(),fetched,0);
            runOnUiThread(()->{if(closed||seq!=serial)return;busy=false;run.setEnabled(true);apiRows.clear();apiRows.addAll(fetched);TreeSet<String> cats=new TreeSet<>();for(Merchant m:fetched)if(!m.category.isEmpty())cats.add(m.category);setCategories(new ArrayList<>(cats));filterCurrent();if(fetched.isEmpty())status.setText("응답에서 가맹점을 확인하지 못했습니다. 공식 인증·요청 규격을 확인하세요.");else if(mode==1&&displayed.isEmpty())status.setText("좌표가 있는 가맹점 결과가 없습니다.");});
        }catch(Exception ex){runOnUiThread(()->{if(closed||seq!=serial)return;busy=false;run.setEnabled(true);status.setText("API 조회 실패 · 인증, 요청 규격 또는 네트워크를 확인하세요.");});}finally{if(conn!=null)conn.disconnect();}}).start();
    }
    private static void collect(Object node,List<Merchant> rows,int depth){if(depth>15||rows.size()>=5000)return;if(node instanceof JSONObject){JSONObject o=(JSONObject)node;if(o.has("merchantNm")||o.has("merchantAddr")){rows.add(new Merchant(o.optString("merchantNm","이름 없음"),o.optString("merchantAddr",""),o.optString("merchantBizNm",""),o.optString("merchantPhoneNo",""),o.optString("merchantNo",""),o.optDouble("merchantLat",Double.NaN),o.optDouble("merchantLng",Double.NaN)));return;}Iterator<String> keys=o.keys();while(keys.hasNext())collect(o.opt(keys.next()),rows,depth+1);}else if(node instanceof JSONArray){JSONArray a=(JSONArray)node;for(int i=0;i<a.length();i++)collect(a.opt(i),rows,depth+1);}}
    private void render(){status.setText(displayed.size()+"개 가맹점"+(online?" · API 응답":" · CSV 등록 목록"));renderRows();}
    private void renderRows(){results.removeAllViews();int n=Math.min(limit,displayed.size());for(int i=0;i<n;i++){Merchant m=displayed.get(i);LinearLayout card=col();card.setBackground(shape(Color.WHITE,14));pad(card,16,14,16,14);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(10);results.addView(card,lp);card.addView(label(m.name,19,INK,true));if(!m.category.isEmpty())card.addView(label(m.category,13,BLUE,true));card.addView(label(m.addr,14,MUTED,false));if(mode==1&&!Double.isNaN(m.distance))card.addView(label(String.format(Locale.KOREA,"%.1f km",m.distance/1000),13,BLUE,true));card.setOnClickListener(v->detail(m));}more.setVisibility(n<displayed.size()?View.VISIBLE:View.GONE);}
    private void detail(Merchant m){AlertDialog.Builder d=new AlertDialog.Builder(this).setTitle(m.name).setMessage(m.addr+"\n"+m.category+(m.phone.isEmpty()?"":"\n"+m.phone)).setNegativeButton("닫기",null);if(!m.addr.isEmpty())d.setPositiveButton("지도에서 찾기",(a,b)->{try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("geo:0,0?q="+Uri.encode(m.addr+" "+m.name))));}catch(Exception e){Toast.makeText(this,"지도 앱이 없습니다.",Toast.LENGTH_SHORT).show();}});d.show();}
    @Override public void onDestroy(){closed=true;if(listener!=null&&manager!=null)manager.removeUpdates(listener);handler.removeCallbacksAndMessages(null);super.onDestroy();}
}
