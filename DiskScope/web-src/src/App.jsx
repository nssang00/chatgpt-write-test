import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import TopBar from './components/TopBar.jsx';
import TabBar from './components/TabBar.jsx';
import ListPanel from './components/ListPanel.jsx';
import ChartPanel from './components/ChartPanel.jsx';
import BasketBar from './components/BasketBar.jsx';
import ScanOverlay from './components/ScanOverlay.jsx';
import ToastHost from './components/ToastHost.jsx';
import IssuesModal from './components/IssuesModal.jsx';
import { OldExtras, DiffExtras, DupExtras } from './components/TabExtras.jsx';
import { selectBackend } from './bridge.js';
import { perfMark } from './perf.js';
import {
  MB, combineSafety, colorForNode, extColor, formatBytes, formatCount,
  formatSeconds, nodeKey, SAFETY_INFO, modeLabel, formatPct,
} from './format.js';
import {
  parseSearchQuery, matchesQuery, toBackendHints, describeQuery,
} from './searchQuery.js';
import { diffSnapshots, buildSnapshot, formatDelta, snapshotMeta } from './snapshotDiff.js';
import { getSafetyHint, toBasketSafety, DS_FLAG } from './safetyHints.js';
import { buildExportRows, rowsToCsv, rowsToJson, exportFileName } from './exportRows.js';
import { activeSizeOf, flattenTreeRows } from './treeModel.js';

const THEME_KEY = 'diskscope.theme.v1';
const DEFAULT_SPLIT = 56;

function readInitialTheme() {
  try {
    const s = localStorage.getItem(THEME_KEY);
    if (s === 'light' || s === 'dark') return s;
  } catch (e) { /* noop */ }
  try {
    if (typeof window !== 'undefined' && window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches) return 'dark';
  } catch (e) { /* noop */ }
  return 'light';
}

/* ────────────────────────────────────────────────────────────────
 * 공용 도우미
 * ──────────────────────────────────────────────────────────────── */
function activeSize(obj, mode) {
  return activeSizeOf(obj, mode);
}

function dirOf(path) {
  return String(path || '').replace(/\\[^\\]*$/, '');
}

function ageText(mtime, now) {
  if (!mtime) return '—';
  const d = Math.max(0, Math.floor((now - mtime) / 86400000));
  if (d < 365) return d + '일 전';
  const y = Math.floor(d / 365);
  const m = Math.floor((d % 365) / 30);
  return y + '년' + (m > 0 ? ' ' + m + '개월' : '') + ' 전';
}

function oldDaysLabel(days) {
  if (days === 365) return '1년';
  if (days === 180) return '180일';
  if (days === 90) return '90일';
  return days + '일';
}

/** 차트 슬라이스를 선택한 크기 기준(논리/할당)으로 변환 */
function mapSliceMode(node, mode) {
  if (!node || mode !== 'alloc') return node;
  const out = { ...node, size: node.alloc != null ? node.alloc : node.size };
  if (node.children) out.children = node.children.map((c) => mapSliceMode(c, mode));
  return out;
}

/* ────────────────────────────────────────────────────────────────
 * 행 정렬 도우미 (manualSorting — TanStack Table 의 정렬 상태를 받아
 * App 이 rows 순서를 결정하므로 키보드 포커스 인덱스와 순서가 항상 일치)
 * 트리 탭의 계층 행은 treeModel.flattenTreeRows 가 형제별로 정렬한다.
 * ──────────────────────────────────────────────────────────────── */
function compareRows(a, b, s) {
  const dir = s.desc ? -1 : 1;
  const val = (r, id) => {
    if (id === 'name') return String(r.name || '').toLowerCase();
    if (id === 'pct') return r.pct || 0;
    if (id === 'logical') {
      if (r.kind === 'diff') return r.deltaVal || 0;
      if (r.kind === 'dupgroup') return r.wastedVal || 0;
      return r.logicalSize != null ? r.logicalSize : (r.size || 0);
    }
    if (id === 'alloc') return r.kind === 'diff' ? (r.currentSize || 0) : (r.allocSize != null ? r.allocSize : 0);
    if (id === 'mtime') return r.mtime || 0;
    if (id === 'files') return r.files || 0;
    return r.size || 0;
  };
  const va = val(a, s.id);
  const vb = val(b, s.id);
  if (s.id === 'name') {
    if (va === vb) return (a.i || 0) - (b.i || 0);
    return va < vb ? -dir : dir;
  }
  if (va === vb) {
    const an = String(a.name || ''), bn = String(b.name || '');
    if (an !== bn) return an < bn ? -1 : 1;
    const ak = String(a.key || ''), bk = String(b.key || '');
    return ak < bk ? -1 : ak > bk ? 1 : 0;
  }
  return (va - vb) * dir;
}

function applySorting(raw, sorting, tab) {
  const s = sorting && sorting.length ? sorting[0] : null;
  if (tab === 'appdata' || tab === 'dup') {
    const top = raw.slice();
    if (s) top.sort((a, b) => compareRows(a, b, s));
    const out = [];
    for (const r of top) {
      out.push(r);
      if (r._kids && r._kids.length) out.push(...r._kids);
    }
    return out;
  }
  const arr = raw.slice();
  if (s) arr.sort((a, b) => compareRows(a, b, s));
  return arr;
}

function entryFromNode(n) {
  return {
    key: nodeKey(n.i), node: n.i, name: n.name, path: n.path || null, dir: !!n.dir,
    size: n.size || 0, alloc: n.alloc || 0, cat: n.cat || 0, safety: null,
  };
}
function entryKeyForPathItem(p) {
  return p.i != null ? nodeKey(p.i) : 'p:' + p.path;
}
function entryFromPathItem(p, safety) {
  return {
    key: entryKeyForPathItem(p), node: p.i != null ? p.i : null,
    name: String(p.path || '').split('\\').pop() || p.path || '', path: p.path || '',
    dir: true, size: p.size || 0, alloc: p.alloc || 0, cat: p.cat || 0,
    safety: safety || p.safety || 'caution',
  };
}

export default function App() {
  const [bootReady, setBootReady] = useState(false);
  const [mode, setMode] = useState('demo');
  const [isAdmin, setIsAdmin] = useState(false);
  const [volumes, setVolumes] = useState([]);
  const [volume, setVolume] = useState('C:');
  const [stats, setStats] = useState(null);

  const [theme, setTheme] = useState(readInitialTheme);
  const [splitPct, setSplitPct] = useState(DEFAULT_SPLIT);

  const [scanning, setScanning] = useState(false);
  const [scanTitle, setScanTitle] = useState('드라이브 스캔 중…');
  const [scanSub, setScanSub] = useState('');
  const [progress, setProgress] = useState({ percent: 0, itemsScanned: 0, bytesSeen: 0, elapsedMs: 0, path: '' });

  const [tab, setTab] = useState('tree');
  const [view, setView] = useState('treemap');
  const [zoomNode, setZoomNode] = useState(0);
  const [path, setPath] = useState([{ i: 0, name: 'C:' }]);
  const [slices, setSlices] = useState({ sunburst: null, treemap: null });
  const [extStats, setExtStats] = useState([]);
  const [appdata, setAppdata] = useState({ groups: [] });

  const [sizeMode, setSizeMode] = useState('logical');
  const [rawRows, setRawRows] = useState([]);
  const [listInfo, setListInfo] = useState(null);
  const [listLoading, setListLoading] = useState(false);
  const [sorting, setSorting] = useState([{ id: 'pct', desc: true }]);
  const [expandedGroups, setExpandedGroups] = useState(new Set());

  // v4: WizTree형 제자리 펼침 트리 상태
  const [treeRoot, setTreeRoot] = useState(null);
  const [treeChildren, setTreeChildren] = useState(() => new Map());
  const [treeExpanded, setTreeExpanded] = useState(() => new Set([0]));
  const [treeLoading, setTreeLoading] = useState(() => new Set());

  const [search, setSearch] = useState('');
  const [query, setQuery] = useState('');
  const [searchPath, setSearchPath] = useState(false);

  const [basket, setBasket] = useState(new Map());
  const [basketBusy, setBasketBusy] = useState(false);
  const [selectedKey, setSelectedKey] = useState(null);
  const [hoverKey, setHoverKey] = useState(null);
  const [highlightExt, setHighlightExt] = useState(null);
  const [focusIndex, setFocusIndex] = useState(0);
  const [toasts, setToasts] = useState([]);
  const [dataRev, setDataRev] = useState(0);

  // v3 기능 상태
  const [oldDays, setOldDays] = useState(90);
  const [ageHist, setAgeHist] = useState(null);
  const [issues, setIssues] = useState({ total: 0, items: [] });
  const [issuesOpen, setIssuesOpen] = useState(false);
  const [exportBusy, setExportBusy] = useState(false);
  const [snapshots, setSnapshots] = useState([]);
  const [diffBaseId, setDiffBaseId] = useState('');
  const [diffBase, setDiffBase] = useState(null);
  const [currentSnap, setCurrentSnap] = useState(null);
  const [diffLoading, setDiffLoading] = useState(false);
  const [snapBusy, setSnapBusy] = useState(false);
  const [dupMinSize, setDupMinSize] = useState(MB);
  const [dupData, setDupData] = useState(null);
  const [dupLoading, setDupLoading] = useState(false);

  // refs (이벤트/비동기 핸들러에서 최신 값 참조)
  const backendRef = useRef(null);
  const modeRef = useRef('demo');
  const volumeRef = useRef('C:');
  const scanningRef = useRef(false);
  const zoomNodeRef = useRef(0);
  const sliceSizeRef = useRef(0);
  const rowsRef = useRef([]);
  const focusIndexRef = useRef(0);
  const basketRef = useRef(basket);
  const hoverKeyRef = useRef(null);
  const highlightExtRef = useRef(null);
  const pathRef = useRef(path);
  const searchRef = useRef(null);
  const tooltipRef = useRef(null);
  const toastIdRef = useRef(1);
  const listTokenRef = useRef(0);
  const listKeyRef = useRef('');
  const bootedRef = useRef(false);
  const tabRef = useRef(tab);
  const sizeModeRef = useRef(sizeMode);
  const oldDaysRef = useRef(oldDays);
  const statsRef = useRef(stats);
  const themeRef = useRef(theme);
  const currentSnapCacheRef = useRef({ rev: -1, snap: null });
  const treeChildrenRef = useRef(treeChildren);
  const treeExpandedRef = useRef(treeExpanded);
  const treeLoadingRef = useRef(treeLoading);
  const pendingFocusKeyRef = useRef(null);
  const splitRef = useRef(null);

  const parsedSearch = useMemo(() => parseSearchQuery(query), [query]);

  const rawRowsMemo = useMemo(() => applySorting(rawRows, sorting, tab), [rawRows, sorting, tab]);
  const treeMode = tab === 'tree' && !query.trim();

  const treeRows = useMemo(() => {
    if (!treeMode || !stats) return [];
    const total = activeSize(stats, sizeMode);
    const sort = sorting && sorting.length ? sorting[0] : { id: 'pct', desc: true };
    return flattenTreeRows({
      root: treeRoot,
      childrenByParent: treeChildren,
      expanded: treeExpanded,
      loading: treeLoading,
      sort,
      sizeMode,
      total,
      volume,
    });
  }, [treeMode, stats, sizeMode, sorting, treeRoot, treeChildren, treeExpanded, treeLoading, volume]);

  const rows = treeMode ? treeRows : rawRowsMemo;
  rowsRef.current = rows;
  focusIndexRef.current = focusIndex;
  basketRef.current = basket;
  hoverKeyRef.current = hoverKey;
  highlightExtRef.current = highlightExt;
  pathRef.current = path;
  modeRef.current = mode;
  volumeRef.current = volume;
  zoomNodeRef.current = zoomNode;
  tabRef.current = tab;
  sizeModeRef.current = sizeMode;
  oldDaysRef.current = oldDays;
  statsRef.current = stats;
  themeRef.current = theme;
  treeChildrenRef.current = treeChildren;
  treeExpandedRef.current = treeExpanded;
  treeLoadingRef.current = treeLoading;

  const activeTotal = stats ? activeSize(stats, sizeMode) : 0;
  const slice = view === 'sunburst' ? slices.sunburst : slices.treemap;
  const viewSlice = useMemo(() => mapSliceMode(slice, sizeMode), [slice, sizeMode]);
  const viewExtStats = useMemo(() => extStats.map((it) => ({
    ...it, size: sizeMode === 'alloc' ? (it.alloc || 0) : (it.size || 0),
  })), [extStats, sizeMode]);
  if (viewSlice) sliceSizeRef.current = viewSlice.size || 0;

  const basketEntries = useMemo(() => Array.from(basket.values()).map((e) => ({ ...e, size: activeSize(e, sizeMode) })), [basket, sizeMode]);
  const basketKeys = useMemo(() => new Set(basket.keys()), [basket]);
  const basketTotal = useMemo(() => basketEntries.reduce((s, e) => s + (e.size || 0), 0), [basketEntries]);

  const diffData = useMemo(() => (
    diffBase && currentSnap ? diffSnapshots(currentSnap, diffBase, { mode: sizeMode }) : null
  ), [diffBase, currentSnap, sizeMode]);

  const effectiveInfo = useMemo(() => {
    if (!treeMode || !stats) return listInfo;
    const scopeName = String((treeRoot && treeRoot.name) || volume).replace(/\\+$/, '');
    return (
      <>
        <b>{scopeName}</b> 트리 {formatCount(treeRows.length)}행 · 폴더 ▸/▾ 클릭 = 제자리 펼침/접힘 · Enter 펼치기/접기 · Space/D 바구니
      </>
    );
  }, [treeMode, stats, treeRoot, volume, treeRows.length, listInfo]);

  /* ── 테마 ── */
  useEffect(() => {
    document.documentElement.setAttribute('data-theme', theme);
    perfMark('ds:theme-applied');
  }, [theme]);
  const onToggleTheme = useCallback(() => {
    setTheme((prev) => {
      const next = prev === 'dark' ? 'light' : 'dark';
      try { localStorage.setItem(THEME_KEY, next); } catch (e) { /* noop */ }
      return next;
    });
  }, []);

  /* ── 토스트 ── */
  const showToast = useCallback((msg, kind, ms) => {
    const id = toastIdRef.current++;
    setToasts((prev) => [...prev.slice(-3), { id, msg, kind: kind || 'ok' }]);
    setTimeout(() => setToasts((prev) => prev.filter((t) => t.id !== id)), ms || 2800);
  }, []);

  /* ── 툴팁 (imperative DOM 갱신으로 pointermove 리렌더 최소화) ── */
  const hideTooltip = useCallback(() => {
    const el = tooltipRef.current;
    if (el) el.classList.add('hidden');
  }, []);
  const showTooltip = useCallback((node, cx, cy) => {
    const el = tooltipRef.current;
    if (!el) return;
    if (!node) { el.classList.add('hidden'); return; }
    const rootSize = sliceSizeRef.current || 0;
    const pct = rootSize > 0 ? (node.size / rootSize * 100) : 0;
    const color = colorForNode(node, themeRef.current);
    let sub;
    if (node.other) sub = node.count + '개 항목 합산';
    else if (node.dir) sub = '폴더 · 파일 ' + formatCount(node.files) + '개' + (node.childCount ? ' · 하위 ' + formatCount(node.childCount) + '개' : '');
    else sub = (node.ext ? '.' + node.ext + ' 파일' : '파일');
    el.innerHTML =
      '<div class="tt-name">' + escapeHtml(node.name) + '</div>' +
      '<div class="tt-size">' + formatBytes(node.size) + '</div>' +
      '<div class="tt-row"><span class="dot" style="background:' + color + '"></span>' + escapeHtml(sub) + '</div>' +
      '<div class="tt-row">현재 범위의 ' + (pct >= 10 ? pct.toFixed(1) : pct.toFixed(2)) + '%' +
      (node.dir && !node.other ? ' · 더블클릭 → 차트 확대' : '') + '</div>';
    el.classList.remove('hidden');
    const tw = el.offsetWidth || 240, th = el.offsetHeight || 84;
    let x = cx + 16, y = cy + 16;
    if (x + tw > window.innerWidth - 8) x = cx - tw - 12;
    if (y + th > window.innerHeight - 8) y = cy - th - 12;
    el.style.left = Math.max(6, x) + 'px';
    el.style.top = Math.max(6, y) + 'px';
  }, []);

  /* ── 슬라이스 로드 ── */
  const loadSlices = useCallback(async (nodeIdx) => {
    const backend = backendRef.current;
    if (!backend) return { sunburst: null, treemap: null };
    const [a, b] = await Promise.allSettled([
      backend.getTreemapSlice(nodeIdx, 5, 14, 0.004),
      backend.getTreemapSlice(nodeIdx, 6, 24, 0.012),
    ]);
    const clean = (r) => (r.status === 'fulfilled' && r.value && !r.value.error) ? r.value : null;
    return { sunburst: clean(a), treemap: clean(b) };
  }, []);

  /* ── 트리: 폴더별 자식 로드/캐시 (제자리 펼침) ── */
  const ensureTreeChildren = useCallback(async (parentIdx) => {
    const backend = backendRef.current;
    if (!backend) return null;
    if (treeChildrenRef.current.has(parentIdx)) return treeChildrenRef.current.get(parentIdx);
    if (treeLoadingRef.current.has(parentIdx)) return null;
    const loadingNext = new Set(treeLoadingRef.current);
    loadingNext.add(parentIdx);
    treeLoadingRef.current = loadingNext;
    setTreeLoading(loadingNext);
    let items;
    try {
      const res = await backend.getChildren(parentIdx, 0, 3000, 0);
      items = (res && res.items) || [];
    } catch (e) {
      items = [];
    }
    const next = new Map(treeChildrenRef.current);
    next.set(parentIdx, items);
    treeChildrenRef.current = next;
    setTreeChildren(next);
    const loadingDone = new Set(treeLoadingRef.current);
    loadingDone.delete(parentIdx);
    treeLoadingRef.current = loadingDone;
    setTreeLoading(loadingDone);
    return items;
  }, []);

  const reloadTree = useCallback(async () => {
    const backend = backendRef.current;
    if (!backend) return;
    treeChildrenRef.current = new Map();
    treeLoadingRef.current = new Set();
    treeExpandedRef.current = new Set([0]);
    setTreeChildren(new Map());
    setTreeLoading(new Set());
    setTreeExpanded(new Set([0]));
    try {
      const info = await backend.getNodeInfo(0);
      setTreeRoot(info && info.found !== false ? info : null);
    } catch (e) {
      setTreeRoot(null);
    }
    await ensureTreeChildren(0);
  }, [ensureTreeChildren]);

  const toggleTreeExpand = useCallback((idx) => {
    const cur = treeExpandedRef.current;
    const next = new Set(cur);
    if (next.has(idx)) {
      next.delete(idx);
    } else {
      next.add(idx);
      if (!treeChildrenRef.current.has(idx)) ensureTreeChildren(idx);
    }
    treeExpandedRef.current = next;
    setTreeExpanded(next);
  }, [ensureTreeChildren]);

  const toggleExpandedGroup = useCallback((gid) => {
    setExpandedGroups((prev) => {
      const next = new Set(prev);
      if (next.has(gid)) next.delete(gid); else next.add(gid);
      return next;
    });
  }, []);

  /* ── 스캔 ── */
  const handleProgress = useCallback((p) => {
    if (!p) return;
    if (p.state === 1) {
      setProgress(p);
      return;
    }
    if (p.state === 2) {
      setProgress(p);
      scanningRef.current = false;
      setScanning(false);
      loadVolumeRef.current && loadVolumeRef.current();
      return;
    }
    if (p.state === 3) {
      scanningRef.current = false;
      setScanning(false);
      showToast('스캔을 취소했습니다.', 'warn');
      return;
    }
    if (p.state === 4) {
      scanningRef.current = false;
      setScanning(false);
      showToast('스캔 실패: ' + (p.error || '알 수 없는 오류'), 'err', 5000);
      return;
    }
  }, [showToast]);

  const startScan = useCallback(async (vol) => {
    const backend = backendRef.current;
    if (!backend || scanningRef.current) return;
    scanningRef.current = true;
    volumeRef.current = vol;
    setVolume(vol);
    setScanning(true);
    setScanTitle(vol + ' 드라이브 스캔 중…');
    setScanSub(modeRef.current === 'demo'
      ? '데모 모드 — 샘플 트리 스캔 (실제 빌드에서는 NTFS $MFT 직접 파싱)'
      : 'NTFS $MFT 직접 파싱 · 관리자 권한 고속 경로');
    setProgress({ state: 1, percent: 0, itemsScanned: 0, bytesSeen: 0, elapsedMs: 0, path: vol + '\\' });
    setSearch(''); setQuery(''); setExpandedGroups(new Set());
    setBasket(new Map()); setSelectedKey(null); setHoverKey(null); setHighlightExt(null);
    setTab('tree'); setSorting([{ id: 'pct', desc: true }]);
    setDiffBase(null); setDiffBaseId(''); setCurrentSnap(null); currentSnapCacheRef.current = { rev: -1, snap: null };
    setIssues({ total: 0, items: [] }); setIssuesOpen(false);
    perfMark('ds:scan-start');
    try {
      await backend.scanStart(vol);
    } catch (e) {
      scanningRef.current = false;
      setScanning(false);
      showToast('스캔을 시작하지 못했습니다: ' + e.message, 'err', 4200);
    }
  }, [showToast]);

  const loadVolume = useCallback(async () => {
    const backend = backendRef.current;
    if (!backend) return;
    let statsRes;
    try { statsRes = await backend.getVolumeStats(); } catch (e) { showToast('스캔 결과를 불러오지 못했습니다: ' + e.message, 'err'); return; }
    if (!statsRes || statsRes.finalized === false) {
      if (statsRes && statsRes.error) showToast('스캔 오류: ' + statsRes.error, 'err', 4500);
      setStats(null);
      return;
    }
    setStats(statsRes);
    perfMark('ds:scan-complete');
    setVolumes((prev) => prev.map((v) => (v.name === statsRes.volume ? { ...v, total: statsRes.total ?? v.total, free: statsRes.free ?? v.free } : v)));

    let ad = { groups: [] };
    try { ad = await backend.getAppDataMap(); } catch (e) { /* noop */ }
    setAppdata(ad || { groups: [] });
    let ex = { items: [] };
    try { ex = await backend.getExtensionStats(40); } catch (e) { /* noop */ }
    setExtStats((ex && ex.items) || []);

    const sl = await loadSlices(0);
    sliceSizeRef.current = (sl.sunburst || sl.treemap)?.size || statsRes.logical || 0;
    zoomNodeRef.current = 0;
    setSlices(sl);
    setZoomNode(0);
    setPath([{ i: 0, name: statsRes.volume || volumeRef.current }]);
    setExpandedGroups(new Set());
    setSelectedKey(null); setHoverKey(null); setFocusIndex(0);
    currentSnapCacheRef.current = { rev: -1, snap: null };
    setDataRev((r) => r + 1);
    await reloadTree();
    perfMark('ds:data-ready');
  }, [loadSlices, reloadTree, showToast]);
  const loadVolumeRef = useRef(null);
  loadVolumeRef.current = loadVolume;

  /* ── 부팅 ── */
  useEffect(() => {
    perfMark('ds:react-mount');
    if (bootedRef.current) return undefined;
    bootedRef.current = true;
    let cancelled = false;
    (async () => {
      const sel = await selectBackend();
      if (cancelled) return;
      backendRef.current = sel.backend;
      sel.backend.onProgress(handleProgress);
      const m = sel.info.mode || 'demo';
      modeRef.current = m;
      setMode(m);
      setIsAdmin(!!sel.info.isAdmin);
      setVolumes(sel.volumes);
      const vol = sel.volumes.some((v) => v.name === 'C:') ? 'C:' : sel.volumes[0].name;
      setVolume(vol);
      volumeRef.current = vol;
      setBootReady(true);
    })();
    return () => { cancelled = true; };
  }, [handleProgress]);

  useEffect(() => {
    if (bootReady && backendRef.current) {
      startScan(volumeRef.current);
    }
  }, [bootReady, startScan]);

  /* ── 검색 디바운스 ── */
  useEffect(() => {
    const t = setTimeout(() => setQuery(search), 140);
    return () => clearTimeout(t);
  }, [search]);

  /* ── 읽기 실패 목록 (스캔 완료 후) ── */
  useEffect(() => {
    const backend = backendRef.current;
    if (!stats || !backend) return undefined;
    if (typeof backend.getScanIssues !== 'function') return undefined;
    let cancelled = false;
    (async () => {
      try {
        const res = await backend.getScanIssues(0, 200);
        if (cancelled) return;
        setIssues(res && res.items ? { total: res.total || res.items.length, items: res.items } : { total: 0, items: [] });
      } catch (e) { /* noop */ }
    })();
    return () => { cancelled = true; };
  }, [dataRev, stats]);

  /* ── 연령대 분포 (오래된 파일 탭) ── */
  useEffect(() => {
    const backend = backendRef.current;
    if (!stats || !backend || tab !== 'old' || typeof backend.getAgeHistogram !== 'function') return undefined;
    let cancelled = false;
    (async () => {
      try {
        const h = await backend.getAgeHistogram(0, Date.now());
        if (!cancelled) setAgeHist(h);
      } catch (e) { /* noop */ }
    })();
    return () => { cancelled = true; };
  }, [tab, dataRev, stats, zoomNode]);

  /* ── 중복 탐지 (중복 탭) ── */
  useEffect(() => {
    const backend = backendRef.current;
    if (!stats || !backend || tab !== 'dup' || typeof backend.findDuplicates !== 'function') return undefined;
    let cancelled = false;
    setDupLoading(true);
    (async () => {
      try {
        const res = await backend.findDuplicates(dupMinSize);
        if (cancelled) return;
        setDupData(res || { groups: [], groupCount: 0, totalWasted: 0 });
      } catch (e) {
        if (cancelled) return;
        setDupData({ groups: [], groupCount: 0, totalWasted: 0 });
        showToast('중복 탐지 실패: ' + e.message, 'err');
      } finally {
        if (!cancelled) setDupLoading(false);
      }
    })();
    return () => { cancelled = true; };
  }, [tab, dupMinSize, dataRev, stats, showToast]);

  /* ── 스냅샷: 현재 스캔에서 경량 스냅샷 추출 ── */
  const captureCurrentSnapshot = useCallback(async (backend, st, rev) => {
    if (currentSnapCacheRef.current && currentSnapCacheRef.current.rev === rev && currentSnapCacheRef.current.snap) {
      return currentSnapCacheRef.current.snap;
    }
    const baseQ = { substring: '', extension: '', categoryMask: 0, scope: 0xFFFFFFFF, sortMode: 0, offset: 0, maxSize: 0, maxMtime: 0 };
    const [dirsRes, filesRes] = await Promise.all([
      backend.search({ ...baseQ, flags: 2 | 16, maxResults: 250, minSize: 100 * MB }),
      backend.search({ ...baseQ, flags: 1 | 16, maxResults: 250, minSize: 10 * MB }),
    ]);
    const entries = [];
    for (const n of ((filesRes && filesRes.items) || [])) entries.push({ path: n.path, name: n.name, dir: !!n.dir, size: n.size, alloc: n.alloc, mtime: n.mtime });
    for (const n of ((dirsRes && dirsRes.items) || [])) entries.push({ path: n.path, name: n.name, dir: !!n.dir, size: n.size, alloc: n.alloc, mtime: n.mtime });
    const snap = buildSnapshot({
      id: 'current', name: '현재', volume: st.volume || volumeRef.current, takenAt: Date.now(),
      totalLogical: st.logical, totalAlloc: st.alloc, files: st.files, dirs: st.dirs, entries,
    });
    currentSnapCacheRef.current = { rev, snap };
    return snap;
  }, []);

  const refreshSnapshots = useCallback(async (preferId) => {
    const backend = backendRef.current;
    if (!backend || typeof backend.listSnapshots !== 'function') return [];
    try {
      const list = await backend.listSnapshots();
      const items = (list && list.items) || [];
      setSnapshots(items);
      setDiffBaseId((prev) => {
        const want = preferId || prev;
        if (want && items.some((s) => s.id === want)) return want;
        return items.length ? items[0].id : '';
      });
      return items;
    } catch (e) {
      showToast('스냅샷 목록을 불러오지 못했습니다: ' + e.message, 'err');
      return [];
    }
  }, [showToast]);

  /* ── 스냅샷: 탭 진입/데이터 변경 시 목록 새로고침 ── */
  useEffect(() => {
    if (tab !== 'diff' || !stats) return undefined;
    let cancelled = false;
    (async () => {
      const items = await refreshSnapshots();
      if (cancelled) return;
      if (!items.length) { setDiffBase(null); setCurrentSnap(null); }
    })();
    return () => { cancelled = true; };
  }, [tab, dataRev, stats, refreshSnapshots]);

  /* ── 스냅샷: 기준 불러오기 + 현재 스냅샷 추출 + Diff ── */
  useEffect(() => {
    if (tab !== 'diff' || !stats || !diffBaseId) return undefined;
    const backend = backendRef.current;
    if (!backend) return undefined;
    let cancelled = false;
    (async () => {
      setDiffLoading(true);
      try {
        const [base, cur] = await Promise.all([
          backend.loadSnapshot(diffBaseId),
          captureCurrentSnapshot(backend, stats, dataRev),
        ]);
        if (cancelled) return;
        setDiffBase(base || null);
        setCurrentSnap(cur || null);
      } catch (e) {
        if (!cancelled) showToast('스냅샷 비교 실패: ' + e.message, 'err');
      } finally {
        if (!cancelled) setDiffLoading(false);
      }
    })();
    return () => { cancelled = true; };
  }, [tab, diffBaseId, dataRev, stats, captureCurrentSnapshot, showToast]);

  /* ── 스냅샷 저장/삭제 ── */
  const onSnapshotSave = useCallback(async () => {
    const backend = backendRef.current;
    const st = statsRef.current;
    if (!backend || !st || snapBusy) return;
    setSnapBusy(true);
    try {
      const cur = await captureCurrentSnapshot(backend, st, dataRev);
      const now = new Date();
      const p = (x) => String(x).padStart(2, '0');
      const stamp = now.getFullYear() + '-' + p(now.getMonth() + 1) + '-' + p(now.getDate()) + ' ' + p(now.getHours()) + ':' + p(now.getMinutes());
      const id = 'snap-' + now.getTime();
      const rec = { ...cur, id, name: (st.volume || volumeRef.current) + ' · ' + stamp, takenAt: Date.now(), sample: false };
      const res = await backend.saveSnapshot(rec);
      if (res && res.ok) {
        showToast('스냅샷을 저장했습니다 (' + formatCount(rec.entries.length) + '개 항목)', 'ok');
        await refreshSnapshots(id);
        setDiffBaseId(id);
      } else {
        showToast('스냅샷을 저장하지 못했습니다', 'err');
      }
    } catch (e) {
      showToast('스냅샷 저장 실패: ' + e.message, 'err');
    } finally {
      setSnapBusy(false);
    }
  }, [snapBusy, dataRev, captureCurrentSnapshot, refreshSnapshots, showToast]);

  const onSnapshotDelete = useCallback(async () => {
    const backend = backendRef.current;
    const base = snapshots.find((s) => s.id === diffBaseId);
    if (!backend || !base || base.sample) return;
    if (!window.confirm('스냅샷 "' + (base.name || base.id) + '"을(를) 삭제할까요?')) return;
    try {
      const res = await backend.deleteSnapshot(base.id);
      if (res && res.ok) {
        showToast('스냅샷을 삭제했습니다.', 'ok');
        setDiffBase(null); setCurrentSnap(null); setDiffBaseId('');
        await refreshSnapshots();
      } else {
        showToast('스냅샷을 삭제하지 못했습니다.', 'err');
      }
    } catch (e) { showToast('스냅샷 삭제 실패: ' + e.message, 'err'); }
  }, [diffBaseId, snapshots, refreshSnapshots, showToast]);

  /* ── 목록 로드 (탭/폴더/검색/크기 기준/데이터 변경 시) ──
   * 트리 탭(검색 없음)은 treeModel.flattenTreeRows 가 동기적으로 계산하므로
   * 여기서는 검색 결과/다른 탭만 백엔드에서 불러온다. */
  useEffect(() => {
    if (!stats || !backendRef.current) return undefined;
    const backend = backendRef.current;
    const token = ++listTokenRef.current;
    let cancelled = false;
    const key = [tab, zoomNode, query, searchPath, dataRev, sizeMode, oldDays].join('|');
    const resetFocus = listKeyRef.current !== key;
    if (resetFocus) { listKeyRef.current = key; setFocusIndex(0); setSelectedKey(null); }

    const nowMs = Date.now();
    const parsed = parsedSearch;
    const total = activeSize(stats, sizeMode);
    const chips = describeQuery(parsed);

    const mkNodeRow = (n, extra) => {
      const p = n.path || '';
      const hint = getSafetyHint({ path: p, name: n.name, dir: !!n.dir, flags: n.flags || 0, cat: n.cat || 0 });
      const act = activeSize(n, sizeMode);
      return {
        key: nodeKey(n.i), kind: 'node', node: n, name: n.name, title: n.path || n.name,
        sub: (extra && extra.sub) || '', path: p,
        size: act, logicalSize: n.size || 0, allocSize: n.alloc || 0,
        files: n.dir ? n.files : null, pct: total > 0 ? (act / total) * 100 : 0,
        dir: !!n.dir, color: colorForNode(n), cat: n.cat || 0, mtime: n.mtime || 0,
        hint,
        cloud: ((n.flags || 0) & DS_FLAG.CLOUD_RECALL) !== 0,
        sparse: ((n.flags || 0) & DS_FLAG.SPARSE) !== 0,
        hardlinkDup: ((n.flags || 0) & DS_FLAG.HARDLINK_DUPLICATE) !== 0,
        filesText: (extra && extra.filesText) || null,
        ageDays: extra && extra.ageDays != null ? extra.ageDays : null,
        depth: 0, hasChildren: false, expanded: false, loadingKids: false, childCount: n.dir ? (n.childCount || 0) : 0,
      };
    };

    (async () => {
      setListLoading(true);
      try {
        let newRows = [];
        let info = null;
        const q = query.trim();

        if (tab === 'tree') {
          if (q) {
            const hints = toBackendHints(parsed, nowMs);
            const flags = 1 | 2 | (searchPath ? 4 : 0) | 16;
            const res = await backend.search({
              substring: hints.substring, extension: hints.extension, categoryMask: 0, scope: 0xFFFFFFFF,
              flags, sortMode: 0, maxResults: 1000, offset: 0,
              minSize: hints.minSize, maxSize: hints.maxSize, maxMtime: hints.maxMtimeMs,
            });
            const items = ((res && res.items) || []).filter((n) => matchesQuery(n, parsed, { searchPath, nowMs }));
            newRows = items.map((n) => mkNodeRow(n, { sub: searchPath ? '' : dirOf(n.path) }));
            info = (<><b>{formatCount(items.length)}</b>개 결과 {parsed.advanced && chips.map((c) => <span className="qchip" key={c}>{c}</span>)} · {searchPath ? '경로' : '이름'} 검색</>);
          } else {
            newRows = []; // 제자리 트리 행은 treeRows 메모가 계산
            info = null;
          }
        } else if (tab === 'big') {
          const hints = toBackendHints(parsed, nowMs);
          const flags = 1 | (searchPath ? 4 : 0) | 16;
          const res = await backend.search({
            substring: hints.substring, extension: hints.extension, categoryMask: 0, scope: 0xFFFFFFFF,
            flags, sortMode: 0, maxResults: 1000, offset: 0,
            minSize: hints.minSize || (q ? 0 : 10 * MB), maxSize: hints.maxSize, maxMtime: hints.maxMtimeMs,
          });
          const items = ((res && res.items) || []).filter((n) => matchesQuery(n, parsed, { searchPath, nowMs }));
          newRows = items.map((n) => mkNodeRow(n, { sub: dirOf(n.path) }));
          info = (<><b>큰 파일</b> {formatCount(items.length)}개{q ? '' : ' · 10 MB 이상'}{parsed.advanced && chips.map((c) => <span className="qchip" key={c}>{c}</span>)} · 전체 기준</>);
        } else if (tab === 'old') {
          const cutoffBase = nowMs - oldDays * 86400000;
          const cutoff = parsed.minAgeDays > 0 ? Math.min(cutoffBase, nowMs - Math.round(parsed.minAgeDays * 86400000)) : cutoffBase;
          const hints = toBackendHints(parsed, nowMs);
          const flags = 1 | (searchPath ? 4 : 0) | 16;
          const res = await backend.search({
            substring: hints.substring, extension: hints.extension, categoryMask: 0, scope: 0xFFFFFFFF,
            flags, sortMode: 0, maxResults: 800, offset: 0,
            minSize: hints.minSize, maxSize: hints.maxSize, maxMtime: cutoff,
          });
          const items = ((res && res.items) || []).filter((n) => (
            n.mtime && n.mtime <= cutoff && matchesQuery(n, parsed, { searchPath, nowMs })
          ));
          newRows = items.map((n) => mkNodeRow(n, {
            sub: dirOf(n.path),
            filesText: ageText(n.mtime, nowMs),
            ageDays: (nowMs - n.mtime) / 86400000,
          }));
          info = (<><b>오래된 파일</b> {oldDaysLabel(oldDays)} 이상 미수정 · {formatCount(items.length)}개 표시 · 크기 내림차순{parsed.advanced && chips.map((c) => <span className="qchip" key={c}>{c}</span>)}</>);
        } else if (tab === 'dup') {
          if (!dupData) {
            newRows = [];
            info = <>중복 탐지 중…</>;
          } else {
            const groups = (dupData.groups || []).map((g) => {
              const wasted = g.files.length > 1 ? g.files.slice(1).reduce((s, f) => s + activeSize(f, sizeMode), 0) : 0;
              const first = g.files[0];
              const groupAct = activeSize({ size: g.size, alloc: first.alloc }, sizeMode);
              const kids = g.files.map((f, idx) => ({
                key: 'f:' + f.path, kind: 'dupfile', path: f.path, name: f.name, title: f.path, sub: dirOf(f.path),
                size: activeSize(f, sizeMode), logicalSize: f.size || 0, allocSize: f.alloc || 0,
                files: null, pct: total > 0 ? (activeSize(f, sizeMode) / total) * 100 : 0,
                dir: false, original: idx === 0, mtime: f.mtime || 0, depth: 1,
                hint: getSafetyHint({ path: f.path, name: f.name, dir: false, flags: f.flags || 0 }),
                filesText: idx === 0 ? '원본 유지' : '사본',
              }));
              return {
                key: 'dg:' + (g.hash || '').slice(0, 16) + ':' + first.path, kind: 'dupgroup', dupGroup: g,
                name: '중복 ' + g.files.length + '개 · ' + formatBytes(groupAct),
                title: first.path, sub: dirOf(first.path), path: '',
                size: groupAct, logicalSize: g.size, allocSize: first.alloc || 0,
                files: g.files.length, wasted, wastedVal: wasted,
                pct: total > 0 ? (groupAct / total) * 100 : 0,
                dir: true, hint: null, _kids: kids, depth: 0,
              };
            });
            groups.sort((a, b) => b.wasted - a.wasted);
            newRows = groups;
            const wastedAll = groups.reduce((s, g) => s + g.wasted, 0);
            info = (<>중복 그룹 <b>{formatCount(groups.length)}</b>개 · 회수 가능 <b>{formatBytes(wastedAll)}</b> · <b>원본 남기고 담기</b>로 사본 일괄 바구니</>);
          }
        } else if (tab === 'diff') {
          if (!diffBase || !diffData) {
            newRows = [];
            info = diffLoading ? <>스냅샷 비교 중…</> : <>기준 스냅샷을 선택하세요</>;
          } else {
            const items = diffData.items || [];
            newRows = items.map((it) => ({
              key: it.key, kind: 'diff', path: it.path, name: it.name, title: it.path, sub: dirOf(it.path),
              size: Math.abs(it.delta), logicalSize: it.currentSize, allocSize: it.currentSize,
              currentSize: it.currentSize, prevSize: it.prevSize, delta: it.delta, deltaVal: it.delta,
              deltaKind: it.kind, deltaText: formatDelta(it.delta), dir: !!it.dir,
              files: null, pct: total > 0 ? Math.min(100, (it.currentSize / total) * 100) : 0,
              mtime: 0, depth: 0,
            }));
            info = (<>기준 <b>{diffBase.name || diffBase.id}</b> 대비 변동 <b>{formatCount(items.length)}</b>건 · 증가 큰 순 · 현재 {formatCount((currentSnap && currentSnap.entries || []).length)}개 항목 추출</>);
          }
        } else if (tab === 'appdata') {
          const all = (appdata && appdata.groups) || [];
          const sub = q.toLowerCase();
          const groups = all.filter((g) => {
            if (parsed.advanced) {
              const entry = {
                name: (g.name || '') + ' ' + (g.publisher || ''),
                path: (g.paths || []).map((p) => p.path).join(' '),
                size: activeSize(g, sizeMode), mtime: 0, dir: true,
              };
              return matchesQuery(entry, parsed, { searchPath: true, nowMs });
            }
            if (!sub) return true;
            if ((g.name || '').toLowerCase().includes(sub)) return true;
            if ((g.publisher || '').toLowerCase().includes(sub)) return true;
            return (g.paths || []).some((p) => String(p.path || '').toLowerCase().includes(sub));
          });
          newRows = groups.map((g) => {
            const paths = g.paths || [];
            const logical = g.size != null ? g.size : paths.reduce((s, p) => s + (p.size || 0), 0);
            const alloc = g.alloc != null ? g.alloc : paths.reduce((s, p) => s + (p.alloc || 0), 0);
            const size = activeSize({ size: logical, alloc }, sizeMode);
            const expanded = expandedGroups.has(g.id);
            const kids = expanded ? paths.map((p) => {
              const pAct = activeSize(p, sizeMode);
              const hint = getSafetyHint({ path: p.path, name: String(p.path || '').split('\\').pop(), dir: true, cat: p.cat || 0 });
              return {
                key: entryKeyForPathItem(p), kind: 'path', pathItem: p, parentKey: 'g:' + g.id,
                name: p.path, title: p.path + (p.note ? ' — ' + p.note : ''), sub: '', path: p.path || '',
                size: pAct, logicalSize: p.size || 0, allocSize: p.alloc || 0, files: null,
                pct: total > 0 ? (pAct / total) * 100 : 0,
                dir: true, safety: p.safety || g.safety || 'caution', cat: p.cat || 0,
                hint, filesText: hint.label, depth: 1, mtime: 0,
              };
            }) : [];
            return {
              key: 'g:' + g.id, kind: 'group', group: g, name: g.name,
              sub: g.publisher || (g.kind === 'orphan' ? '설치 기록 없음' : ''),
              orphan: !!g.orphan, confidence: g.confidence || 'unknown', safety: g.safety || 'caution',
              size, logicalSize: logical, allocSize: alloc, files: paths.length,
              pct: total > 0 ? (size / total) * 100 : 0,
              dir: true, expanded, _kids: kids, depth: 0, mtime: 0,
              hint: getSafetyHint({ path: (paths[0] && paths[0].path) || '', name: g.name, dir: true, cat: (paths[0] && paths[0].cat) || 0 }),
            };
          });
          const orphanCount = groups.filter((g) => g.orphan).length;
          info = (<>앱 <b>{formatCount(groups.length)}</b>개 그룹 · 고아 <b>{formatCount(orphanCount)}</b>개 · Enter 로 경로 펼치기 · 그룹 담기 = 모든 경로</>);
        } else if (tab === 'ext') {
          const sub = q.toLowerCase().replace(/^\./, '');
          const list = extStats.filter((it) => {
            if (parsed.advanced) {
              return matchesQuery({ name: '.' + it.ext, ext: it.ext, size: activeSize(it, sizeMode), mtime: 0 }, parsed, { nowMs });
            }
            return !sub || it.ext.toLowerCase().includes(sub);
          });
          newRows = list.map((it) => {
            const act = activeSize(it, sizeMode);
            return {
              key: 'x:' + it.ext, kind: 'ext', name: '.' + it.ext, ext: it.ext,
              size: act, logicalSize: it.size || 0, allocSize: it.alloc || 0, files: it.count || 0,
              pct: total > 0 ? (act / total) * 100 : 0,
              cat: it.cat | 0, dir: false, color: extColor(it.ext, it.cat | 0), depth: 0, mtime: 0,
            };
          });
          info = (<>확장자 <b>{formatCount(list.length)}</b>개 · 크기순 · Enter/클릭으로 차트 강조</>);
        }

        if (cancelled || token !== listTokenRef.current) return;
        setRawRows(newRows);
        setListInfo(info);
      } catch (e) {
        if (cancelled || token !== listTokenRef.current) return;
        setRawRows([]);
        setListInfo(<span className="err-txt">불러오지 못했습니다: {String(e.message || e)}</span>);
      } finally {
        if (!cancelled && token === listTokenRef.current) setListLoading(false);
      }
    })();
    return () => { cancelled = true; };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [stats, tab, zoomNode, query, parsedSearch, searchPath, expandedGroups, appdata, extStats, dataRev, sizeMode, oldDays, dupData, diffBase, diffData, diffLoading, currentSnap]);

  /* 차트에서 선택한 노드가 트리에서 접혀 있으면 조상 폴더를 펼쳐 행을 드러낸다 */
  useEffect(() => {
    const key = pendingFocusKeyRef.current;
    if (!key) return;
    const idx = rowsRef.current.findIndex((r) => r.key === key);
    if (idx >= 0) {
      pendingFocusKeyRef.current = null;
      setFocusIndex(idx);
    }
  }, [rows]);

  /* ── 폴더(차트 범위) 이동 ── */
  const rebuildPath = useCallback(async (idx) => {
    const backend = backendRef.current;
    const chain = [];
    let cur = idx, guard = 0;
    while (cur != null && cur >= 0 && guard++ < 80) {
      let info;
      try { info = await backend.getNodeInfo(cur); } catch (e) { break; }
      if (!info || info.found === false) break;
      chain.unshift({ i: info.i, name: info.name });
      cur = info.parent;
    }
    if (!chain.length) chain.push({ i: 0, name: volumeRef.current });
    return chain;
  }, []);

  const zoomTo = useCallback(async (idx) => {
    if (idx == null || idx === zoomNodeRef.current) return;
    const backend = backendRef.current;
    if (!backend) return;
    const chain = await rebuildPath(idx);
    const sl = await loadSlices(idx);
    sliceSizeRef.current = (sl.sunburst || sl.treemap)?.size || 0;
    zoomNodeRef.current = idx;
    setSlices(sl);
    setZoomNode(idx);
    setPath(chain);
    setSelectedKey(null); setHoverKey(null); setFocusIndex(0);
    setDataRev((r) => r + 1);
  }, [loadSlices, rebuildPath]);

  const zoomUp = useCallback(() => {
    const p = pathRef.current;
    if (p.length > 1) zoomTo(p[p.length - 2].i);
  }, [zoomTo]);

  /* ── 바구니 ── */
  const toggleBasketRow = useCallback((row) => {
    if (!row || row.kind === 'ext' || row.kind === 'diff') return;
    if (row.kind === 'group') {
      const entries = ((row.group && row.group.paths) || []).map((p) => entryFromPathItem(p, p.safety || row.group.safety));
      if (!entries.length) return;
      setBasket((prev) => {
        const next = new Map(prev);
        const allIn = entries.every((e) => next.has(e.key));
        if (allIn) entries.forEach((e) => next.delete(e.key));
        else entries.forEach((e) => next.set(e.key, e));
        return next;
      });
      return;
    }
    let entry;
    if (row.kind === 'path') entry = entryFromPathItem(row.pathItem, row.safety);
    else if (row.kind === 'dupfile') {
      entry = {
        key: row.key, node: null, name: row.name, path: row.path, dir: false,
        size: row.logicalSize || 0, alloc: row.allocSize || 0, cat: 0,
        safety: toBasketSafety(row.hint && row.hint.level),
      };
    } else {
      entry = entryFromNode(row.node);
      if (entry && row.path && !entry.path) entry.path = row.path;
    }
    if (!entry) return;
    setBasket((prev) => {
      const next = new Map(prev);
      if (next.has(entry.key)) next.delete(entry.key);
      else next.set(entry.key, entry);
      return next;
    });
  }, []);

  const onDupGroupBasket = useCallback((idx) => {
    const row = rowsRef.current[idx];
    if (!row || row.kind !== 'dupgroup' || !row.dupGroup) return;
    const copies = (row.dupGroup.files || []).slice(1);  // 인덱스 0 = 원본 유지
    if (!copies.length) return;
    const entries = copies.map((f) => {
      const hint = getSafetyHint({ path: f.path, name: f.name, dir: false, flags: f.flags || 0 });
      return {
        key: 'f:' + f.path, node: null, name: f.name, path: f.path, dir: false,
        size: f.size || 0, alloc: f.alloc || 0, cat: 0, safety: toBasketSafety(hint.level),
      };
    });
    setBasket((prev) => {
      const next = new Map(prev);
      const allIn = entries.every((e) => next.has(e.key));
      if (allIn) entries.forEach((e) => next.delete(e.key));
      else entries.forEach((e) => next.set(e.key, e));
      return next;
    });
  }, []);

  const removeBasket = useCallback((key) => {
    setBasket((prev) => {
      if (!prev.has(key)) return prev;
      const next = new Map(prev);
      next.delete(key);
      return next;
    });
  }, []);
  const clearBasket = useCallback(() => setBasket(new Map()), []);

  const moveBasketToRecycle = useCallback(async () => {
    const backend = backendRef.current;
    if (!backend || basketBusy || basketRef.current.size === 0) return;
    setBasketBusy(true);
    try {
      const sm = sizeModeRef.current;
      const rawEntries = Array.from(basketRef.current.values());
      const entries = rawEntries.map((e) => ({ ...e, size: activeSize(e, sm) }));
      const withPaths = await Promise.all(entries.map(async (e) => {
        let p = e.path;
        if (!p && e.node != null) { try { p = await backend.getNodePath(e.node); } catch (err) { p = ''; } }
        return { ...e, path: p || '' };
      }));
      const paths = withPaths.map((e) => e.path).filter(Boolean);
      if (!paths.length) { showToast('이동할 경로가 없습니다.', 'warn'); return; }
      const total = entries.reduce((s, e) => s + (e.size || 0), 0);
      const level = combineSafety(entries);
      const msg =
        '선택한 ' + entries.length + '개 항목 (' + formatBytes(total) + ')을 휴지통으로 이동할까요?\n\n' +
        paths.slice(0, 6).map((p) => '• ' + p).join('\n') +
        (paths.length > 6 ? '\n… 외 ' + (paths.length - 6) + '개' : '') +
        '\n\n' + SAFETY_INFO[level].long;
      if (!window.confirm(msg)) return;
      const res = await backend.moveToRecycleBin(paths);
      const moved = res && res.moved != null ? res.moved : 0;
      const failed = (res && res.failed) || [];
      if (moved > 0) {
        showToast('휴지통으로 이동했습니다: ' + moved + '개 (' + formatBytes((res && res.freed) || total) + ')' + (failed.length ? ' · 실패 ' + failed.length + '개' : ''), 'ok', 3400);
      } else {
        showToast('휴지통으로 이동하지 못했습니다.' + (failed.length ? ' (' + failed.length + '개 실패)' : ''), 'err', 3600);
      }
      setBasket(new Map());
      if (moved > 0) {
        if (modeRef.current === 'demo') {
          const statsRes = await backend.getVolumeStats();
          setStats(statsRes);
          setVolumes((prev) => prev.map((v) => (v.name === statsRes.volume ? { ...v, total: statsRes.total ?? v.total, free: statsRes.free ?? v.free } : v)));
          try { const ad = await backend.getAppDataMap(); setAppdata(ad || { groups: [] }); } catch (e) { /* noop */ }
          try { const ex = await backend.getExtensionStats(40); setExtStats((ex && ex.items) || []); } catch (e) { /* noop */ }
          let z = zoomNodeRef.current;
          if (z !== 0) {
            const info = await backend.getNodeInfo(z).catch(() => null);
            if (!info || info.found === false) {
              z = 0; zoomNodeRef.current = 0; setZoomNode(0);
              setPath([{ i: 0, name: statsRes.volume || volumeRef.current }]);
            }
          }
          const sl = await loadSlices(z);
          sliceSizeRef.current = (sl.sunburst || sl.treemap)?.size || statsRes.logical || 0;
          setSlices(sl);
          currentSnapCacheRef.current = { rev: -1, snap: null };
          setDataRev((r) => r + 1);
          await reloadTree();
        } else {
          showToast('변경 사항을 반영하려고 다시 스캔합니다…', 'ok', 2200);
          setTimeout(() => startScan(volumeRef.current), 700);
        }
      }
    } catch (e) {
      showToast('휴지통 이동 실패: ' + e.message, 'err', 4200);
    } finally {
      setBasketBusy(false);
    }
  }, [basketBusy, loadSlices, showToast, startScan, reloadTree]);

  /* ── 시각화 상호작용 ── */
  const onHover = useCallback((info) => {
    if (info.leave || info.key == null) {
      if (hoverKeyRef.current !== null) { hoverKeyRef.current = null; setHoverKey(null); }
      hideTooltip();
      return;
    }
    if (hoverKeyRef.current !== info.key) { hoverKeyRef.current = info.key; setHoverKey(info.key); }
    if (info.node) showTooltip(info.node, info.cx, info.cy);
    else hideTooltip();
  }, [hideTooltip, showTooltip]);

  const onChartClick = useCallback((node, key) => {
    if (!node || !key) { setSelectedKey(null); return; }
    setSelectedKey(key);
    hideTooltip();
    const idx = rowsRef.current.findIndex((r) => r.key === key);
    if (idx >= 0) { setFocusIndex(idx); return; }
    // 트리에서 접혀 있으면 조상 폴더를 펼쳐 드러낸다
    if (node.i != null && tabRef.current === 'tree') {
      pendingFocusKeyRef.current = key;
      (async () => {
        const chain = await rebuildPath(node.i);
        if (!chain || chain.length < 2) return;
        let changed = false;
        const next = new Set(treeExpandedRef.current);
        for (let k = 0; k < chain.length - 1; k++) {
          const anc = chain[k].i;
          if (!next.has(anc)) { next.add(anc); changed = true; }
          if (!treeChildrenRef.current.has(anc)) await ensureTreeChildren(anc);
        }
        if (changed) { treeExpandedRef.current = next; setTreeExpanded(next); }
      })();
    }
  }, [hideTooltip, rebuildPath, ensureTreeChildren]);

  const onChartDblClick = useCallback((node) => {
    if (node && node.dir && !node.other) zoomTo(node.i);
  }, [zoomTo]);

  const onView = useCallback((v) => {
    if (v === 'treemap') perfMark('ds:treemap-click');
    if (v === 'sunburst') perfMark('ds:sunburst-click');
    setView(v);
  }, []);

  const onToggleExt = useCallback((ext) => {
    setHighlightExt((prev) => (prev === ext ? null : ext));
  }, []);

  /* ── 목록 이벤트 ── */
  const onTab = useCallback((t) => {
    setTab(t);
    setFocusIndex(0);
    setSelectedKey(null);
    setSorting(t === 'diff' ? [{ id: 'logical', desc: true }] : [{ id: 'pct', desc: true }]);
  }, []);

  const onSizeMode = useCallback((m) => {
    if (m !== 'logical' && m !== 'alloc') return;
    setSizeMode(m);
    setFocusIndex(0);
    setSelectedKey(null);
  }, []);

  const onRowClick = useCallback((idx) => {
    const row = rowsRef.current[idx];
    if (!row) return;
    setFocusIndex(idx);
    setSelectedKey(row.key);
    if (row.kind === 'ext') {
      setHighlightExt((prev) => (prev === row.ext ? null : row.ext));
    }
  }, []);

  const onRowDblClick = useCallback((idx) => {
    const row = rowsRef.current[idx];
    if (!row) return;
    if (row.kind === 'node' && row.node && row.node.dir) {
      if (row.hasChildren) toggleTreeExpand(row.node.i); // 제자리 펼침/접힘
    } else if (row.kind === 'group') {
      toggleExpandedGroup(row.group.id);
    } else if (row.kind === 'path' && row.pathItem && row.pathItem.i != null) zoomTo(row.pathItem.i);
  }, [zoomTo, toggleTreeExpand, toggleExpandedGroup]);

  const onRowHover = useCallback((idx) => {
    if (idx == null) {
      if (hoverKeyRef.current !== null) { hoverKeyRef.current = null; setHoverKey(null); }
      return;
    }
    const row = rowsRef.current[idx];
    const k = row ? row.key : null;
    if (hoverKeyRef.current !== k) { hoverKeyRef.current = k; setHoverKey(k); }
  }, []);

  const onCaretClick = useCallback((idx) => {
    const row = rowsRef.current[idx];
    if (!row) return;
    if (row.kind === 'node' && row.node && row.node.dir && row.hasChildren) toggleTreeExpand(row.node.i);
    else if (row.kind === 'group') toggleExpandedGroup(row.group.id);
    else if (row.kind === 'path' && row.pathItem && row.pathItem.i != null) zoomTo(row.pathItem.i);
  }, [toggleTreeExpand, toggleExpandedGroup, zoomTo]);

  const onRowBasket = useCallback((idx) => {
    const row = rowsRef.current[idx];
    toggleBasketRow(row);
  }, [toggleBasketRow]);

  const onSortingChange = useCallback((updater) => {
    setSorting((prev) => (typeof updater === 'function' ? updater(prev) : updater));
    setFocusIndex(0);
  }, []);

  /* ── 내보내기 (CSV / JSON) ── */
  const onExport = useCallback(async (format) => {
    const backend = backendRef.current;
    if (!backend) return;
    setExportBusy(true);
    try {
      const expRows = buildExportRows(rowsRef.current, { mode: sizeModeRef.current });
      const st = statsRef.current;
      const fmt = format === 'json' ? 'json' : 'csv';
      const content = fmt === 'json'
        ? rowsToJson(expRows, {
          volume: volumeRef.current, mode: sizeModeRef.current, tab: tabRef.current,
          logicalTotal: st ? st.logical : 0, allocTotal: st ? st.alloc : 0,
        })
        : rowsToCsv(expRows);
      const fileName = exportFileName(volumeRef.current, fmt);
      let res;
      if (typeof backend.saveExport === 'function') res = await backend.saveExport(fmt, fileName, content);
      else if (fmt === 'csv' && typeof backend.exportCsv === 'function') res = await backend.exportCsv(expRows);
      else res = { ok: false, error: '지원되지 않는 내보내기 형식' };
      if (res && res.ok) {
        showToast((fmt === 'json' ? 'JSON' : 'CSV') + ' 내보내기 완료 · ' + formatCount(expRows.length) + '개 항목' + (res.path ? ' → ' + res.path : ''), 'ok', 3400);
      } else if (!(res && res.canceled)) {
        showToast('내보내기 실패' + (res && res.error ? ': ' + res.error : ''), 'err', 3600);
      }
    } catch (e) {
      showToast('내보내기 실패: ' + e.message, 'err', 3600);
    } finally {
      setExportBusy(false);
    }
  }, [showToast]);

  /* ── 브레드크럼(차트 범위) ── */
  const onCrumb = useCallback((idx) => {
    const seg = pathRef.current[idx];
    if (seg && seg.i !== zoomNodeRef.current) zoomTo(seg.i);
  }, [zoomTo]);

  /* ── 검색 ── */
  const onSearchChange = useCallback((v) => setSearch(v), []);
  const onToggleSearchPath = useCallback(() => {
    setSearchPath((p) => !p);
  }, []);
  const onClearSearch = useCallback(() => {
    setSearch(''); setQuery('');
    if (searchRef.current) searchRef.current.focus();
  }, []);
  const onSearchKeyDown = useCallback((e) => {
    if (e.key === 'Enter') { setQuery(search); }
    if (e.key === 'Escape') { e.currentTarget.blur(); }
  }, [search]);

  /* ── 볼륨/재스캔/관리자 ── */
  const onVolumeChange = useCallback((v) => { startScan(v); }, [startScan]);
  const onRescan = useCallback(() => { if (!scanningRef.current) startScan(volumeRef.current); }, [startScan]);
  const onAdmin = useCallback(async () => {
    const backend = backendRef.current;
    if (!backend) return;
    try {
      const res = await backend.restartAsAdmin();
      if (res && res.ok) showToast('관리자 권한으로 다시 실행합니다…', 'ok');
      else showToast(modeRef.current === 'demo' ? '데모 모드에서는 관리자 재실행을 지원하지 않습니다.' : '관리자 재실행을 시작하지 못했습니다.', 'warn');
    } catch (e) { showToast('관리자 재실행 실패: ' + e.message, 'err'); }
  }, [showToast]);
  const onCancelScan = useCallback(() => {
    const backend = backendRef.current;
    if (backend) backend.cancelScan();
  }, []);

  /* ── 분할 리사이저 (상단 목록 ↔ 하단 차트 높이 조절) ── */
  const onSplitDown = useCallback((ev) => {
    ev.preventDefault();
    const box = splitRef.current;
    if (!box) return;
    const move = (e) => {
      const r = box.getBoundingClientRect();
      if (!(r.height > 0)) return;
      const pct = ((e.clientY - r.top) / r.height) * 100;
      setSplitPct(Math.max(25, Math.min(80, Math.round(pct * 10) / 10)));
    };
    const up = () => {
      window.removeEventListener('pointermove', move);
      window.removeEventListener('pointerup', up);
    };
    window.addEventListener('pointermove', move);
    window.addEventListener('pointerup', up);
  }, []);
  const resetSplit = useCallback(() => setSplitPct(DEFAULT_SPLIT), []);

  /* ── 키보드 내비게이션 (ncdu 스타일 + WizTree 펼침) ── */
  useEffect(() => {
    const onKey = (ev) => {
      const t = ev.target;
      const tag = (t && t.tagName) || '';
      const typing = tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || (t && t.isContentEditable);
      const key = ev.key;

      if ((ev.ctrlKey || ev.metaKey) && key.toLowerCase() === 'f') {
        ev.preventDefault();
        if (searchRef.current) { searchRef.current.focus(); searchRef.current.select(); }
        return;
      }
      if (key === 'F5') {
        ev.preventDefault();
        if (!scanningRef.current) startScan(volumeRef.current);
        return;
      }
      if (key === 'Escape') {
        if (typing) { if (t && t.blur) t.blur(); return; }
        if (issuesOpen) { setIssuesOpen(false); return; }
        if (highlightExtRef.current) { setHighlightExt(null); return; }
        if (basketRef.current.size > 0) { setBasket(new Map()); return; }
        if (pathRef.current.length > 1) zoomUp();
        return;
      }
      if (typing) return;
      if (tag === 'BUTTON' && (key === ' ' || key === 'Enter')) return;

      const list = rowsRef.current;
      if (key === 'ArrowDown' || key === 'ArrowUp') {
        if (!list.length) return;
        ev.preventDefault();
        const delta = key === 'ArrowDown' ? 1 : -1;
        const cur = focusIndexRef.current;
        const next = Math.max(0, Math.min(list.length - 1, cur + delta));
        setFocusIndex(next);
        setSelectedKey(list[next].key);
        return;
      }
      if (key === 'Enter' || key === 'ArrowRight') {
        const row = list[focusIndexRef.current];
        if (!row) return;
        ev.preventDefault();
        if (row.kind === 'node' && row.node && row.node.dir && row.hasChildren) {
          if (key === 'ArrowRight' && row.expanded) {
            const nextIdx = focusIndexRef.current + 1;
            if (nextIdx < list.length && (list[nextIdx].depth || 0) > (row.depth || 0)) {
              setFocusIndex(nextIdx);
              setSelectedKey(list[nextIdx].key);
            }
          } else {
            toggleTreeExpand(row.node.i);
          }
        } else if (row.kind === 'group') {
          toggleExpandedGroup(row.group.id);
        } else if (row.kind === 'path' && row.pathItem && row.pathItem.i != null) {
          zoomTo(row.pathItem.i);
        } else if (row.kind === 'ext') setHighlightExt((prev) => (prev === row.ext ? null : row.ext));
        return;
      }
      if (key === 'ArrowLeft' || key === 'Backspace') {
        ev.preventDefault();
        const row = list[focusIndexRef.current];
        if (key === 'ArrowLeft' && row && row.kind === 'node' && row.hasChildren && row.expanded) {
          toggleTreeExpand(row.node.i);
          return;
        }
        if (pathRef.current.length > 1) zoomUp();
        return;
      }
      if (key === 'd' || key === 'D' || key === ' ') {
        const row = list[focusIndexRef.current];
        if (!row) return;
        ev.preventDefault();
        toggleBasketRow(row);
      }
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [onSearchChange, startScan, toggleBasketRow, zoomTo, zoomUp, issuesOpen, toggleTreeExpand, toggleExpandedGroup]);

  /* ── 디버그/측정용 상태 노출 ── */
  if (typeof window !== 'undefined') {
    window.__dsDebug = {
      getState: () => ({
        mode: modeRef.current, scanning: scanningRef.current, tab, view, zoomNode, sizeMode,
        theme, splitPct,
        rowCount: rowsRef.current.length, basketSize: basketRef.current.size,
        focusIndex: focusIndexRef.current, search: query, highlightExt: highlightExtRef.current,
        parsedSearch: describeQuery(parsedSearch),
        oldDays, issuesTotal: issues.total, issuesOpen,
        snapshotCount: snapshots.length, diffBaseId, diffCount: diffData ? diffData.items.length : 0,
        diffTotals: diffData ? diffData.totals : null,
        dupGroupCount: dupData ? dupData.groupCount : 0,
        dupWasted: dupData ? dupData.totalWasted : 0,
        dupMinSize,
        exportLast: (typeof window !== 'undefined' && window.__dsLastExport) || null,
        stats: stats ? { files: stats.files, dirs: stats.dirs, nodes: stats.nodes, logical: stats.logical, alloc: stats.alloc, elapsedMs: stats.elapsedMs, mode: stats.mode } : null,
        activeTotal: stats ? activeSize(stats, sizeMode) : 0,
        path: pathRef.current,
        treeRootLoaded: treeChildrenRef.current.has(0),
        treeParents: treeChildrenRef.current.size,
        treeExpanded: Array.from(treeExpandedRef.current),
        sortId: sorting[0] ? sorting[0].id : null,
        sortDesc: sorting[0] ? !!sorting[0].desc : null,
      }),
      getRows: (n) => rowsRef.current.slice(0, n || 5).map((r) => ({
        kind: r.kind, name: r.name, path: r.path, size: r.size, depth: r.depth,
        hasChildren: r.hasChildren, expanded: r.expanded, delta: r.delta, deltaKind: r.deltaKind,
      })),
    };
  }

  let extras = null;
  if (tab === 'old') {
    const fr = rows[focusIndex] || rows[0];
    extras = (
      <OldExtras
        days={oldDays}
        onDaysChange={(d) => { setOldDays(d); setFocusIndex(0); setSelectedKey(null); }}
        hist={ageHist}
        hint={fr && fr.hint ? fr.hint : null}
        focusName={fr ? fr.name : ''}
        focusPath={fr ? fr.path : ''}
        sizeMode={sizeMode}
      />
    );
  } else if (tab === 'diff') {
    extras = (
      <DiffExtras
        snapshots={snapshots}
        baseId={diffBaseId}
        onBaseChange={(id) => { setDiffBaseId(id); setFocusIndex(0); setSelectedKey(null); }}
        onSave={onSnapshotSave}
        onDelete={onSnapshotDelete}
        saving={snapBusy}
        diff={diffData}
        currentInfo={currentSnap ? snapshotMeta(currentSnap) : null}
        loading={diffLoading}
      />
    );
  } else if (tab === 'dup') {
    extras = (
      <DupExtras
        minSize={dupMinSize}
        onMinSizeChange={(v) => { setDupMinSize(v); setFocusIndex(0); setSelectedKey(null); }}
        data={dupData}
        loading={dupLoading}
        sizeMode={sizeMode}
      />
    );
  }

  const listLoadingEffective = treeMode ? (!!stats && !treeChildren.has(0)) : listLoading;

  return (
    <div id="app">
      <TopBar
        mode={mode} isAdmin={isAdmin} volumes={volumes} volume={volume}
        onVolumeChange={onVolumeChange} scanning={scanning} stats={stats}
        search={search} onSearchChange={onSearchChange} searchPath={searchPath}
        onToggleSearchPath={onToggleSearchPath} onClearSearch={onClearSearch}
        onSearchKeyDown={onSearchKeyDown}
        searchInputRef={searchRef} onAdmin={onAdmin} onRescan={onRescan}
        sizeMode={sizeMode} onSizeMode={onSizeMode} activeTotal={activeTotal}
        issuesTotal={issues.total} onShowIssues={() => setIssuesOpen(true)}
        onExport={onExport} exportBusy={exportBusy}
        theme={theme} onToggleTheme={onToggleTheme}
      />

      <TabBar
        tab={tab}
        onTab={onTab}
        appdataCount={(appdata && appdata.groups && appdata.groups.length) || 0}
        dupCount={dupData ? dupData.groupCount : 0}
        listInfo={effectiveInfo}
      />

      <main className="main-split" id="workspace" ref={splitRef} style={{ '--split': splitPct + '%' }}>
        <ListPanel
          rows={rows}
          tab={tab}
          listInfo={effectiveInfo}
          loading={listLoadingEffective}
          sorting={sorting}
          onSortingChange={onSortingChange}
          focusIndex={focusIndex}
          selectedKey={selectedKey}
          hoverKey={hoverKey}
          basketKeys={basketKeys}
          onRowClick={onRowClick}
          onRowDblClick={onRowDblClick}
          onRowHover={onRowHover}
          onRowBasket={onRowBasket}
          onCaretClick={onCaretClick}
          onDupGroupBasket={onDupGroupBasket}
          extras={extras}
        />

        <div
          className="split-resizer"
          id="splitResizer"
          role="separator"
          aria-orientation="horizontal"
          aria-label="목록과 차트 높이 조절"
          title="드래그로 목록/차트 높이 조절 · 더블클릭: 56% 초기화"
          onPointerDown={onSplitDown}
          onDoubleClick={resetSplit}
        />

        <ChartPanel
          view={view}
          onView={onView}
          slice={viewSlice}
          stats={stats}
          totalSize={activeTotal}
          sizeMode={sizeMode}
          theme={theme}
          extStats={viewExtStats}
          highlightExt={highlightExt}
          onToggleExt={onToggleExt}
          selectedKey={selectedKey}
          hoverKey={hoverKey}
          onHover={onHover}
          onChartClick={onChartClick}
          onChartDblClick={onChartDblClick}
          onCenterClick={zoomUp}
          path={path}
          onCrumb={onCrumb}
          zoomUp={zoomUp}
        />
      </main>

      <BasketBar
        entries={basketEntries}
        totalSize={basketTotal}
        onRemove={removeBasket}
        onClear={clearBasket}
        onRecycle={moveBasketToRecycle}
        busy={basketBusy}
      />

      <ScanOverlay
        scanning={scanning}
        title={scanTitle}
        sub={scanSub}
        progress={progress}
        onCancel={onCancelScan}
      />

      <IssuesModal
        open={issuesOpen}
        issues={issues}
        isAdmin={isAdmin}
        mode={mode}
        onClose={() => setIssuesOpen(false)}
        onAdmin={() => { setIssuesOpen(false); onAdmin(); }}
      />

      <div id="tooltip" ref={tooltipRef} className="tooltip hidden" role="tooltip" />
      <ToastHost toasts={toasts} />
    </div>
  );
}

function escapeHtml(s) {
  return String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}
