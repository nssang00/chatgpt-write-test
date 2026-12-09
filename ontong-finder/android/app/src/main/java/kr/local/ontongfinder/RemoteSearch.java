package kr.local.ontongfinder;
import org.json.*;
import java.io.*;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;

final class RemoteSearch {
 static class Reply {String date;List<MerchantDb.Row> results,markers;}
 static Reply search(String endpoint,String q,String district,String category,Double lat,Double lon,int radius,double[] bounds,int limit,String localDate)throws Exception{
  URL url=UpdateFeed.secure(endpoint);
  if(url.getQuery()!=null||!url.getPath().endsWith("/v1/search"))throw new IOException("검색 API 주소 확인");
  JSONObject request=new JSONObject().put("schema",1).put("q",q).put("district",district).put("category",category).put("radius",radius).put("limit",limit);
  if(lat!=null&&lon!=null)request.put("location",new JSONArray().put(lat).put(lon));
  if(bounds!=null){JSONArray b=new JSONArray();for(double x:bounds)b.put(x);request.put("bounds",b);}
  byte[] bytes=request.toString().getBytes(StandardCharsets.UTF_8);
  HttpsURLConnection conn=(HttpsURLConnection)url.openConnection();
  conn.setConnectTimeout(3500);conn.setReadTimeout(5000);conn.setInstanceFollowRedirects(false);conn.setRequestMethod("POST");conn.setDoOutput(true);conn.setRequestProperty("Content-Type","application/json");conn.setRequestProperty("Accept","application/json");conn.setFixedLengthStreamingMode(bytes.length);
  try{
   try(OutputStream out=conn.getOutputStream()){out.write(bytes);}
   if(conn.getResponseCode()!=200)throw new IOException("HTTP "+conn.getResponseCode());
   ByteArrayOutputStream out=new ByteArrayOutputStream();
   try(InputStream in=conn.getInputStream()){byte[] buf=new byte[32768];int n;while((n=in.read(buf))!=-1){if(out.size()+n>8*1024*1024)throw new IOException("응답 크기 제한");out.write(buf,0,n);}}
   JSONObject response=new JSONObject(out.toString("UTF-8"));if(response.getInt("schema")!=1||!"public-snapshot".equals(response.getString("source")))throw new IOException("지원하지 않는 검색 서버");
   Reply reply=new Reply();reply.date=LocalDate.parse(response.getString("date")).toString();
   if(reply.date.compareTo(LocalDate.now().toString())>0||localDate.matches("\\d{4}-\\d{2}-\\d{2}")&&reply.date.compareTo(localDate)<0)throw new IOException("서버 기준일 불일치");
   reply.results=rows(response.getJSONArray("results"),limit+1);reply.markers=rows(response.getJSONArray("markers"),5001);return reply;
  }finally{conn.disconnect();}
 }
 static List<MerchantDb.Row> rows(JSONArray a,int cap)throws Exception{
  if(a.length()>cap)throw new IOException("응답 개수 제한");ArrayList<MerchantDb.Row> out=new ArrayList<>();Set<Long> ids=new HashSet<>();
  for(int i=0;i<a.length();i++){JSONObject o=a.getJSONObject(i);MerchantDb.Row r=new MerchantDb.Row();
   r.id=o.getLong("id");r.key=o.getString("key");r.name=o.getString("name");r.address=o.getString("address");r.category=o.getString("category");r.district=o.getString("district");r.source=o.getString("coordinateSource");
   if(r.id<=0||!ids.add(r.id)||!r.key.equals(MerchantDb.stable(r.name,r.address,r.category)))throw new IOException("응답 식별자 불일치");
   if(!o.isNull("lat")&&!o.isNull("lon")){r.lat=o.getDouble("lat");r.lon=o.getDouble("lon");if(!Double.isFinite(r.lat)||!Double.isFinite(r.lon)||r.lat<36||r.lat>36.7||r.lon<127||r.lon>127.7)throw new IOException("좌표 범위 오류");}
   if(!o.isNull("distance")){r.distance=o.getDouble("distance");if(!Double.isFinite(r.distance)||r.distance<0)throw new IOException("거리 오류");}
   out.add(r);
  }return out;
 }
}
