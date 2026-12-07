import csv, json, re, sys, pathlib, io
src=pathlib.Path(sys.argv[1]); target=pathlib.Path(sys.argv[2]); template=pathlib.Path(__file__).with_name('template.html')
raw=src.read_bytes()
for enc in ('utf-8-sig','cp949'):
    try:
        decoded=raw.decode(enc)
        break
    except UnicodeDecodeError:
        pass
else:
    raise ValueError('Unknown CSV encoding')
reader=csv.DictReader(io.StringIO(decoded))
required={'가맹점명','주소','업종명'}
if not required.issubset(reader.fieldnames or []):
    raise ValueError('Unexpected CSV schema: '+str(reader.fieldnames))
rows=list(reader)
records=list(dict.fromkeys((r['가맹점명'],r['주소'],r['업종명']) for r in rows if all(r.get(k) for k in required)))
if not records: raise ValueError('Empty merchant data')
cats=sorted({r[2].strip() for r in records}); districts=['동구','중구','서구','유성구','대덕구','기타']; ids={c:i for i,c in enumerate(cats)}
items=[]
for n,a,c in records:
    match=re.search(r'(?<![가-힣])(동구|중구|서구|유성구|대덕구)(?=\s|$)',a)
    items.append([n.strip(),re.sub(r'\s+',' ',a.strip()),ids[c.strip()],districts.index(match[1]) if match else 5])
payload=json.dumps({'date':sys.argv[3],'rawCount':len(rows),'districts':districts,'categories':cats,'items':items},ensure_ascii=False,separators=(',',':')).replace('<','\\u003c').replace('\u2028','\\u2028').replace('\u2029','\\u2029')
target.parent.mkdir(parents=True,exist_ok=True)
target.write_text(template.read_text(encoding='utf-8').replace('__PAYLOAD__',payload),encoding='utf-8')
print('rows',len(rows),'unique',len(items),'categories',len(cats),'bytes',target.stat().st_size)
if len(sys.argv)>4 and len(items)<int(sys.argv[4]):
    raise ValueError('Too few merchants for production build')
