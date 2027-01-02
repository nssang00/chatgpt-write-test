/* searchQuery.js — Everything 스타일 고급 검색 문법 (순수 모듈, Node 단위 테스트 대상)
 *
 * 지원 토큰 (공백 구분, 큰따옴표로 공백 포함 구문 가능):
 *   >500MB  >=1GB  <10MB  <=2GB     크기 필터 (B/KB/MB/GB/TB, 소문자 단위 허용)
 *   *.iso  *.mp4  report_*.pdf      이름 글로브 (* = 임의 문자열, ? = 한 글자)
 *   ext:zip  ext:mp4,mkv            확장자 필터 (여러 개는 OR)
 *   age:180d  age:1y  age:6m        수정한 지 N일 이상 지난 항목 (d/w/m/y)
 *   -Windows  -node_modules         이름에 포함되면 제외
 *   -path:ProgramData               경로에 포함되면 제외
 *   -ext:tmp                        확장자 제외
 *   그 외 일반 문자열                이름(또는 경로) 포함 검색 (여러 개는 AND)
 */

const SIZE_RE = /^(>=|<=|>|<)\s*([0-9]*\.?[0-9]+)\s*(b|kb|mb|gb|tb)?$/i;
const AGE_RE = /^(?:>=?)?\s*([0-9]*\.?[0-9]+)\s*([dwmy]?)$/i;

const SIZE_MULT = { b: 1, kb: 1024, mb: 1024 * 1024, gb: 1024 * 1024 * 1024, tb: 1024 * 1024 * 1024 * 1024 };
const AGE_DAYS = { d: 1, w: 7, m: 30, y: 365 };

export function parseSizeToken(token) {
  const m = SIZE_RE.exec(String(token || '').trim());
  if (!m) return null;
  const op = m[1];
  const value = parseFloat(m[2]);
  if (!Number.isFinite(value)) return null;
  const unit = (m[3] || 'b').toLowerCase();
  const bytes = Math.round(value * (SIZE_MULT[unit] || 1));
  return { op, bytes };
}

export function parseAgeToken(value) {
  const m = AGE_RE.exec(String(value || '').trim());
  if (!m) return null;
  const n = parseFloat(m[1]);
  if (!Number.isFinite(n)) return null;
  const unit = (m[2] || 'd').toLowerCase();
  return n * (AGE_DAYS[unit] || 1);
}

/** 따옴표("...")를 존중해 공백으로 토큰을 나눈다. */
export function tokenizeSearch(input) {
  const s = String(input || '');
  const out = [];
  let cur = '';
  let quote = null;
  let started = false;
  for (let i = 0; i < s.length; i++) {
    const ch = s[i];
    if (quote) {
      if (ch === quote) { quote = null; continue; }
      cur += ch;
      continue;
    }
    if (ch === '"' || ch === "'") { quote = ch; started = true; continue; }
    if (/\s/.test(ch)) {
      if (started && cur) out.push(cur);
      cur = '';
      started = false;
      continue;
    }
    cur += ch;
    started = true;
  }
  if (started && cur) out.push(cur);
  return out;
}

function normExt(v) {
  return String(v || '').trim().replace(/^\./, '').toLowerCase();
}

export function parseSearchQuery(input) {
  const raw = String(input == null ? '' : input);
  const tokens = tokenizeSearch(raw);
  const parsed = {
    raw,
    tokens,
    text: '',
    textTerms: [],
    minSize: 0,
    minInclusive: false,
    maxSize: 0,          // 0 = 상한 없음
    maxInclusive: false,
    exts: [],            // 포함 확장자 (OR)
    extsExcluded: [],
    globs: [],           // 소문자 글로브 패턴
    minAgeDays: 0,
    excludes: [],        // 이름 제외 (소문자)
    pathExcludes: [],    // 경로 제외 (소문자)
    advanced: false,
  };

  for (const tok of tokens) {
    if (!tok) continue;

    // 제외 토큰: -Windows, -path:ProgramData, -ext:tmp
    if (tok.length > 1 && tok[0] === '-') {
      const body = tok.slice(1);
      const lower = body.toLowerCase();
      if (lower.startsWith('path:')) {
        const v = body.slice(5).trim().toLowerCase();
        if (v) { parsed.pathExcludes.push(v); parsed.advanced = true; }
      } else if (lower.startsWith('ext:')) {
        for (const e of body.slice(4).split(',')) {
          const ex = normExt(e);
          if (ex) { parsed.extsExcluded.push(ex); parsed.advanced = true; }
        }
      } else {
        parsed.excludes.push(body.toLowerCase());
        parsed.advanced = true;
      }
      continue;
    }

    const lower = tok.toLowerCase();

    if (lower.startsWith('ext:')) {
      for (const e of tok.slice(4).split(',')) {
        const ex = normExt(e);
        if (ex) { parsed.exts.push(ex); parsed.advanced = true; }
      }
      continue;
    }

    if (lower.startsWith('age:')) {
      const days = parseAgeToken(tok.slice(4));
      if (days != null && days > 0) {
        parsed.minAgeDays = Math.max(parsed.minAgeDays, days);
        parsed.advanced = true;
      }
      continue;
    }

    const sizeTok = parseSizeToken(tok);
    if (sizeTok) {
      parsed.advanced = true;
      if (sizeTok.op === '>' || sizeTok.op === '>=') {
        if (sizeTok.bytes >= parsed.minSize) {
          parsed.minSize = sizeTok.bytes;
          parsed.minInclusive = sizeTok.op === '>=';
        }
      } else {
        if (parsed.maxSize === 0 || sizeTok.bytes < parsed.maxSize) {
          parsed.maxSize = sizeTok.bytes;
          parsed.maxInclusive = sizeTok.op === '<=';
        }
      }
      continue;
    }

    if (tok.includes('*') || tok.includes('?')) {
      parsed.globs.push(lower);
      parsed.advanced = true;
      continue;
    }

    parsed.textTerms.push(tok);
  }
  parsed.text = parsed.textTerms.join(' ');
  return parsed;
}

export function globToRegExp(glob) {
  const g = String(glob || '').toLowerCase();
  let re = '^';
  for (let i = 0; i < g.length; i++) {
    const ch = g[i];
    if (ch === '*') re += '.*';
    else if (ch === '?') re += '.';
    else re += ch.replace(/[.+^${}()|[\]\\]/g, '\\$&');
  }
  re += '$';
  return new RegExp(re, 'i');
}

function entryExt(entry) {
  if (entry && entry.ext) return normExt(entry.ext);
  const nm = String((entry && entry.name) || '');
  const dot = nm.lastIndexOf('.');
  if (dot > 0 && dot < nm.length - 1 && nm.length - dot - 1 <= 16) return nm.slice(dot + 1).toLowerCase();
  return '';
}

/**
 * 검색 항목이 파싱된 쿼리와 일치하는지 판정.
 * entry: { name, path?, size, alloc?, mtime? (unix ms), dir?, ext? }
 * opts: { searchPath?: boolean, nowMs?: number }
 */
export function matchesQuery(entry, parsed, opts) {
  if (!entry || !parsed) return true;
  const o = opts || {};
  const name = String(entry.name || '').toLowerCase();
  const path = String(entry.path || '').toLowerCase();
  const size = Number(entry.size) || 0;

  if (parsed.minSize > 0) {
    if (parsed.minInclusive ? size < parsed.minSize : size <= parsed.minSize) return false;
  }
  if (parsed.maxSize > 0) {
    if (parsed.maxInclusive ? size > parsed.maxSize : size >= parsed.maxSize) return false;
  }

  if (parsed.exts.length || parsed.extsExcluded.length) {
    const ext = entryExt(entry);
    if (parsed.exts.length && !parsed.exts.includes(ext)) return false;
    if (parsed.extsExcluded.length && parsed.extsExcluded.includes(ext)) return false;
  }

  for (const g of parsed.globs) {
    if (!globToRegExp(g).test(name)) return false;
  }

  const excludeHay = o.searchPath ? path : name;
  for (const ex of parsed.excludes) {
    if (excludeHay.includes(ex)) return false;
  }
  for (const ex of parsed.pathExcludes) {
    if (path.includes(ex)) return false;
  }

  if (parsed.minAgeDays > 0) {
    const mtime = Number(entry.mtime) || 0;
    if (!mtime) return false;
    const nowMs = Number.isFinite(o.nowMs) ? o.nowMs : Date.now();
    const ageDays = (nowMs - mtime) / 86400000;
    if (ageDays < parsed.minAgeDays) return false;
  }

  for (const term of parsed.textTerms) {
    const needle = term.toLowerCase();
    const hay = o.searchPath ? path : name;
    if (!hay.includes(needle)) return false;
  }
  return true;
}

/** 백엔드 search API 에 넘길 수 있는 단순 조건으로 요약 (후필터 전 사전 가지치기용). */
export function toBackendHints(parsed, nowMs) {
  const hints = {
    substring: parsed.textTerms.length === 1 ? parsed.textTerms[0] : '',
    extension: '',
    minSize: Math.max(0, parsed.minSize || 0),
    maxSize: parsed.maxSize > 0 ? parsed.maxSize : 0,
    maxMtimeMs: 0,
  };
  if (parsed.exts.length === 1 && parsed.globs.length === 0) hints.extension = parsed.exts[0];
  else if (parsed.globs.length === 1 && parsed.exts.length === 0) {
    const m = /^\*\.([a-z0-9]+)$/.exec(parsed.globs[0]);
    if (m) hints.extension = m[1];
  }
  if (parsed.minAgeDays > 0) {
    const now = Number.isFinite(nowMs) ? nowMs : Date.now();
    hints.maxMtimeMs = Math.round(now - parsed.minAgeDays * 86400000);
  }
  return hints;
}

/** UI 표시용 필터 칩 문자열 목록 */
export function describeQuery(parsed) {
  const chips = [];
  if (!parsed) return chips;
  for (const t of parsed.textTerms) chips.push('"' + t + '"');
  if (parsed.minSize > 0) chips.push((parsed.minInclusive ? '>=' : '>') + formatSizeShort(parsed.minSize));
  if (parsed.maxSize > 0) chips.push((parsed.maxInclusive ? '<=' : '<') + formatSizeShort(parsed.maxSize));
  for (const e of parsed.exts) chips.push('ext:' + e);
  for (const g of parsed.globs) chips.push(g);
  if (parsed.minAgeDays > 0) chips.push('age:' + Math.round(parsed.minAgeDays) + 'd');
  for (const ex of parsed.excludes) chips.push('-' + ex);
  for (const ex of parsed.pathExcludes) chips.push('-path:' + ex);
  for (const ex of parsed.extsExcluded) chips.push('-ext:' + ex);
  return chips;
}

function formatSizeShort(bytes) {
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let v = bytes, i = 0;
  while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
  return (Math.round(v * 10) / 10) + units[i];
}

export const SEARCH_HELP = '고급 검색: >500MB  <10MB  *.iso  ext:zip  age:180d  -Windows  -path:ProgramData';
