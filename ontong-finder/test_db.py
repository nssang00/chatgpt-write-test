import tempfile,pathlib,sqlite3,unittest
from build_db import build,address,coordinates
class Snapshot(unittest.TestCase):
    def test_exact_join_dedup_and_conflict(self):
        with tempfile.TemporaryDirectory() as d:
            p=pathlib.Path(d);m=p/'m.csv';b=p/'b.csv';db=p/'db'
            m.write_text('가맹점명,주소,업종명\n가상점,대전광역시 서구 가상로 12,음식점\n가상점,대전광역시 서구 가상로 12,음식점\n가상점,대전광역시 서구 가상로 13,음식점\n모호점,대전광역시 서구 가상로 15,카페\n',encoding='utf-8')
            b.write_text('상호명,도로명주소,위도,경도\n가상점,대전 서구 가상로 12,36.35,127.38\n모호점,대전 서구 가상로 15,36.35,127.38\n모호점,대전 서구 가상로 15,36.36,127.39\n',encoding='utf-8')
            self.assertEqual(build(m,db,'TEST',b,3,'smoke'),(3,1))
            with sqlite3.connect(db) as c:self.assertEqual(c.execute('select count(*) from merchant where lat is null').fetchone()[0],2)
    def test_invalid_coordinates(self):
        self.assertIsNone(coordinates('NaN','127'));self.assertIsNone(coordinates(37,127))
        self.assertEqual(address('대전광역시 서구 둔산로 12 (둔산동)'),address('대전 서구 둔산로 12'))
if __name__=='__main__':unittest.main()
