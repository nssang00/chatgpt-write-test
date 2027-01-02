import test from 'node:test';
import assert from 'node:assert/strict';
import {
  parseSearchQuery, matchesQuery, parseSizeToken, toBackendHints, describeQuery,
} from '../src/searchQuery.js';

const MB = 1024 * 1024;
const GB = 1024 * 1024 * 1024;
const NOW = Date.UTC(2027, 0, 2, 1, 0, 0);
const DAY = 86400000;

const files = [
  { name: 'Win11_24H2_Korean.iso', path: 'C:\\Downloads\\ISO\\Win11_24H2_Korean.iso', size: 5.6 * GB, mtime: NOW - 400 * DAY, dir: false },
  { name: 'memtest86.iso', path: 'C:\\Downloads\\ISO\\memtest86.iso', size: 30 * MB, mtime: NOW - 20 * DAY, dir: false },
  { name: 'vacation_jeju_4k.mp4', path: 'C:\\Users\\mingyun\\Videos\\vacation_jeju_4k.mp4', size: 1.4 * GB, mtime: NOW - 200 * DAY, dir: false },
  { name: 'report_2026.pdf', path: 'C:\\Users\\mingyun\\Documents\\report_2026.pdf', size: 2 * MB, mtime: NOW - 500 * DAY, dir: false },
  { name: 'setup.exe', path: 'C:\\ProgramData\\Package Cache\\setup.exe', size: 600 * MB, mtime: NOW - 60 * DAY, dir: false },
  { name: 'readme.txt', path: 'C:\\Users\\mingyun\\Windows\\readme.txt', size: 800, mtime: NOW - 2 * DAY, dir: false },
];

const match = (q, entry, opts) => matchesQuery(entry, parseSearchQuery(q), { nowMs: NOW, ...(opts || {}) });

test('parseSizeToken: 단위/연산자', () => {
  assert.deepEqual(parseSizeToken('>500MB'), { op: '>', bytes: 500 * MB });
  assert.deepEqual(parseSizeToken('>1GB'), { op: '>', bytes: GB });
  assert.deepEqual(parseSizeToken('<10MB'), { op: '<', bytes: 10 * MB });
  assert.deepEqual(parseSizeToken('>=2gb'), { op: '>=', bytes: 2 * GB });
  assert.equal(parseSizeToken('abc'), null);
});

test('크기 필터: >500MB / >1GB / <10MB', () => {
  const big = files.filter((f) => match('>500MB', f));
  assert.deepEqual(big.map((f) => f.name), ['Win11_24H2_Korean.iso', 'vacation_jeju_4k.mp4', 'setup.exe']);
  const gb = files.filter((f) => match('>1GB', f));
  assert.deepEqual(gb.map((f) => f.name), ['Win11_24H2_Korean.iso', 'vacation_jeju_4k.mp4']);
  const small = files.filter((f) => match('<10MB', f));
  assert.deepEqual(small.map((f) => f.name), ['report_2026.pdf', 'readme.txt']);
});

test('확장자/글로브: *.iso, *.mp4, ext:zip, ext:mp4,mkv', () => {
  assert.deepEqual(files.filter((f) => match('*.iso', f)).map((f) => f.name), ['Win11_24H2_Korean.iso', 'memtest86.iso']);
  assert.deepEqual(files.filter((f) => match('ext:pdf', f)).map((f) => f.name), ['report_2026.pdf']);
  assert.equal(files.filter((f) => match('*.iso', f)).length, 2);
  const p = parseSearchQuery('ext:mp4,mkv');
  assert.deepEqual(p.exts, ['mp4', 'mkv']);
  assert.equal(matchesQuery(files[2], p), true);
  // glob은 이름 전체와 일치해야 함
  assert.equal(match('report_*.pdf', files[3]), true);
  assert.equal(match('*.pdf', files[0]), false);
});

test('나이 필터: age:180d, age:1y', () => {
  assert.deepEqual(files.filter((f) => match('age:180d', f)).map((f) => f.name), [
    'Win11_24H2_Korean.iso', 'vacation_jeju_4k.mp4', 'report_2026.pdf',
  ]);
  assert.deepEqual(files.filter((f) => match('age:1y', f)).map((f) => f.name), ['Win11_24H2_Korean.iso', 'report_2026.pdf']);
  // mtime 미상은 나이 필터에서 제외
  assert.equal(match('age:1d', { name: 'x.bin', size: 10, mtime: 0 }), false);
});

test('제외 필터: -Windows, -path:ProgramData, -ext:tmp', () => {
  assert.equal(match('-windows', { name: 'Windows_notes.txt', size: 1, path: 'C:\\Users\\me\\Windows_notes.txt' }), false);
  assert.equal(match('-windows', files[5], { searchPath: true }), false);
  assert.equal(match('-windows', files[5]), true);
  const noPd = files.filter((f) => match('-path:ProgramData', f));
  assert.equal(noPd.some((f) => f.name === 'setup.exe'), false);
  assert.equal(noPd.length, 5);
  assert.equal(match('-ext:iso', files[0]), false);
  assert.equal(match('-ext:iso', files[3]), true);
});

test('복합 필터: %PDF 큰 파일 제외 조합 + 일반 문자열', () => {
  const q = '>100MB ext:iso,mp4 -memtest';
  assert.deepEqual(files.filter((f) => match(q, f)).map((f) => f.name), ['Win11_24H2_Korean.iso', 'vacation_jeju_4k.mp4']);
  assert.deepEqual(files.filter((f) => match('mingyun >1GB', f, { searchPath: true })).map((f) => f.name), ['vacation_jeju_4k.mp4']);
  assert.deepEqual(files.filter((f) => match('iso >500MB', f)).map((f) => f.name), ['Win11_24H2_Korean.iso']);
  // 여러 텍스트 토큰은 AND
  assert.equal(match('report 2026', files[3]), true);
  assert.equal(match('report 2025', files[3]), false);
});

test('따옴표 구문 토큰', () => {
  const p = parseSearchQuery('"vacation jeju" age:100d');
  assert.deepEqual(p.textTerms, ['vacation jeju']);
  assert.equal(matchesQuery({ name: 'my vacation jeju clip.mp4', size: 10, mtime: NOW - 200 * DAY }, p, { nowMs: NOW }), true);
});

test('toBackendHints / describeQuery', () => {
  const p = parseSearchQuery('*.iso >500MB age:180d -Windows');
  const h = toBackendHints(p, NOW);
  assert.equal(h.extension, 'iso');
  assert.equal(h.minSize, 500 * MB);
  assert.equal(h.maxMtimeMs, NOW - 180 * DAY);
  const chips = describeQuery(p);
  assert.ok(chips.includes('*.iso'));
  assert.ok(chips.includes('>500MB'));
  assert.ok(chips.includes('age:180d'));
  assert.ok(chips.includes('-windows'));
  assert.equal(parseSearchQuery('plain').advanced, false);
  assert.equal(parseSearchQuery('>500MB').advanced, true);
});
