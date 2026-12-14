package kr.example.gpssim;
import android.location.Address;
import android.location.Geocoder;
import android.content.Context;
import org.json.*;
import java.util.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

final class RouteIO {
    static final String ENDPOINT="https://routing.openstreetmap.de/routed-car/route/v1/driving/";
    static Engine.Point resolve(Context ctx,String text)throws Exception {
        String[] c=text.trim().split("[, ]+");
        if(c.length==2){try{return new Engine.Point(Double.parseDouble(c[0]),Double.parseDouble(c[1]));}catch(NumberFormatException ignored){}}
        if(!Geocoder.isPresent())throw new IOException("주소 검색을 지원하지 않는 기기입니다. 위도,경도를 입력하세요.");
        List<Address> a=new Geocoder(ctx,Locale.KOREA).getFromLocationName(text,1);
        if(a==null||a.isEmpty())throw new IOException("주소를 찾지 못했습니다. 위도,경도를 입력하세요.");
        return new Engine.Point(a.get(0).getLatitude(),a.get(0).getLongitude());
    }
    static Engine.Route route(Engine.Point a,Engine.Point b)throws Exception {
        String url=ENDPOINT+a.lon+","+a.lat+";"+b.lon+","+b.lat+"?overview=full&geometries=geojson&steps=false";
        HttpURLConnection conn=(HttpURLConnection)new URL(url).openConnection();
        conn.setConnectTimeout(15000);conn.setReadTimeout(20000);conn.setRequestProperty("User-Agent","GPSRouteSimulator-Test/0.1");
        try {
            if(conn.getResponseCode()!=200)throw new IOException("경로 서버 HTTP "+conn.getResponseCode());
            ByteArrayOutputStream out=new ByteArrayOutputStream();try(InputStream in=conn.getInputStream()){byte[] buf=new byte[8192];int n;while((n=in.read(buf))!=-1){out.write(buf,0,n);if(out.size()>20_000_000)throw new IOException("경로가 너무 큽니다");}}
            JSONObject json=new JSONObject(out.toString("UTF-8"));if(!"Ok".equals(json.optString("code")))throw new IOException("도로 경로 없음");
            JSONArray coords=json.getJSONArray("routes").getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates");
            List<Engine.Point> p=new ArrayList<>();for(int i=0;i<coords.length();i++){JSONArray xy=coords.getJSONArray(i);p.add(new Engine.Point(xy.getDouble(1),xy.getDouble(0)));}
            return new Engine.Route(p,new double[p.size()-1]);
        } finally {conn.disconnect();}
    }
    static Engine.Route csv(InputStream stream)throws Exception {
        List<Engine.Point> p=new ArrayList<>();List<Double> s=new ArrayList<>();
        try(BufferedReader r=new BufferedReader(new InputStreamReader(stream,StandardCharsets.UTF_8))){
            String line=r.readLine();if(line==null||!line.replace("\uFEFF", "").trim().equals("lat,lon,limit_kmh"))throw new IOException("CSV 첫 줄은 lat,lon,limit_kmh 이어야 합니다");
            while((line=r.readLine())!=null){if(line.trim().isEmpty())continue;String[] a=line.split(",",-1);if(a.length!=3)throw new IOException("CSV 열 개수 오류");p.add(new Engine.Point(Double.parseDouble(a[0]),Double.parseDouble(a[1])));double v=a[2].trim().isEmpty()?0:Double.parseDouble(a[2]);if(!Double.isFinite(v)||v<0||v>300)throw new IOException("제한속도 범위 오류");s.add(v);if(p.size()>200000)throw new IOException("경로가 너무 큽니다");}
        }
        double[] limits=new double[Math.max(0,p.size()-1)];for(int i=0;i<limits.length;i++)limits[i]=s.get(i);return new Engine.Route(p,limits);
    }
    static void write(OutputStream stream,Engine.Route r)throws IOException {
        try(BufferedWriter w=new BufferedWriter(new OutputStreamWriter(stream,StandardCharsets.UTF_8))){w.write("lat,lon,limit_kmh\n");for(int i=0;i<r.points.length;i++){Engine.Point p=r.points[i];w.write(String.format(Locale.US,"%.8f,%.8f,%.2f\n",p.lat,p.lon,i<r.limitKmh.length?r.limitKmh[i]:0));}}
    }
}
