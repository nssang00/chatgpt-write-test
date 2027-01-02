/* treeModel.js — WizTree형 제자리 펼침 계층 트리 평탄화 (순수 모듈, Node 단위 테스트 대상)
 *
 * 백엔드는 폴더별 직계 자식(getChildren)만 돌려주므로, UI 가 폴더별 자식 캐시
 * (childrenByParent: Map<number, item[]>)와 펼침 집합(expanded: Set<number>)을 들고
 * 깊이 우선으로 평탄화한다. 정렬은 형제끼리만 적용되어 펼침/접힘 상태에서도
 * 형제 폴더끼리 바로 비교할 수 있다.
 */
import { colorForNode, nodeKey } from './format.js';
import { getSafetyHint, DS_FLAG } from './safetyHints.js';

/** 행/노드 공용 활성 크기 (논리 ↔ 할당) */
export function activeSizeOf(obj, mode) {
  if (!obj) return 0;
  if (mode === 'alloc') return Number(obj.alloc != null ? obj.alloc : (obj.size != null ? obj.size : obj.logical)) || 0;
  return Number(obj.logical != null ? obj.logical : (obj.size != null ? obj.size : obj.alloc)) || 0;
}

function sortValue(n, id, sizeMode) {
  switch (id) {
    case 'pct': return activeSizeOf(n, sizeMode);
    case 'size': return activeSizeOf(n, sizeMode);
    case 'logical': return Number(n.size != null ? n.size : n.logical) || 0;
    case 'alloc': return Number(n.alloc != null ? n.alloc : n.size) || 0;
    case 'mtime': return Number(n.mtime) || 0;
    case 'files': return Number(n.files) || 0;
    default: return activeSizeOf(n, sizeMode);
  }
}

/** 형제 노드 비교자 — sort: { id, desc } (TanStack Table 정렬 상태) */
export function compareTreeNodes(a, b, sort, sizeMode) {
  const id = sort && sort.id ? sort.id : 'pct';
  const desc = !!(sort && sort.desc);
  if (id === 'name') {
    const al = String(a.name || '').toLowerCase();
    const bl = String(b.name || '').toLowerCase();
    if (al === bl) return (a.i || 0) - (b.i || 0);
    return (al < bl ? -1 : 1) * (desc ? -1 : 1);
  }
  const va = sortValue(a, id, sizeMode);
  const vb = sortValue(b, id, sizeMode);
  if (va === vb) {
    const an = String(a.name || '').toLowerCase();
    const bn = String(b.name || '').toLowerCase();
    if (an !== bn) return an < bn ? -1 : 1;
    return (a.i || 0) - (b.i || 0);
  }
  return (va < vb ? -1 : 1) * (desc ? -1 : 1);
}

function toSet(v) {
  if (!v) return new Set();
  if (v instanceof Set) return v;
  if (Array.isArray(v)) return new Set(v);
  return new Set(Object.keys(v).map((k) => (Number.isNaN(Number(k)) ? k : Number(k))));
}

function getKids(cache, idx) {
  if (!cache) return undefined;
  if (typeof cache.get === 'function') return cache.get(idx);
  return cache[idx];
}

function joinPath(parentPath, name) {
  const p = String(parentPath || '');
  if (!p) return String(name || '');
  return p.endsWith('\\') ? p + name : p + '\\' + name;
}

/**
 * 트리 평탄화.
 * @param {object} o
 * @param {object} o.root               루트 노드 (없으면 volume 기반 합성)
 * @param {Map|object} o.childrenByParent  parentIdx → item[] 캐시
 * @param {Set|Array} o.expanded         펼쳐진 폴더 인덱스 집합
 * @param {Set|Array} [o.loading]        자식 로딩 중인 폴더 인덱스 집합
 * @param {{id:string,desc:boolean}|null} [o.sort]
 * @param {'logical'|'alloc'} [o.sizeMode]
 * @param {number} [o.total]             % 점유 분모(볼륨 활성 크기)
 * @param {string} [o.volume]            볼륨 이름 (루트 합성 시)
 * @param {boolean} [o.rootExpanded]     루트를 항상 펼침으로 볼지 (기본 expanded 에 포함 여부만 사용)
 * @returns {Array} 행 배열 (깊이 우선, 형제 정렬 적용)
 */
export function flattenTreeRows(o) {
  const opts = o || {};
  const sizeMode = opts.sizeMode === 'alloc' ? 'alloc' : 'logical';
  const sort = opts.sort || { id: 'pct', desc: true };
  const expandedSet = toSet(opts.expanded);
  const loadingSet = toSet(opts.loading);
  const cache = opts.childrenByParent || null;
  const volume = String(opts.volume || 'C:').replace(/\\+$/, '');
  const rootNode = opts.root || { i: 0, name: volume, dir: true, childCount: 1, mtime: 0 };
  const rootName = String(rootNode.name || volume).replace(/\\+$/, '');
  const rootRaw = String(rootNode.path || '').trim() || rootName;
  const rootPath = rootRaw.endsWith('\\') ? rootRaw : rootRaw + '\\';
  let total = opts.total > 0 ? opts.total : activeSizeOf(rootNode, sizeMode);
  if (!(total > 0)) {
    const rootKids = getKids(cache, rootNode.i);
    if (rootKids && rootKids.length) {
      total = rootKids.reduce((s, k) => s + activeSizeOf(k, sizeMode), 0);
    }
  }

  const rows = [];

  function makeRow(n, depth, parentPath) {
    const name = depth === 0 ? (rootName + '\\') : String(n.name || '');
    const fullPath = depth === 0 ? rootPath : joinPath(parentPath, n.name);
    const hint = getSafetyHint({ path: fullPath, name: n.name, dir: !!n.dir, flags: n.flags || 0, cat: n.cat || 0 });
    const act = activeSizeOf(n, sizeMode);
    const childCount = n.dir ? (Number(n.childCount) || 0) : 0;
    const hasChildren = !!n.dir && !n.other && childCount > 0;
    const isExpanded = hasChildren && expandedSet.has(n.i);
    const flags = n.flags || 0;
    return {
      key: nodeKey(n.i), kind: 'node', node: n, name, title: fullPath, sub: '',
      path: fullPath,
      size: act,
      logicalSize: Number(n.size != null ? n.size : n.logical) || 0,
      allocSize: Number(n.alloc != null ? n.alloc : n.size) || 0,
      files: n.dir ? (Number(n.files) || 0) : null,
      pct: total > 0 ? (act / total) * 100 : 0,
      dir: !!n.dir, color: colorForNode(n), cat: n.cat || 0, mtime: n.mtime || 0, hint,
      cloud: !!(flags & (DS_FLAG.CLOUD_RECALL | DS_FLAG.OFFLINE)),
      sparse: !!(flags & DS_FLAG.SPARSE),
      hardlinkDup: !!(flags & DS_FLAG.HARDLINK_DUPLICATE),
      depth,
      hasChildren,
      expanded: isExpanded,
      loadingKids: loadingSet.has(n.i),
      childCount,
      filesText: null,
    };
  }

  const seen = new Set();
  function walk(n, depth, parentPath) {
    if (!n) return;
    if (n.i != null) {
      const k = nodeKey(n.i);
      if (seen.has(k)) return; // 순환/중복 방어
      seen.add(k);
    }
    const row = makeRow(n, depth, parentPath);
    rows.push(row);
    if (!row.expanded) return;
    const kids = getKids(cache, n.i);
    if (!kids) return; // 아직 자식 미로드(로딩 중) — 행만 표시
    const sorted = kids.slice().sort((a, b) => compareTreeNodes(a, b, sort, sizeMode));
    for (const k of sorted) walk(k, depth + 1, row.path);
  }

  walk(rootNode, 0, rootPath);
  return rows;
}

/** 펼쳐진 폴더들의 자식 수 합계 등 요약 (디버그/테스트용) */
export function treeRowStats(rows) {
  let dirs = 0, files = 0, maxDepth = 0;
  for (const r of rows || []) {
    if (r.dir) dirs++; else files++;
    if (r.depth > maxDepth) maxDepth = r.depth;
  }
  return { rows: (rows || []).length, dirs, files, maxDepth };
}
