package kr.local.ontongfinder;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.nio.charset.*;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;

final class MerchantDb {
 static class Row {
  long id;String key,name,address,category,district,source;Double lat,lon;double distance=Double.NaN;
  Row(){}
  Row(Cursor c){id=c.getLong(0);key=c.getString(1);name=c.getString(2);address=c.getString(3);category=c.getString(4);district=c.getString(5);lat=c.isNull(6)?null:c.getDouble(6);lon=c.isNull(7)?null:c.getDouble(7);source=c.getString(8);}
 }
 static class ImportResult {int count,located,added,removed;}
 final SQLiteDatabase db;boolean spatial,fts;
 MerchantDb(Context context)throws IOException {
  File target=context.getDatabasePath("merchant-v1.sqlite");
  if(!target.exists()){target.getParentFile().mkdirs();File tmp=new File(target+".tmp");
   try(InputStream in=context.getAssets().open("merchants.sqlite");OutputStream out=new FileOutputStream(tmp)){byte[] buf=new byte[65536];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);}
   if(!tmp.renameTo(target))throw new IOException("DB 설치 실패");}
  db=SQLiteDatabase.openDatabase(target.toString(),null,SQLiteDatabase.OPEN_READWRITE);
  try{db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS merchant_geo USING rtree(id,minLat,maxLat,minLon,maxLon)");reindex();spatial=true;}catch(Exception e){spatial=false;}
  try{db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS merchant_fts USING fts5(norm, tokenize='trigram')");reindexText();fts=true;}catch(Exception e){fts=false;}
 }
 void reindex(){db.execSQL("DELETE FROM merchant_geo");db.execSQL("INSERT INTO merchant_geo SELECT id,lat,lat,lon,lon FROM merchant WHERE lat IS NOT NULL AND lon IS NOT NULL");}
 void reindexText(){db.execSQL("DELETE FROM merchant_fts");db.execSQL("INSERT INTO merchant_fts(rowid,norm) SELECT id,norm FROM merchant");}
 static String normalize(String s){String v=Normalizer.normalize(s,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);StringBuilder b=new StringBuilder();v.codePoints().filter(Character::isLetterOrDigit).forEach(b::appendCodePoint);return b.toString();}
 static String initials(String s){StringBuilder b=new StringBuilder();String h="ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ";for(char c:s.toCharArray()){if(c>=0xac00&&c<=0xd7a3)b.append(h.charAt((c-0xac00)/588));else if(Character.isLetterOrDigit(c))b.append(c);}return b.toString();}
 static String stable(String n,String a,String c)throws Exception{byte[] x=MessageDigest.getInstance("SHA-256").digest((n+"\u001f"+a+"\u001f"+c).getBytes(StandardCharsets.UTF_8));StringBuilder b=new StringBuilder();for(byte v:x)b.append(String.format(Locale.ROOT,"%02x",v&255));return b.toString();}
 String meta(String key){try(Cursor c=db.rawQuery("SELECT value FROM metadata WHERE key=?",new String[]{key})){return c.moveToFirst()?c.getString(0):"";}}
 void setMeta(String k,String v){db.execSQL("INSERT OR REPLACE INTO metadata VALUES(?,?)",new Object[]{k,v});}
 List<String> categories(){ArrayList<String> out=new ArrayList<>();try(Cursor c=db.rawQuery("SELECT DISTINCT category FROM merchant ORDER BY category",null)){while(c.moveToNext())out.add(c.getString(0));}return out;}
 static double distance(double a,double b,double c,double d){double x=Math.sin(Math.toRadians(c-a)/2),y=Math.sin(Math.toRadians(d-b)/2);double h=x*x+Math.cos(Math.toRadians(a))*Math.cos(Math.toRadians(c))*y*y;return 12742000*Math.asin(Math.sqrt(Math.min(1,h)));}
 List<Row> search(String query,String district,String category,boolean favOnly,Set<String> fav,Double lat,Double lon,int radius,double[] bounds,int limit){
  StringBuilder sql=new StringBuilder("SELECT m.id,m.stable,m.name,m.address,m.category,m.district,m.lat,m.lon,m.coordinate_source FROM merchant m");
  ArrayList<String> args=new ArrayList<>();boolean geo=bounds!=null||radius>0;
  if(geo&&spatial)sql.append(" JOIN merchant_geo g ON m.id=g.id");sql.append(" WHERE 1=1");
  if(!district.isEmpty()){sql.append(" AND m.district=?");args.add(district);}
  if(!category.isEmpty()){sql.append(" AND m.category=?");args.add(category);}
  boolean initialOnly=!query.isEmpty()&&query.replaceAll("\\s","").matches("[ㄱ-ㅎ]+");
  if(!initialOnly)for(String term:query.trim().split("\\s+")){String v=normalize(term);if(!v.isEmpty()){sql.append(" AND m.norm LIKE ?");args.add("%"+v+"%");if(fts&&v.codePointCount(0,v.length())>=3){sql.append(" AND m.id IN (SELECT rowid FROM merchant_fts WHERE merchant_fts MATCH ?)");args.add("\""+v+"\"");}}}
  double[] b=bounds;
  if(radius>0&&lat!=null&&lon!=null){double dy=radius/110000.0,dx=dy/Math.max(.1,Math.cos(Math.toRadians(lat)));double[] rb={lat-dy,lat+dy,lon-dx,lon+dx};b=b==null?rb:new double[]{Math.max(b[0],rb[0]),Math.min(b[1],rb[1]),Math.max(b[2],rb[2]),Math.min(b[3],rb[3])};}
  if(b!=null){sql.append(spatial?" AND g.maxLat>=? AND g.minLat<=? AND g.maxLon>=? AND g.minLon<=?":" AND m.lat BETWEEN ? AND ? AND m.lon BETWEEN ? AND ?");for(double v:b)args.add(String.valueOf(v));}
  if(lat==null&&!initialOnly&&!favOnly){String q=normalize(query);if(q.isEmpty())sql.append(" ORDER BY m.name,m.id");else{sql.append(" ORDER BY CASE WHEN substr(m.norm,1,instr(m.norm,' ')-1)=? THEN 0 WHEN substr(m.norm,1,instr(m.norm,' ')-1) LIKE ? THEN 1 WHEN substr(m.norm,1,instr(m.norm,' ')-1) LIKE ? THEN 2 ELSE 3 END,m.name,m.id");args.add(q);args.add(q+"%");args.add("%"+q+"%");}sql.append(" LIMIT ?");args.add(String.valueOf(limit));}
  ArrayList<Row> rows=new ArrayList<>();try(Cursor c=db.rawQuery(sql.toString(),args.toArray(new String[0]))){while(c.moveToNext()){
   Row r=new Row(c);if(favOnly&&!fav.contains(r.key))continue;if(initialOnly&&!initials(r.name).contains(query.replaceAll("\\s","")))continue;
   if(lat!=null&&lon!=null&&r.lat!=null)r.distance=distance(lat,lon,r.lat,r.lon);
   if(radius>0&&(!Double.isFinite(r.distance)||r.distance>radius))continue;rows.add(r);
  }}
  String q=normalize(query);rows.sort(Comparator.<Row>comparingInt(r->q.isEmpty()?0:normalize(r.name).equals(q)?0:normalize(r.name).startsWith(q)?1:normalize(r.name).contains(q)?2:3).thenComparingDouble(r->Double.isFinite(r.distance)?r.distance:Double.MAX_VALUE).thenComparing(r->r.name).thenComparingLong(r->r.id));
  return rows.size()>limit?new ArrayList<>(rows.subList(0,limit)):rows;
 }
 static List<List<String>> parseCsv(InputStream input)throws Exception{
  ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] buf=new byte[32768];int n;while((n=input.read(buf))!=-1){if(bytes.size()+n>35*1024*1024)throw new IOException("CSV 35MB 제한");bytes.write(buf,0,n);}
  byte[] raw=bytes.toByteArray();String text;try{text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(raw)).toString();}catch(CharacterCodingException e){text=Charset.forName("MS949").decode(java.nio.ByteBuffer.wrap(raw)).toString();}
  if(text.startsWith("\ufeff"))text=text.substring(1);List<List<String>> rows=new ArrayList<>();ArrayList<String> row=new ArrayList<>();StringBuilder field=new StringBuilder();boolean quote=false;
  for(int i=0;i<text.length();i++){char c=text.charAt(i);if(quote){if(c=='"'){if(i+1<text.length()&&text.charAt(i+1)=='"'){field.append('"');i++;}else quote=false;}else field.append(c);}else if(c=='"'&&field.length()==0)quote=true;else if(c==','){row.add(field.toString());field.setLength(0);}else if(c=='\n'||c=='\r'){if(c=='\r'&&i+1<text.length()&&text.charAt(i+1)=='\n')i++;row.add(field.toString());field.setLength(0);rows.add(row);row=new ArrayList<>();}else field.append(c);}
  if(quote)throw new IOException("잘못된 CSV 인용부호");if(!row.isEmpty()||field.length()>0){row.add(field.toString());rows.add(row);}return rows;
 }
 static String col(List<String> row,int i){return i>=0&&i<row.size()?row.get(i).trim():"";}
 static double[] xy(String a,String b){try{double lat=Double.parseDouble(a),lon=Double.parseDouble(b);return lat>=36&&lat<=36.7&&lon>=127&&lon<=127.7?new double[]{lat,lon}:null;}catch(Exception e){return null;}}
 ImportResult importCsv(InputStream input,String date)throws Exception{return importCsv(input,date,-1);}
 ImportResult importCsv(InputStream input,String date,int expected)throws Exception{
  List<List<String>> all=parseCsv(input);if(all.isEmpty())throw new IOException("빈 CSV");List<String> h=all.get(0);
  int ni=h.indexOf("가맹점명"),ai=h.indexOf("주소"),ci=h.indexOf("업종명"),li=h.indexOf("위도"),oi=h.indexOf("경도");
  if(ni<0||ai<0||ci<0)throw new IOException("가맹점명, 주소, 업종명 열 필요");
  ImportResult result=new ImportResult();db.beginTransaction();
  try{
   db.execSQL("DROP TABLE IF EXISTS temp.new_merchants");db.execSQL("CREATE TEMP TABLE new_merchants AS SELECT * FROM merchant WHERE 0");db.execSQL("CREATE UNIQUE INDEX temp.new_stable ON new_merchants(stable)");
   for(int i=1;i<all.size();i++){List<String> r=all.get(i);String n=col(r,ni),a=col(r,ai),c=col(r,ci);if(n.isEmpty()||a.isEmpty()||c.isEmpty())continue;
    String d="기타";Matcher m=Pattern.compile("(?:^|\\s)(동구|중구|서구|유성구|대덕구)(?=\\s|$)").matcher(a);if(m.find())d=m.group(1);
    double[] pt=xy(col(r,li),col(r,oi));db.execSQL("INSERT OR IGNORE INTO new_merchants(stable,name,address,category,district,norm,lat,lon,coordinate_source) VALUES(?,?,?,?,?,?,?,?,?)",new Object[]{stable(n,a,c),n,a,c,d,normalize(n)+" "+normalize(a)+" "+normalize(c),pt==null?null:pt[0],pt==null?null:pt[1],pt==null?"":"사용자 CSV 좌표"});}
   try(Cursor c=db.rawQuery("SELECT count(*) FROM new_merchants",null)){c.moveToFirst();result.count=c.getInt(0);}
   if(result.count<10000)throw new IOException("전체 가맹점 파일로 보기 어려움 (10000건 미만)");if(expected>=0&&result.count!=expected)throw new IOException("매니페스트 건수 불일치");int previous=Integer.parseInt(meta("count"));if(previous>=10000&&result.count<previous*0.7)throw new IOException("기존 목록 대비 30% 초과 감소, 원본 확인 필요");
   if(meta("date").matches("\\d{4}-\\d{2}-\\d{2}")&&date.matches("\\d{4}-\\d{2}-\\d{2}")&&date.compareTo(meta("date"))<0)throw new IOException("현재 데이터보다 오래된 파일");
   db.execSQL("UPDATE new_merchants SET lat=(SELECT lat FROM merchant WHERE merchant.stable=new_merchants.stable),lon=(SELECT lon FROM merchant WHERE merchant.stable=new_merchants.stable),coordinate_source=COALESCE((SELECT coordinate_source FROM merchant WHERE merchant.stable=new_merchants.stable),'') WHERE lat IS NULL AND EXISTS(SELECT 1 FROM merchant WHERE merchant.stable=new_merchants.stable AND lat IS NOT NULL)");
   try(Cursor c=db.rawQuery("SELECT (SELECT count(*) FROM new_merchants WHERE stable NOT IN (SELECT stable FROM merchant)),(SELECT count(*) FROM merchant WHERE stable NOT IN (SELECT stable FROM new_merchants)),(SELECT count(lat) FROM new_merchants)",null)){c.moveToFirst();result.added=c.getInt(0);result.removed=c.getInt(1);result.located=c.getInt(2);}
   db.execSQL("DELETE FROM merchant");db.execSQL("INSERT INTO merchant(stable,name,address,category,district,norm,lat,lon,coordinate_source) SELECT stable,name,address,category,district,norm,lat,lon,coordinate_source FROM new_merchants");db.execSQL("DROP TABLE new_merchants");if(spatial)reindex();if(fts)reindexText();
   setMeta("date",date);setMeta("mode","user-import");setMeta("count",String.valueOf(result.count));setMeta("located",String.valueOf(result.located));setMeta("added",String.valueOf(result.added));setMeta("removed",String.valueOf(result.removed));db.setTransactionSuccessful();
  }finally{db.endTransaction();}return result;
 }
}
