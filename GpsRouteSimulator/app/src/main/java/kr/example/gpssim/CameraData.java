package kr.example.gpssim;
import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;

/** Public CSV camera locations, for informational proximity only (not a matched road). */
final class CameraData {
    static List<Engine.Point> load(InputStream in)throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buffer=new byte[8192];int n;while((n=in.read(buffer))!=-1){out.write(buffer,0,n);if(out.size()>50_000_000)throw new IOException("카메라 파일 50MB 초과");}
        byte[] bytes=out.toByteArray();String content;
        try{content=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();}catch(CharacterCodingException e){content=new String(bytes,Charset.forName("MS949"));}
        List<Engine.Point> result=new ArrayList<>();try(PushbackReader reader=new PushbackReader(new StringReader(content),1)){
            List<String> header=row(reader);if(header==null)throw new IOException("빈 CSV");int lat=-1,lon=-1;for(int i=0;i<header.size();i++){String k=header.get(i).replace("\uFEFF","").trim();if(k.equals("위도")||k.equalsIgnoreCase("lat"))lat=i;if(k.equals("경도")||k.equalsIgnoreCase("lon"))lon=i;}
            if(lat<0||lon<0)throw new IOException("위도, 경도 열을 찾을 수 없습니다");List<String> r;
            while((r=row(reader))!=null){if(r.size()<=Math.max(lat,lon))continue;try{Engine.Point p=new Engine.Point(Double.parseDouble(r.get(lat)),Double.parseDouble(r.get(lon)));if(p.lat>=32&&p.lat<=40&&p.lon>=123&&p.lon<=133)result.add(p);}catch(IllegalArgumentException ignored){}if(result.size()>200000)throw new IOException("카메라 좌표 20만 건 초과");}
        }if(result.isEmpty())throw new IOException("유효한 국내 카메라 좌표가 없습니다");return result;
    }
    static List<String> row(PushbackReader r)throws IOException {
        List<String> fields=new ArrayList<>();StringBuilder field=new StringBuilder();boolean quoted=false,any=false;int c;
        while((c=r.read())!=-1){any=true;if(quoted){if(c=='"'){int next=r.read();if(next=='"')field.append('"');else{quoted=false;if(next!=-1)r.unread(next);}}else field.append((char)c);}
            else if(c=='"'&&field.length()==0)quoted=true;else if(c==','){fields.add(field.toString());field.setLength(0);}else if(c=='\n'){fields.add(field.toString());return fields;}else if(c!='\r')field.append((char)c);}
        if(quoted)throw new IOException("CSV 따옴표 오류");if(!any&&fields.isEmpty()&&field.length()==0)return null;fields.add(field.toString());return fields;
    }
    static int countNear(List<Engine.Point> points,Engine.Point p,double radius){int count=0;double dy=radius/110000,dx=dy/Math.max(.1,Math.cos(Math.toRadians(p.lat)));for(Engine.Point q:points){if(Math.abs(p.lat-q.lat)<=dy&&Math.abs(p.lon-q.lon)<=dx&&Engine.distance(p,q)<=radius)count++;}return count;}
}
