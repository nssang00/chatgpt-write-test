import unittest,tempfile,pathlib,threading,urllib.request,urllib.error,json
from build_db import build
from search_server import server
class Online(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();p=pathlib.Path(self.tmp.name)
        m=p/'m.csv';m.write_text('가맹점명,주소,업종명,위도,경도\n가상커피,대전 서구 가상로 1,카페,36.35,127.38\n가상식당,대전 서구 가상로 2,음식점,,\n먼가게,대전 동구 가상로 4,카페,36.45,127.45\n',encoding='utf-8')
        build(m,p/'db','2026-11-06',None,3,'public')
        self.s=server(p/'db',port=0);self.t=threading.Thread(target=self.s.serve_forever,daemon=True);self.t.start()
        self.url='http://127.0.0.1:'+str(self.s.server_address[1])+'/v1/search'
    def tearDown(self):
        self.s.shutdown();self.s.server_close();self.t.join();self.tmp.cleanup()
    def query(self,**kw):
        r=urllib.request.Request(self.url,json.dumps(dict(schema=1,**kw)).encode(),{'Content-Type':'application/json'})
        with urllib.request.urlopen(r,timeout=5) as f:return json.load(f)
    def test_text_and_missing_coordinates(self):
        x=self.query(q='가상');self.assertEqual(x['date'],'2026-11-06');self.assertEqual(x['source'],'public-snapshot');self.assertEqual(len(x['results']),3) # third row also matches the street name
        self.assertEqual(len(self.query(q='가상식당')['results']),1)
        self.assertIsNone(next(r for r in x['results'] if r['name']=='가상식당')['lat'])
    def test_radius_and_map(self):
        x=self.query(location=[36.35,127.38],radius=500,bounds=[36.34,36.36,127.37,127.39])
        self.assertEqual([r['name'] for r in x['results']],['가상커피']);self.assertEqual(len(x['markers']),1)
    def test_initials_and_filter(self):
        self.assertEqual(self.query(q='ㄱㅅㅋㅍ',district='서구',category='카페')['results'][0]['name'],'가상커피')
    def test_bad_input(self):
        with self.assertRaises(urllib.error.HTTPError) as c:self.query(radius=500)
        self.assertEqual(c.exception.code,400)
if __name__=='__main__':unittest.main()
