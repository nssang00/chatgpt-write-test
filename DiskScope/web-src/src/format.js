/* format.js — 공용 상수·포맷·테마 팔레트 (v4 차분한 WizTree형 UI 전반에서 공유) */

export const CAT = {
  INSTALLER: 1, TEMP: 2, DEV: 4, APPDATA: 8, SYSTEM: 16, MEDIA: 32, ARCHIVE: 64,
  DISKIMAGE: 128, DOCUMENT: 256, DEVB: 512, ORPHAN: 1024,
};
export const GB = 1024 * 1024 * 1024;
export const MB = 1024 * 1024;
export const KB = 1024;

export function formatBytes(n) {
  n = Number(n) || 0;
  if (n < 1024) return Math.round(n) + ' B';
  const units = ['KB', 'MB', 'GB', 'TB', 'PB'];
  let v = n / 1024, i = 0;
  while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
  const digits = v >= 100 ? 0 : v >= 10 ? 1 : 2;
  return v.toFixed(digits) + ' ' + units[i];
}

export function formatCount(n) {
  return (Number(n) || 0).toLocaleString('en-US');
}

export function formatSeconds(ms) {
  const s = (Number(ms) || 0) / 1000;
  return (s >= 100 ? s.toFixed(0) : s.toFixed(2)) + '초';
}

export function formatPct(p) {
  p = Number(p) || 0;
  if (p >= 99.95) return '100%';
  if (p >= 10) return p.toFixed(1) + '%';
  if (p >= 0.1) return p.toFixed(2) + '%';
  if (p > 0) return p.toFixed(3) + '%';
  return '0%';
}

/** mtime(ms) → YYYY-MM-DD (로컬 날짜). 값이 없으면 '—' */
export function formatDate(ms) {
  const n = Number(ms) || 0;
  if (n <= 0) return '—';
  const d = new Date(n);
  if (Number.isNaN(d.getTime())) return '—';
  const p = (x) => String(x).padStart(2, '0');
  return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate());
}

/* ---- 테마 팔레트 (v4 차분한 무채색·저채도 유틸리티 톤) ----
 * 라이트: Windows 탐색기 / WizTree 톤의 밝은 회색·파스텔
 * 다크 : 무채색 유틸리티 톤의 어두운 슬레이트
 * Sunburst/Treemap/목록이 1:1 로 공유한다. */
export const THEME_PAL = {
  light: {
    cats: {
      INSTALLER: '#c5d5e7', DISKIMAGE: '#cccee6', MEDIA: '#ddc9d5', ARCHIVE: '#e1d2b8',
      DOCUMENT: '#c5dacc', TEMP: '#e4cebd', DEV: '#bdd6d2', DEVB: '#cfd4db',
      SYSTEM: '#d2d2ce', APPDATA: '#d0cfe0', ORPHAN: '#e2c7c7', OTHER: '#d6dae0',
    },
    dirs: ['#dbe5f1', '#d7e2e8', '#e2e6ec', '#dbe7e2', '#e3e8ef', '#e8e8e6', '#dcdcd8', '#e1e3e6'],
    otherNode: '#e2e5ea',
    chartBg: '#f1f3f6', chartBorder: '#cbd2dc', boxStroke: '#cbd2dc',
    text: '#1f2328', textSub: '#4b5563',
    sectorStroke: '#ffffff', boxFillAlpha: 1,
    accent: '#2f5f9e', accentSoft: '#edf2f9',
    hoverStroke: '#1f2328',
    centerBg: '#ffffff', centerBorder: '#cbd2dc', centerTitle: '#1f2328', centerSub: '#6b7280', centerValue: '#2f5f9e',
  },
  dark: {
    cats: {
      INSTALLER: '#2e3948', DISKIMAGE: '#34334a', MEDIA: '#3a2f3b', ARCHIVE: '#3a3427',
      DOCUMENT: '#2a3531', TEMP: '#3a2f26', DEV: '#263a3a', DEVB: '#30343c',
      SYSTEM: '#303033', APPDATA: '#32313f', ORPHAN: '#3d2c2e', OTHER: '#2d3138',
    },
    dirs: ['#262e3a', '#2e3948', '#2b363b', '#2d3138', '#2a3531', '#2a2a28', '#343430', '#2f333b'],
    otherNode: '#262b33',
    chartBg: '#1b1e23', chartBorder: '#3c424d', boxStroke: '#3c424d',
    text: '#dcdfe4', textSub: '#a3aab5',
    sectorStroke: '#1b1e23', boxFillAlpha: 1,
    accent: '#7da1cf', accentSoft: '#28303d',
    hoverStroke: '#eef1f5',
    centerBg: '#1f2228', centerBorder: '#3c424d', centerTitle: '#dcdfe4', centerSub: '#8a93a0', centerValue: '#9bb8dd',
  },
};

export function getPalette(theme) {
  return THEME_PAL[theme === 'dark' ? 'dark' : 'light'];
}

/** 구버전 호환용 (라이트 카테고리 팔레트) */
export const PAL = {
  INSTALLER: THEME_PAL.light.cats.INSTALLER,
  DISKIMAGE: THEME_PAL.light.cats.DISKIMAGE,
  MEDIA: THEME_PAL.light.cats.MEDIA,
  ARCHIVE: THEME_PAL.light.cats.ARCHIVE,
  DOCUMENT: THEME_PAL.light.cats.DOCUMENT,
  TEMP: THEME_PAL.light.cats.TEMP,
  DEV: THEME_PAL.light.cats.DEV,
  DEVB: THEME_PAL.light.cats.DEVB,
  SYSTEM: THEME_PAL.light.cats.SYSTEM,
  APPDATA: THEME_PAL.light.cats.APPDATA,
  ORPHAN: THEME_PAL.light.cats.ORPHAN,
  OTHER: THEME_PAL.light.cats.OTHER,
  DIR: THEME_PAL.light.dirs[0],
};

export function hexToRgb(hex) {
  hex = String(hex || '#5a7da6').replace('#', '');
  if (hex.length === 3) hex = hex[0] + hex[0] + hex[1] + hex[1] + hex[2] + hex[2];
  const v = parseInt(hex, 16);
  return [(v >> 16) & 255, (v >> 8) & 255, v & 255];
}
export function rgbToHex(r, g, b) {
  const c = (x) => Math.max(0, Math.min(255, Math.round(x))).toString(16).padStart(2, '0');
  return '#' + c(r) + c(g) + c(b);
}
export function rgba(hex, a) {
  const [r, g, b] = hexToRgb(hex);
  return 'rgba(' + r + ',' + g + ',' + b + ',' + a + ')';
}
export function shade(hex, amt) {
  const [r, g, b] = hexToRgb(hex);
  const t = amt > 0 ? 255 : 0, p = Math.abs(amt);
  return rgbToHex(r + (t - r) * p, g + (t - g) * p, b + (t - b) * p);
}
export function mix(a, b, t) {
  const A = hexToRgb(a), B = hexToRgb(b);
  return rgbToHex(A[0] + (B[0] - A[0]) * t, A[1] + (B[1] - A[1]) * t, A[2] + (B[2] - A[2]) * t);
}
function hashStr(s) {
  let h = 2166136261;
  s = String(s == null ? '' : s);
  for (let i = 0; i < s.length; i++) { h ^= s.charCodeAt(i); h = Math.imul(h, 16777619); }
  return h >>> 0;
}

export function fileBaseColor(cat, theme) {
  const p = getPalette(theme);
  cat = cat | 0;
  if (cat & CAT.ORPHAN) return p.cats.ORPHAN;
  if (cat & CAT.DEV) return p.cats.DEV;
  if (cat & CAT.MEDIA) return p.cats.MEDIA;
  if (cat & CAT.ARCHIVE) return p.cats.ARCHIVE;
  if (cat & CAT.DOCUMENT) return p.cats.DOCUMENT;
  if (cat & CAT.INSTALLER) return p.cats.INSTALLER;
  if (cat & CAT.DISKIMAGE) return p.cats.DISKIMAGE;
  if (cat & CAT.DEVB) return p.cats.DEVB;
  if (cat & CAT.TEMP) return p.cats.TEMP;
  if (cat & CAT.SYSTEM) return p.cats.SYSTEM;
  if (cat & CAT.APPDATA) return p.cats.APPDATA;
  return p.cats.OTHER;
}

export function extColor(ext, cat, theme) {
  const dark = theme === 'dark';
  const base = fileBaseColor(cat | 0, theme);
  if (!ext) return base;
  const h = hashStr(ext);
  const amt = (h % 1000) / 1000;
  // 라이트: 살짝 어둡게(파스텔 안에서 구분), 다크: 살짝 밝게
  return dark ? shade(base, amt * 0.10) : shade(base, -(amt * 0.09));
}

export function colorForNode(node, theme) {
  const p = getPalette(theme);
  if (!node) return p.cats.OTHER;
  if (node.other) return p.otherNode;
  const cat = node.cat | 0;
  if (node.dir) {
    if (cat & CAT.ORPHAN) return p.cats.ORPHAN;
    if (cat & CAT.DEV) return p.cats.DEV;
    if (cat & CAT.TEMP) return p.cats.TEMP;
    if (cat & CAT.SYSTEM) return p.cats.SYSTEM;
    if (cat & CAT.APPDATA) return p.cats.APPDATA;
    return p.dirs[hashStr(node.name || '') % p.dirs.length];
  }
  return extColor(node.ext, cat, theme);
}

/* ---- 안전도 ---- */
export function entrySafety(e) {
  if (!e) return 'data';
  if (e.safety) return e.safety;
  const c = e.cat | 0;
  if (c & CAT.ORPHAN) return 'caution';
  if (c & (CAT.TEMP | CAT.DEV)) return 'safe';
  if (c & (CAT.APPDATA | CAT.SYSTEM)) return 'caution';
  return 'data';
}

export const SAFETY_INFO = {
  safe: { label: '안전', title: '캐시·임시 파일 — 삭제해도 앱이 재생성합니다', long: '✓ 안전 — 캐시/임시 (재생성됨)' },
  caution: { label: '주의', title: '앱 데이터·시스템 영역 — 내용을 확인한 뒤 이동하세요', long: '⚠ 주의 — 앱 데이터/시스템 (내용 확인)' },
  data: { label: '사용자 데이터 주의', title: '사용자 데이터일 수 있습니다 — 휴지통으로 이동하면 복구할 수 있습니다', long: '⚠ 사용자 데이터 주의 — 휴지통에서 복구 가능' },
};

export function combineSafety(entries) {
  let level = 'safe';
  for (const e of entries) {
    const s = entrySafety(e);
    if (s === 'data') return 'data';
    if (s === 'caution') level = 'caution';
  }
  return level;
}

export function nodeKey(i) { return 'n' + i; }

export function modeLabel(mode) {
  if (mode === 'mft') return '$MFT 직접 스캔';
  if (mode === 'usn') return 'USN 저널';
  if (mode === 'win32') return 'Win32 폴더 순회';
  return '데모 시뮬레이션';
}
