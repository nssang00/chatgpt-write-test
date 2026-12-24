package com.rydolabs.merchantlookup;

import android.app.Activity;
import android.os.Bundle;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.View;
import android.widget.*;
import android.text.InputType;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

public class MainActivity extends Activity {
    private static final String HOST = "https://appapi.nmcs.co.kr/";
    private static final String[] PATHS = {
        "appApi/searchMerchantList.do", "appApi/distanceMerchantList.do",
        "appApi/merchantList.do", "appApi/merchantDtl.do",
        "appApi/merchantBizCateList.do", "appApi/eventMerchantList.do",
        "appApi/store/goodMerchantList.do", "appApi/store/goodMerchantRegionList.do"
    };
    private static final String[] LABELS = {
        "가맹점 검색", "거리 기반 가맹점", "가맹점 목록", "가맹점 상세",
        "업종 분류", "이벤트 가맹점", "착한가격업소", "착한가격업소 지역"
    };
    private Spinner selector;
    private EditText fields;
    private CheckBox permission;
    private TextView endpoint, status, result;
    private Button query;
    private volatile boolean closed;
    private static final int INK=Color.rgb(24,45,41), GREEN=Color.rgb(0,102,82);
    private int dp(float n){return (int)(n*getResources().getDisplayMetrics().density+.5f);}
    private TextView text(String value, int size, int color) {
        TextView t=new TextView(this); t.setText(value); t.setTextSize(size); t.setTextColor(color);
        t.setPadding(0,dp(6),0,dp(6)); return t;
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView sc=new ScrollView(this);
        LinearLayout layout=new LinearLayout(this);layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(20),dp(24),dp(20),dp(24));layout.setBackgroundColor(Color.rgb(245,249,247));
        sc.addView(layout);setContentView(sc);
        TextView title=text("대전 가맹점 조회",28,INK); title.setTypeface(null,Typeface.BOLD);layout.addView(title);
        layout.addView(text("비공식 API 테스트 클라이언트 · 읽기 전용",14,GREEN));
        layout.addView(text("조회 유형",16,INK));
        selector=new Spinner(this);ArrayAdapter<String> a=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,LABELS);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);selector.setAdapter(a);layout.addView(selector);
        endpoint=text(HOST+PATHS[0],12,GREEN);layout.addView(endpoint);
        selector.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> p,View v,int i,long id){endpoint.setText(HOST+PATHS[i]);}
            public void onNothingSelected(AdapterView<?> p){}
        });
        layout.addView(text("승인된 요청 필드 (JSON 객체)",16,INK));
        layout.addView(text("정상적으로 발급받은 인증·암호화 외부 연동 규격에 맞는 최종 전송용 필드만 입력하세요. 키 생성, 로그인 또는 암호화 프로토콜의 재현 기능은 제공하지 않습니다.",13,INK));
        fields=new EditText(this);fields.setHint("예: {\"공식_필드명\":\"값\"}");
        fields.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        fields.setMinLines(4);fields.setGravity(android.view.Gravity.TOP);fields.setSaveEnabled(false);
        if(android.os.Build.VERSION.SDK_INT>=26)fields.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        layout.addView(fields);
        permission=new CheckBox(this);permission.setText("서비스의 허가를 받은 요청입니다.");permission.setSaveEnabled(false);layout.addView(permission);
        query=new Button(this);query.setText("API 조회");layout.addView(query);
        status=text("대기 중",14,GREEN);layout.addView(status);
        result=text("",15,INK);result.setTextIsSelectable(true);result.setSaveEnabled(false);layout.addView(result);
        Button clear=new Button(this);clear.setText("입력값 및 결과 지우기");layout.addView(clear);
        clear.setOnClickListener(v->{fields.setText("");permission.setChecked(false);result.setText("");status.setText("대기 중");});
        query.setOnClickListener(v->startQuery());
    }
    private void startQuery(){
        if(!permission.isChecked()){status.setText("허가받은 요청인지 확인해 주세요.");return;}
        final String path=PATHS[selector.getSelectedItemPosition()];
        final String form;
        try{
            JSONObject obj=new JSONObject(fields.getText().toString());
            if(obj.length()==0)throw new IllegalArgumentException("빈 요청은 전송하지 않습니다.");
            StringBuilder b=new StringBuilder();
            Iterator<String> keys=obj.keys();
            while(keys.hasNext()){
                String k=keys.next();Object value=obj.get(k);
                if(!(value instanceof String))throw new IllegalArgumentException("모든 필드 값은 문자열이어야 합니다.");
                if(b.length()>0)b.append('&');
                b.append(URLEncoder.encode(k,"UTF-8")).append('=').append(URLEncoder.encode((String)value,"UTF-8"));
            }
            form=b.toString();
            if(form.length()>16384)throw new IllegalArgumentException("요청이 너무 깁니다.");
        }catch(Exception e){status.setText("유효한 문자열 값의 JSON 객체를 입력하세요.");return;}
        query.setEnabled(false);status.setText("요청 중…");result.setText("");
        new Thread(()->{
            HttpURLConnection conn=null;
            try{
                conn=(HttpURLConnection)new URL(HOST+path).openConnection();
                conn.setInstanceFollowRedirects(false);conn.setRequestMethod("POST");
                conn.setConnectTimeout(12000);conn.setReadTimeout(15000);conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type","application/x-www-form-urlencoded; charset=UTF-8");
                conn.setRequestProperty("Accept","application/json");
                byte[] payload=form.getBytes(StandardCharsets.UTF_8);
                conn.setFixedLengthStreamingMode(payload.length);
                try(OutputStream out=conn.getOutputStream()){out.write(payload);}
                int code=conn.getResponseCode();
                if(code<200||code>=300){show("HTTP "+code+" · 조회 실패","인증이나 요청 형식이 거부되었을 수 있습니다. 서버의 공식 연동 규격을 확인하세요.");return;}
                String body;
                try(InputStream in=conn.getInputStream()){
                    ByteArrayOutputStream buf=new ByteArrayOutputStream();byte[] chunk=new byte[4096];int n;
                    while((n=in.read(chunk))!=-1){if(buf.size()+n>1024*1024)throw new IOException("response too large");buf.write(chunk,0,n);}
                    body=new String(buf.toByteArray(),StandardCharsets.UTF_8);
                }
                String rendered=renderMerchants(body);
                show("HTTP "+code+" · 응답 수신",rendered);
            }catch(Exception ex){show("조회 실패","네트워크 또는 응답 형식을 확인하세요.");}
            finally{if(conn!=null)conn.disconnect();}
        }).start();
    }
    private static String renderMerchants(String body) {
        try {
            Object json=new JSONTokener(body).nextValue();
            ArrayList<JSONObject> rows=new ArrayList<>();collect(json,rows,0);
            if(rows.isEmpty())return "응답에 가맹점 항목이 확인되지 않았습니다. 인증 및 응답 형식을 확인하세요.";
            StringBuilder text=new StringBuilder();
            for(JSONObject row:rows){
                String name=row.optString("merchantNm","이름 없음"), addr=row.optString("merchantAddr","");
                text.append(name).append("\n");
                if(!addr.isEmpty())text.append(addr).append("\n");
                for(String key:new String[]{"merchantBizNm","merchantPhoneNo","merchantBizHour","merchantLat","merchantLng"}){
                    String val=row.optString(key,"");if(!val.isEmpty())text.append(key).append(": ").append(val).append("\n");
                }
                text.append("\n");
            }return text.toString();
        }catch(Exception ex){return "JSON 응답이 아니거나 해석할 수 없습니다.";}
    }
    private static void collect(Object node,ArrayList<JSONObject> rows,int depth){
        if(depth>15||rows.size()>=200)return;
        if(node instanceof JSONObject){
            JSONObject o=(JSONObject)node;
            if(o.has("merchantNm")||o.has("merchantAddr")){rows.add(o);return;}
            Iterator<String> keys=o.keys();while(keys.hasNext())collect(o.opt(keys.next()),rows,depth+1);
        }else if(node instanceof JSONArray){
            JSONArray a=(JSONArray)node;for(int i=0;i<a.length()&&rows.size()<200;i++)collect(a.opt(i),rows,depth+1);
        }
    }
    private void show(String message,String body){
        runOnUiThread(()->{if(!closed){query.setEnabled(true);status.setText(message);result.setText(body);}});
    }
    @Override public void onDestroy(){closed=true;super.onDestroy();}
}
