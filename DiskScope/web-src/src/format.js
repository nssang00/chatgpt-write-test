/* format.js — 공용 상수·포맷·팔레트 (Baobab/DaisyDisk UI 전반에서 공유) */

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

/* ---- 색상 팔레트 (분류 비트 기반, Sunburst/Treemap/목록 점 1:1 공유) ---- */
export const PAL = {
  INSTALLER: '#3fa9f5',
  DISKIMAGE: '#6c7ff2',
  MEDIA: '#e0609f',
  ARCHIVE: '#e8a43a',
  DOCUMENT: '#4fc47a',
  TEMP: '#f08046',
  DEV: '#22bfae',
  DEVB: '#8e9cb0',
  SYSTEM: '#6b7c92',
  APPDATA: '#8b7cf6',
  ORPHAN: '#ef5b6e',
  OTHER: '#5a7da6',
  DIR: '#3f5a7c',
};

const DIR_NEUTRALS = ['#3d5878', '#44628a', '#3c5f76', '#4f5d86', '#3f6070', '#49597e', '#44607c'];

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

export function fileBaseColor(cat) {
  cat = cat | 0;
  if (cat & CAT.ORPHAN) return PAL.ORPHAN;
  if (cat & CAT.DEV) return PAL.DEV;
  if (cat & CAT.MEDIA) return PAL.MEDIA;
  if (cat & CAT.ARCHIVE) return PAL.ARCHIVE;
  if (cat & CAT.DOCUMENT) return PAL.DOCUMENT;
  if (cat & CAT.INSTALLER) return PAL.INSTALLER;
  if (cat & CAT.DISKIMAGE) return PAL.DISKIMAGE;
  if (cat & CAT.DEVB) return PAL.DEVB;
  if (cat & CAT.TEMP) return PAL.TEMP;
  if (cat & CAT.SYSTEM) return PAL.SYSTEM;
  if (cat & CAT.APPDATA) return PAL.APPDATA;
  return PAL.OTHER;
}

export function extColor(ext, cat) {
  const base = fileBaseColor(cat | 0);
  if (!ext) return base;
  const h = hashStr(ext);
  const amt = ((h % 1000) / 1000 - 0.5) * 0.26;
  return shade(base, amt);
}

export function colorForNode(node) {
  if (!node) return PAL.OTHER;
  if (node.other) return '#33414f';
  const cat = node.cat | 0;
  if (node.dir) {
    if (cat & CAT.ORPHAN) return PAL.ORPHAN;
    if (cat & CAT.DEV) return PAL.DEV;
    if (cat & CAT.TEMP) return PAL.TEMP;
    if (cat & CAT.SYSTEM) return PAL.SYSTEM;
    if (cat & CAT.APPDATA) return PAL.APPDATA;
    return DIR_NEUTRALS[hashStr(node.name || '') % DIR_NEUTRALS.length];
  }
  return extColor(node.ext, cat);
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
