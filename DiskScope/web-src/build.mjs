/* build.mjs — DiskScope WebUI esbuild 번들 스크립트
 *
 *   web-src/src/main.jsx        → web/app.js      (React + TanStack Table/Virtual + d3-hierarchy 번들)
 *   web-src/src/treemap.entry.js→ web/treemap.js  (d3-hierarchy treemap 레이아웃·캔버스 모듈)
 *   web-src/src/sunburst.entry.js→ web/sunburst.js(d3-hierarchy partition 레이아웃·캔버스 모듈)
 *   web-src/src/styles.css      → web/styles.css
 *   web-src/index.html          → web/index.html
 *   web/mock_data.js            (데모 백엔드, 그대로 유지)
 *
 * 출력: [TIMING] esbuild … / [SIZE] raw/min/gzip — GitHub Actions 로그에서 빌드·번들 크기 확인용.
 */
import { build } from 'esbuild';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import fs from 'node:fs';
import zlib from 'node:zlib';

const here = path.dirname(fileURLToPath(import.meta.url));
const webDir = path.resolve(here, '../web');
const srcDir = path.resolve(here, 'src');

const t0 = performance.now();
const timing = [];
function ms(t) { return Math.round(t * 10) / 10; }

function gzipSize(buf) {
  return zlib.gzipSync(buf, { level: 9 }).length;
}

const common = {
  bundle: true,
  format: 'iife',
  target: ['chrome110'],
  jsx: 'automatic',
  minify: true,
  legalComments: 'none',
  define: { 'process.env.NODE_ENV': '"production"' },
  logLevel: 'warning',
  absWorkingDir: here,
};

async function buildJs(entry, outName, label) {
  const start = performance.now();
  const outfile = path.join(webDir, outName);
  const result = await build({
    ...common,
    entryPoints: [path.join(srcDir, entry)],
    outfile,
    metafile: true,
  });
  const elapsed = performance.now() - start;
  timing.push([label, elapsed]);
  const minBuf = fs.readFileSync(outfile);

  // 비압축(원본) 크기 측정 — 같은 엔트리를 minify 없이 메모리로만 빌드
  const raw = await build({
    ...common,
    minify: false,
    entryPoints: [path.join(srcDir, entry)],
    write: false,
  });
  const rawBytes = raw.outputFiles[0].contents.length;
  const gz = gzipSize(minBuf);
  console.log(`[TIMING] esbuild ${label} ${ms(elapsed)} ms`);
  console.log(`[SIZE] ${label} raw=${rawBytes} B min=${minBuf.length} B gzip=${gz} B (${(minBuf.length / 1024).toFixed(1)} KB min / ${(gz / 1024).toFixed(1)} KB gz)`);
  const inputs = Object.keys(result.metafile.inputs).length;
  return { outfile, inputs };
}

async function buildCss() {
  const start = performance.now();
  const outfile = path.join(webDir, 'styles.css');
  await build({
    ...common,
    entryPoints: [path.join(srcDir, 'styles.css')],
    outfile,
  });
  const elapsed = performance.now() - start;
  timing.push(['css', elapsed]);
  const buf = fs.readFileSync(outfile);
  console.log(`[TIMING] esbuild css ${ms(elapsed)} ms`);
  console.log(`[SIZE] styles.css min=${buf.length} B gzip=${gzipSize(buf)} B`);
}

function copyHtml() {
  const start = performance.now();
  fs.copyFileSync(path.join(here, 'index.html'), path.join(webDir, 'index.html'));
  const elapsed = performance.now() - start;
  timing.push(['html', elapsed]);
  console.log(`[TIMING] copy index.html ${ms(elapsed)} ms`);
}

async function main() {
  fs.mkdirSync(webDir, { recursive: true });
  await buildJs('main.jsx', 'app.js', 'app.js');
  await buildJs('treemap.entry.js', 'treemap.js', 'treemap.js');
  await buildJs('sunburst.entry.js', 'sunburst.js', 'sunburst.js');
  await buildCss();
  copyHtml();

  const total = performance.now() - t0;
  console.log(`[TIMING] esbuild total ${ms(total)} ms`);
  // 기존 워크플로 Verify build artifacts 가 요구하는 산출물 존재 확인
  for (const f of ['index.html', 'app.js', 'treemap.js', 'sunburst.js', 'styles.css']) {
    const p = path.join(webDir, f);
    if (!fs.existsSync(p) || fs.statSync(p).size === 0) throw new Error('Missing web output: ' + p);
  }
}

main().catch((err) => {
  console.error('[esbuild] build failed:', err && err.message ? err.message : err);
  process.exit(1);
});
