package kr.local.ontongfinder;
import org.json.JSONObject;
import java.io.*;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.Locale;

final class UpdateFeed {
 static URL secure(String s)throws Exception{URL u=new URL(s);if(!"https".equals(u.getProtocol())||u.getHost().isEmpty()||u.getUserInfo()!=null||u.getRef()!=null)throw new IOException("HTTPS 주소만 허용");return u;}
 static byte[] get(URL url,int cap)throws Exception{
  HttpsURLConnection c=(HttpsURLConnection)url.openConnection();c.setConnectTimeout(15000);c.setReadTimeout(30000);c.setInstanceFollowRedirects(false);c.setRequestProperty("User-Agent","OntongFinder/1.0");
  try{if(c.getResponseCode()!=200)throw new IOException("HTTP "+c.getResponseCode());if(c.getContentLengthLong()>cap)throw new IOException("파일 크기 제한 초과");
   try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[32768];int n;while((n=in.read(b))!=-1){if(out.size()+n>cap)throw new IOException("파일 크기 제한 초과");out.write(b,0,n);}return out.toByteArray();}
  }finally{c.disconnect();}
 }
 static String sha(byte[] data)throws Exception{StringBuilder b=new StringBuilder();for(byte v:MessageDigest.getInstance("SHA-256").digest(data))b.append(String.format(Locale.ROOT,"%02x",v&255));return b.toString();}
 static MerchantDb.ImportResult check(MerchantDb db,String url)throws Exception{
  URL base=secure(url);JSONObject m=new JSONObject(new String(get(base,65536),StandardCharsets.UTF_8));if(m.getInt("schema")!=1)throw new IOException("지원하지 않는 갱신 형식");
  String date=LocalDate.parse(m.getString("date")).toString(),old=db.meta("date");if(date.compareTo(LocalDate.now().toString())>0)throw new IOException("미래 기준일");if(old.matches("\\d{4}-\\d{2}-\\d{2}")&&date.compareTo(old)<=0)return null;
  String expected=m.getString("sha256");int count=m.getInt("count");if(!expected.matches("[a-f0-9]{64}")||count<10000||count>500000)throw new IOException("갱신 매니페스트 오류");
  URL data=secure(new URL(base,m.getString("csv")).toString());if(!base.getHost().equalsIgnoreCase(data.getHost())||base.getPort()!=data.getPort())throw new IOException("동일 출처 파일만 허용");
  byte[] bytes=get(data,35*1024*1024);if(!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),sha(bytes).getBytes(StandardCharsets.US_ASCII)))throw new IOException("SHA256 불일치");
  return db.importCsv(new ByteArrayInputStream(bytes),date,count);
 }
}
