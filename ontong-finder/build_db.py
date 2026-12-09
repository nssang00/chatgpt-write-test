import argparse,csv,io,sqlite3,re,unicodedata,hashlib,zipfile,pathlib,json,math
DISTRICTS=('동구','중구','서구','유성구','대덕구')
def norm(s):
    return ''.join(c for c in unicodedata.normalize('NFKC',s).lower() if c.isalnum())
def address(s):
    s=re.sub(r'\([^)]*\)','',s).strip().replace('대전광역시','대전')
    m=re.search(r'^(?:대전\s+)?(동구|중구|서구|유성구|대덕구)\s+(.+?(?:대로|로|길))\s*(\d+(?:-\d+)?)(?=[\s,]|$)',s)
    return norm(' '.join(m.groups())) if m else ''
def read_csv(raw):
    for enc in ('utf-8-sig','cp949'):
        try: return csv.DictReader(io.StringIO(raw.decode(enc)))
        except UnicodeDecodeError: continue
    raise ValueError('unsupported CSV encoding')
def coordinates(lat,lon):
    try:
        lat,lon=float(lat),float(lon)
        if math.isfinite(lat) and math.isfinite(lon) and 36<=lat<=36.7 and 127<=lon<=127.7:return lat,lon
    except (TypeError,ValueError):pass
    return None
def business_rows(path):
    if not path:return
    if zipfile.is_zipfile(path):
        with zipfile.ZipFile(path) as z:
            names=[]
            for n in z.namelist():
                try: name=n.encode('cp437').decode('cp949')
                except (UnicodeError,LookupError):name=n
                if '대전' in name and name.lower().endswith('.csv'):names.append(n)
            if not names:raise ValueError('Daejeon CSV missing in business ZIP')
            for n in names:yield from read_csv(z.read(n))
    else:yield from read_csv(pathlib.Path(path).read_bytes())
def index_business(path):
    idx={}
    for r in business_rows(path):
        a=address(r.get('도로명주소','')); c=coordinates(r.get('위도'),r.get('경도'))
        for name in [r.get('상호명',''),r.get('상호명','')+r.get('지점명','')]:
            n=norm(name)
            if n and a and c:idx.setdefault((n,a),set()).add(c)
    return {k:next(iter(v)) for k,v in idx.items() if len(v)==1}
SCHEMA="""
CREATE TABLE merchant(id INTEGER PRIMARY KEY,stable TEXT UNIQUE NOT NULL,name TEXT NOT NULL,address TEXT NOT NULL,category TEXT NOT NULL,district TEXT NOT NULL,norm TEXT NOT NULL,lat REAL,lon REAL,coordinate_source TEXT NOT NULL DEFAULT '');
CREATE INDEX idx_district ON merchant(district);
CREATE INDEX idx_category ON merchant(category);
CREATE INDEX idx_coords ON merchant(lat,lon);
CREATE TABLE metadata(key TEXT PRIMARY KEY,value TEXT NOT NULL);
"""
def build(source,out,date,business=None,minimum=0,mode='import'):
    idx=index_business(business)
    if out.exists():out.unlink()
    out.parent.mkdir(parents=True,exist_ok=True)
    db=sqlite3.connect(out);db.executescript(SCHEMA)
    rows=missing=0
    if source:
        reader=read_csv(source.read_bytes())
        req={'가맹점명','주소','업종명'}
        if not req.issubset(reader.fieldnames or []):raise ValueError('wrong merchant schema: '+str(reader.fieldnames))
        for r in reader:
            rows+=1
            n,a,c=(r.get(x,'').strip() for x in ('가맹점명','주소','업종명'))
            if not n or not a or not c:missing+=1;continue
            district=next((d for d in DISTRICTS if re.search(r'(?<![가-힣])'+d+r'(?=\s|$)',a)),'기타')
            stable=hashlib.sha256(('\x1f'.join([n,a,c])).encode()).hexdigest()
            xy=coordinates(r.get('위도'),r.get('경도')); provenance='merchant CSV' if xy else ''
            if not xy:
                xy=idx.get((norm(n),address(a))); provenance='상가정보 상호·도로명주소 일치' if xy else ''
            db.execute('INSERT OR IGNORE INTO merchant(stable,name,address,category,district,norm,lat,lon,coordinate_source) VALUES(?,?,?,?,?,?,?,?,?)',(stable,n,a,c,district,norm(n)+' '+norm(a)+' '+norm(c),*(xy or (None,None)),provenance))
    count,located=db.execute('SELECT count(*),count(lat) FROM merchant').fetchone()
    if count<minimum:raise ValueError(f'only {count} merchants; minimum {minimum}')
    for k,v in {'date':date,'mode':mode,'source':'대전광역시 온통대전 가맹점 정보','count':str(count),'located':str(located),'added':'0','removed':'0'}.items():db.execute('INSERT INTO metadata VALUES(?,?)',(k,v))
    db.commit();assert db.execute('PRAGMA integrity_check').fetchone()[0]=='ok';db.close()
    print(json.dumps(dict(rows=rows,unique=count,located=located,missing=missing,mode=mode,date=date),ensure_ascii=False))
    return count,located
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--csv',type=pathlib.Path);p.add_argument('--business',type=pathlib.Path);p.add_argument('--out',required=True,type=pathlib.Path);p.add_argument('--date',required=True);p.add_argument('--min',type=int,default=0);p.add_argument('--mode',default='import')
    a=p.parse_args();build(a.csv,a.out,a.date,a.business,a.min,a.mode)
