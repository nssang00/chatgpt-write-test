from pathlib import Path
import sys,re,zipfile
from playwright.sync_api import sync_playwright
from build_db import read_csv
kind=sys.argv[1];out=Path(sys.argv[2])
url='https://www.data.go.kr/data/'+('15178402' if kind=='merchant' else '15083033')+'/fileData.do'
with sync_playwright() as p:
    browser=p.chromium.launch(headless=True)
    page=browser.new_page(accept_downloads=True,locale='ko-KR')
    page.goto(url,wait_until='domcontentloaded',timeout=90000)
    candidates=page.locator('a,button').filter(has_text=re.compile(r'^\s*(?:CSV\s*|ZIP\s*)?다운로드\s*$'))
    found=False
    for i in range(min(candidates.count(),8)):
        try:
            with page.expect_download(timeout=25000) as event:candidates.nth(i).click(timeout=5000)
            d=event.value;tmp=out.with_suffix('.tmp');d.save_as(str(tmp))
            if kind=='merchant':
                h=read_csv(tmp.read_bytes()).fieldnames or []
                if not {'가맹점명','주소','업종명'}.issubset(h) or tmp.stat().st_size<1000000:continue
                match=re.search(r'(20\d{2})(\d{2})(\d{2})',d.suggested_filename) or re.search(r'(20\d{2})(\d{2})(\d{2})',page.title())
                date='-'.join(match.groups()) if match else '기준일 미확인'
                out.with_suffix('.date').write_text(date,encoding='utf-8')
            elif not zipfile.is_zipfile(tmp):continue
            tmp.replace(out);print('Verified download',kind,d.suggested_filename,out.stat().st_size);found=True;break
        except Exception as e:print(type(e).__name__,str(e)[:200])
    browser.close()
    if not found:raise RuntimeError('Public portal download not verified: '+kind)
