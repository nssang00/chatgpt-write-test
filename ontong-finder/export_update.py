import csv,hashlib,json,sqlite3,sys,pathlib,datetime
db=sqlite3.connect(sys.argv[1]);out=pathlib.Path(sys.argv[2]);out.mkdir(parents=True,exist_ok=True)
meta=dict(db.execute('select key,value from metadata'))
assert meta['mode']=='public'
date=datetime.date.fromisoformat(meta['date']).isoformat()
with (out/'merchants.csv').open('w',encoding='utf-8-sig',newline='') as f:
    w=csv.writer(f);w.writerow(['가맹점명','주소','업종명','위도','경도'])
    w.writerows(db.execute('select name,address,category,lat,lon from merchant order by stable'))
data=(out/'merchants.csv').read_bytes()
manifest={'schema':1,'date':date,'count':int(meta['count']),'csv':'merchants.csv','sha256':hashlib.sha256(data).hexdigest()}
(out/'manifest.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2),encoding='utf-8')
print(manifest)
