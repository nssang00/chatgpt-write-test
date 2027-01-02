/* snapshotDiff.js — 경량 스냅샷 생성·비교 (순수 모듈, Node 단위 테스트 대상)
 *
 * 스냅샷 모양 (JSON, 수십 KB):
 * {
 *   version: 1, id, name, volume, takenAt (unix ms), sample?: bool,
 *   totalLogical, totalAlloc, files, dirs,
 *   entries: [{ path, name, dir, size, alloc, mtime }]
 * }
 */
import { formatBytes } from './format.js';

export const SNAPSHOT_VERSION = 1;

export function normalizePath(p) {
  return String(p == null ? '' : p).replace(/\//g, '\\').replace(/\\+$/, '').toLowerCase();
}

export function baseName(p) {
  const s = String(p == null ? '' : p).replace(/\\+$/, '');
  const i = Math.max(s.lastIndexOf('\\'), s.lastIndexOf('/'));
  return i >= 0 ? s.slice(i + 1) : s;
}

/** 스냅샷 항목에서 비교에 쓸 크기 (논리/할당) */
export function entrySize(e, mode) {
  if (!e) return 0;
  if (mode === 'alloc') return Number(e.alloc != null ? e.alloc : e.size) || 0;
  return Number(e.size != null ? e.size : e.alloc) || 0;
}

export function buildSnapshot(o) {
  const base = o || {};
  const entries = (base.entries || []).map((e) => ({
    path: e.path,
    name: e.name || baseName(e.path),
    dir: !!e.dir,
    size: Number(e.size) || 0,
    alloc: Number(e.alloc != null ? e.alloc : e.size) || 0,
    mtime: Number(e.mtime) || 0,
  }));
  entries.sort((a, b) => (normalizePath(a.path) < normalizePath(b.path) ? -1 : 1));
  const sumSize = entries.reduce((s, e) => s + e.size, 0);
  const sumAlloc = entries.reduce((s, e) => s + e.alloc, 0);
  return {
    version: SNAPSHOT_VERSION,
    id: base.id || ('snap-' + (base.takenAt || Date.now())),
    name: base.name || '',
    volume: base.volume || 'C:',
    takenAt: Number(base.takenAt) || Date.now(),
    sample: !!base.sample,
    totalLogical: base.totalLogical != null ? base.totalLogical : sumSize,
    totalAlloc: base.totalAlloc != null ? base.totalAlloc : sumAlloc,
    files: base.files != null ? base.files : 0,
    dirs: base.dirs != null ? base.dirs : 0,
    entries,
  };
}

export function snapshotMeta(snap) {
  return {
    id: snap.id,
    name: snap.name,
    volume: snap.volume,
    takenAt: snap.takenAt,
    sample: !!snap.sample,
    totalLogical: snap.totalLogical || 0,
    totalAlloc: snap.totalAlloc || 0,
    files: snap.files || 0,
    dirs: snap.dirs || 0,
    entryCount: (snap.entries || []).length,
  };
}

const KIND_RANK = { increase: 0, new: 0, decrease: 1, removed: 2 };

/**
 * 현재 스냅샷과 이전(기준) 스냅샷을 경로 기준으로 비교.
 * 반환 항목: { key, path, name, dir, kind, currentSize, prevSize, delta }
 *  kind: 'increase' | 'decrease' | 'new' | 'removed'
 * 정렬: 증가(신규 포함) 큰 순 → 감소 큰 순 → 삭제된 항목 큰 순
 */
export function diffSnapshots(current, previous, opts) {
  const mode = (opts && opts.mode) || 'logical';
  const curEntries = (current && current.entries) || [];
  const prevEntries = (previous && previous.entries) || [];
  const cur = new Map();
  for (const e of curEntries) cur.set(normalizePath(e.path), e);
  const prev = new Map();
  for (const e of prevEntries) prev.set(normalizePath(e.path), e);

  const items = [];
  const totals = { increased: 0, decreased: 0, net: 0, added: 0, removed: 0, counts: { increase: 0, decrease: 0, new: 0, removed: 0 } };

  for (const [key, e] of cur) {
    const curSize = entrySize(e, mode);
    const old = prev.get(key);
    if (!old) {
      items.push({
        key: 'd:' + key, path: e.path, name: e.name || baseName(e.path), dir: !!e.dir,
        kind: 'new', currentSize: curSize, prevSize: 0, delta: curSize,
      });
      totals.added += curSize;
      totals.counts.new += 1;
      continue;
    }
    const prevSize = entrySize(old, mode);
    const delta = curSize - prevSize;
    if (delta === 0) continue;
    const kind = delta > 0 ? 'increase' : 'decrease';
    items.push({
      key: 'd:' + key, path: e.path, name: e.name || baseName(e.path), dir: !!e.dir,
      kind, currentSize: curSize, prevSize, delta,
    });
    totals.counts[kind] += 1;
    if (delta > 0) totals.increased += delta; else totals.decreased += -delta;
  }

  for (const [key, old] of prev) {
    if (cur.has(key)) continue;
    const prevSize = entrySize(old, mode);
    items.push({
      key: 'd:' + key, path: old.path, name: old.name || baseName(old.path), dir: !!old.dir,
      kind: 'removed', currentSize: 0, prevSize, delta: -prevSize,
    });
    totals.removed += prevSize;
    totals.counts.removed += 1;
  }

  items.sort((a, b) => {
    const ra = KIND_RANK[a.kind], rb = KIND_RANK[b.kind];
    if (ra !== rb) return ra - rb;
    if (ra === 0) return b.delta - a.delta || (a.path < b.path ? -1 : 1);
    if (ra === 1) return Math.abs(b.delta) - Math.abs(a.delta) || (a.path < b.path ? -1 : 1);
    return b.prevSize - a.prevSize || (a.path < b.path ? -1 : 1);
  });
  totals.net = totals.increased + totals.added - totals.decreased - totals.removed;
  return { items, totals, mode };
}

const KIND_LABEL = { increase: '증가', decrease: '감소', new: '신규', removed: '삭제됨' };

export function kindLabel(kind) {
  return KIND_LABEL[kind] || kind;
}

/** +12.4 GB / -3.1 GB / 0 B (1 미만 단위는 소수 둘째 자리까지) */
export function formatDelta(bytes) {
  const n = Number(bytes) || 0;
  if (n === 0) return '0 B';
  const abs = Math.abs(n);
  let v = abs;
  const units = ['B', 'KB', 'MB', 'GB', 'TB', 'PB'];
  let i = 0;
  while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
  let text;
  if (i === 0) text = Math.round(v) + ' B';
  else if (v >= 1) text = v.toFixed(1) + ' ' + units[i];
  else text = v.toFixed(2) + ' ' + units[i];
  return (n > 0 ? '+' : '-') + text;
}

export function formatSnapshotTime(ms) {
  const d = new Date(Number(ms) || 0);
  if (Number.isNaN(d.getTime()) || !ms) return '—';
  const p = (x) => String(x).padStart(2, '0');
  return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate()) + ' ' + p(d.getHours()) + ':' + p(d.getMinutes());
}
