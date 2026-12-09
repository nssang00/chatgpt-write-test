"""Read-only search service for an authorized public merchant snapshot.
Run behind an HTTPS reverse proxy with request/rate limits. Binds loopback by default.
No official private app API, no payment, no account data.
"""
import argparse, json, math, pathlib, sqlite3, unicodedata, re, datetime, threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit
from build_db import norm
INITIALS='ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ'
def initials(s):
    return ''.join(INITIALS[(ord(c)-0xac00)//588] if 0xac00<=ord(c)<=0xd7a3 else c for c in s if c.isalnum())
def distance(a,b,c,d):
    x=math.sin(math.radians(c-a)/2);y=math.sin(math.radians(d-b)/2)
    return 12742000*math.asin(math.sqrt(min(1,x*x+math.cos(math.radians(a))*math.cos(math.radians(c))*y*y)))
def number(x,lo,hi):
    if type(x) not in (int,float) or not math.isfinite(x) or not lo<=x<=hi:raise ValueError('invalid coordinate')
    return float(x)
def validate(p):
    if not isinstance(p,dict) or p.get('schema')!=1:raise ValueError('unsupported request')
    for k in ('q','district','category'):
        if not isinstance(p.get(k,''),str) or len(p.get(k,''))>200:raise ValueError('invalid text')
    limit=p.get('limit',50);r=p.get('radius',0)
    if type(limit)!=int or not 1<=limit<=500 or type(r)!=int or r not in (0,100,500,1000,3000):raise ValueError('invalid limit/radius')
    loc=p.get('location');b=p.get('bounds')
    if loc is not None:
        if not isinstance(loc,list) or len(loc)!=2:raise ValueError('invalid location')
        loc=[number(loc[0],-90,90),number(loc[1],-180,180)]
    if r and loc is None:raise ValueError('radius requires location')
    if b is not None:
        if not isinstance(b,list) or len(b)!=4:raise ValueError('invalid bounds')
        b=[number(b[0],-90,90),number(b[1],-90,90),number(b[2],-180,180),number(b[3],-180,180)]
        if b[0]>b[1] or b[2]>b[3]:raise ValueError('invalid bounds order')
    return p.get('q',''),p.get('district',''),p.get('category',''),limit,r,loc,b
def search(db,q,d,c,r,loc,b,limit):
    sql='SELECT id,stable,name,address,category,district,lat,lon,coordinate_source FROM merchant WHERE 1=1';args=[]
    if d:sql+=' AND district=?';args.append(d)
    if c:sql+=' AND category=?';args.append(c)
    initial=re.sub(r'\s','',q);is_initial=bool(re.fullmatch('[ㄱ-ㅎ]+',initial))
    if not is_initial:
        for term in q.split():
            term=norm(term)
            if term:sql+=' AND norm LIKE ?';args.append('%'+term+'%')
    if r:
        a,o=loc;dy=r/110000;dx=dy/max(.1,math.cos(math.radians(a)))
        rb=[a-dy,a+dy,o-dx,o+dx]
        b=rb if b is None else [max(b[0],rb[0]),min(b[1],rb[1]),max(b[2],rb[2]),min(b[3],rb[3])]
    if b is not None:
        if b[0]>b[1] or b[2]>b[3]:return []
        sql+=' AND lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?';args.extend(b)
    rows=[];whole=norm(q)
    for i,key,name,addr,cat,dist,lat,lon,source in db.execute(sql,args):
        if is_initial and initial not in initials(name):continue
        meters=distance(*loc,lat,lon) if loc and lat is not None and lon is not None else None
        if r and (meters is None or meters>r):continue
        n=norm(name);score=0 if not whole or n==whole else 1 if n.startswith(whole) else 2 if whole in n else 3
        rows.append((score,meters if meters is not None else math.inf,name,i,dict(id=i,key=key,name=name,address=addr,category=cat,district=dist,lat=lat,lon=lon,coordinateSource=source,distance=meters)))
    rows.sort(key=lambda x:x[:4]);return [x[-1] for x in rows[:limit]]
def handle(path,p):
    q,d,c,limit,r,loc,b=validate(p)
    with sqlite3.connect(path.as_uri()+'?mode=ro',uri=True,timeout=3) as db:
        db.execute('PRAGMA query_only=ON')
        meta=dict(db.execute('SELECT key,value FROM metadata'))
        if meta.get('mode')!='public':raise ValueError('public snapshot required')
        date=datetime.date.fromisoformat(meta['date']).isoformat()
        return dict(schema=1,source='public-snapshot',date=date,results=search(db,q,d,c,r,loc,None,limit+1),markers=search(db,q,d,c,r,loc,b,5001) if b else [])
class Handler(BaseHTTPRequestHandler):
    def log_message(self,*args):pass # No location/search terms in access logs.
    def respond(self,code,obj):
        data=json.dumps(obj,ensure_ascii=False,allow_nan=False,separators=(',',':')).encode()
        self.send_response(code);self.send_header('Content-Type','application/json; charset=utf-8');self.send_header('Cache-Control','no-store');self.send_header('Content-Length',str(len(data)));self.end_headers();self.wfile.write(data)
    def do_GET(self):
        if self.path=='/health':self.respond(200,{'schema':1,'status':'ok'})
        else:self.respond(404,{'error':'not found'})
    def do_POST(self):
        if self.path!='/v1/search':self.respond(404,{'error':'not found'});return
        if not self.server.slots.acquire(blocking=False):self.respond(503,{'error':'busy'});return
        try:
            self.connection.settimeout(10)
            n=int(self.headers.get('Content-Length','0'))
            if not 0<n<=16384 or self.headers.get_content_type()!='application/json':self.respond(400,{'error':'invalid request'});return
            payload=json.loads(self.rfile.read(n))
            self.respond(200,handle(self.server.db_path,payload))
        except (ValueError,TypeError,KeyError,UnicodeError):self.respond(400,{'error':'invalid request or snapshot'})
        except (sqlite3.Error,OSError):self.respond(503,{'error':'temporarily unavailable'})
        finally:self.server.slots.release()
def server(path,host='127.0.0.1',port=8080):
    s=ThreadingHTTPServer((host,port),Handler);s.db_path=path.resolve();s.slots=threading.BoundedSemaphore(4);return s
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--db',type=pathlib.Path,required=True);p.add_argument('--host',default='127.0.0.1');p.add_argument('--port',type=int,default=8080);a=p.parse_args()
    with server(a.db,a.host,a.port) as s:s.serve_forever()
