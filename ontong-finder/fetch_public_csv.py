"""Download the public CSV using the portal's ordinary download UI."""
from pathlib import Path
import sys, csv, io, re
from playwright.sync_api import sync_playwright
URL='https://www.data.go.kr/data/15178402/fileData.do'
out=Path(sys.argv[1])
with sync_playwright() as p:
    browser=p.chromium.launch(headless=True)
    page=browser.new_page(accept_downloads=True,locale='ko-KR')
    page.goto(URL,wait_until='domcontentloaded',timeout=90000)
    candidates=page.locator('a,button').filter(has_text=re.compile(r'^\s*(?:CSV\s*)?다운로드\s*$'))
    found=False
    for i in range(min(candidates.count(),8)):
        try:
            with page.expect_download(timeout=20000) as event:
                candidates.nth(i).click(timeout=5000)
            d=event.value
            tmp=out.with_suffix('.tmp')
            d.save_as(str(tmp))
            raw=tmp.read_bytes()
            for enc in ('utf-8-sig','cp949'):
                try: s=raw.decode(enc); break
                except UnicodeDecodeError: continue
            else: continue
            header=next(csv.reader(io.StringIO(s)),[])
            if {'가맹점명','주소','업종명'}.issubset(header) and len(raw)>1000000:
                tmp.replace(out)
                print('Downloaded public merchant CSV:',len(raw),'bytes')
                found=True
                break
        except Exception as e:
            print(type(e).__name__,str(e)[:200])
    browser.close()
    if not found: raise RuntimeError('Public portal download not verified; no production APK will be emitted.')
