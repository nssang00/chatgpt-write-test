package kr.example.gpssim;

import java.util.*;

/** Pure Java route engine. Distances in metres, speeds in m/s except limitKmh. */
public final class Engine {
    public static final class Point {
        public final double lat, lon;
        public Point(double lat,double lon) {
            if(!Double.isFinite(lat)||!Double.isFinite(lon)||Math.abs(lat)>90||Math.abs(lon)>180) throw new IllegalArgumentException("좌표 범위 오류");
            this.lat=lat; this.lon=lon;
        }
    }
    public static double distance(Point a, Point b) {
        double p=Math.toRadians(b.lat-a.lat), q=Math.toRadians(b.lon-a.lon);
        double h=Math.sin(p/2)*Math.sin(p/2)+Math.cos(Math.toRadians(a.lat))*Math.cos(Math.toRadians(b.lat))*Math.sin(q/2)*Math.sin(q/2);
        return 6371008.8*2*Math.asin(Math.sqrt(Math.min(1,h)));
    }
    public static double bearing(Point a, Point b) {
        double x=Math.toRadians(a.lat),y=Math.toRadians(b.lat),d=Math.toRadians(b.lon-a.lon);
        return (Math.toDegrees(Math.atan2(Math.sin(d)*Math.cos(y),Math.cos(x)*Math.sin(y)-Math.sin(x)*Math.cos(y)*Math.cos(d)))+360)%360;
    }
    public static Point interpolate(Point a,Point b,double f) {
        double d=((b.lon-a.lon+540)%360)-180;
        return new Point(a.lat+(b.lat-a.lat)*f,((a.lon+d*f+540)%360)-180);
    }
    public static final class Route {
        public final Point[] points; public final double[] end, limitKmh; public final double total;
        public Route(List<Point> input,double[] limits) {
            if(input.size()<2||limits.length!=input.size()-1) throw new IllegalArgumentException("경로 좌표 부족");
            List<Point> p=new ArrayList<>(); List<Double> l=new ArrayList<>(); p.add(input.get(0));
            for(int i=1;i<input.size();i++) {
                Point v=input.get(i); if(distance(p.get(p.size()-1),v)<0.05) continue;
                p.add(v); double s=limits[i-1]; l.add(Double.isFinite(s)&&s>0&&s<=300?s:0);
            }
            if(p.size()<2) throw new IllegalArgumentException("출발지와 목적지가 같습니다");
            points=p.toArray(new Point[0]); end=new double[l.size()];limitKmh=new double[l.size()];
            double sum=0; for(int i=0;i<l.size();i++){sum+=distance(points[i],points[i+1]);end[i]=sum;limitKmh[i]=l.get(i);} total=sum;
        }
        public int segment(double d){int n=Arrays.binarySearch(end,Math.max(0,d));return n>=0?Math.min(n+1,end.length-1):Math.min(-n-1,end.length-1);}
        public double start(int i){return i==0?0:end[i-1];}
        public Point at(double d){int i=segment(d);return interpolate(points[i],points[i+1],Math.max(0,Math.min(1,(d-start(i))/(end[i]-start(i)))));}
    }
    public final Route route; public final boolean auto; public final double cap, unknownCap;
    public double travelled=0, speed=0; public boolean done=false;
    private final double[] targets, exits;
    private static final double ACC=1.5, BRAKE=2.5;
    public Engine(Route r,double kmh,boolean auto,double unknownKmh){
        if(!Double.isFinite(kmh)||kmh<1||kmh>300||!Double.isFinite(unknownKmh)||unknownKmh<1||unknownKmh>300) throw new IllegalArgumentException("속도 범위: 1~300");
        route=r;this.auto=auto;cap=kmh/3.6;unknownCap=unknownKmh/3.6;
        int n=r.end.length;targets=new double[n];exits=new double[n];
        for(int i=0;i<n;i++) targets[i]=auto?Math.min(cap,r.limitKmh[i]>0?r.limitKmh[i]/3.6:unknownCap):cap;
        double next=0;for(int i=n-1;i>=0;i--){exits[i]=next;next=Math.min(targets[i],Math.sqrt(next*next+2*BRAKE*(r.end[i]-r.start(i))));}
        if(!auto)speed=cap;
    }
    public double limit(){return route.limitKmh[route.segment(travelled)];}
    public boolean overLimit(){return limit()>0&&speed*3.6>limit()+0.1;}
    public Point point(){return route.at(travelled);}
    public double heading(){int i=route.segment(travelled);return bearing(route.points[i],route.points[i+1]);}
    public void advance(double seconds){
        if(!Double.isFinite(seconds)||seconds<0)throw new IllegalArgumentException("시간 오류");
        // Small substeps prevent crossing a limit boundary at excessive speed.
        while(seconds>1e-8&&!done){double dt=Math.min(0.05,seconds);seconds-=dt;step(dt);}
    }
    private void step(double dt){
        if(!auto){travelled=Math.min(route.total,travelled+cap*dt);speed=cap;}
        else {
            int i=route.segment(travelled);double left=route.end[i]-travelled;
            double desired=Math.min(targets[i],Math.sqrt(exits[i]*exits[i]+2*BRAKE*Math.max(0,left)));
            double next=Math.max(0,Math.min(speed+ACC*dt,desired));
            double move=(speed+next)*0.5*dt;
            if(move>=left){travelled=route.end[i];speed=Math.min(next,exits[i]);}
            else {travelled+=move;speed=next;}
            if(route.total-travelled<0.03){travelled=route.total;speed=0;}
        }
        if(travelled>=route.total){done=true;speed=0;}
    }
}
