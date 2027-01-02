import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import TopBar from './components/TopBar.jsx';
import ListPanel from './components/ListPanel.jsx';
import ChartPanel from './components/ChartPanel.jsx';
import BasketBar from './components/BasketBar.jsx';
import ScanOverlay from './components/ScanOverlay.jsx';
import ToastHost from './components/ToastHost.jsx';
import { selectBackend } from './bridge.js';
import { perfMark } from './perf.js';
import {
  CAT, GB, MB, combineSafety, colorForNode, extColor, formatBytes, formatCount,
  formatPct, formatSeconds, nodeKey, SAFETY_INFO, modeLabel,
} from './format.js';

/* ────────────────────────────────────────────────────────────────
 * 행 정렬 도우미 (manualSorting — TanStack Table 의 정렬 상태를 받아
 * App 이 rows 순서를 결정하므로 키보드 포커스 인덱스와 순서가 항상 일치)
 * ──────────────────────────────────────────────────────────────── */
function compareRows(a, b, s) {
  const dir = s.desc ? -1 : 1;
  let va, vb;
  if (s.id === 'name') {
    va = String(a.name || '').toLowerCase();
    vb = String(b.name || '').toLowerCase();
    if (va === vb) return 0;
    return va < vb ? -dir : dir;
  }
  va = s.id === 'pct' ? (a.pct || 0) : s.id === 'size' ? (a.size || 0) : (a.files || 0);
  vb = s.id === 'pct' ? (b.pct || 0) : s.id === 'size' ? (b.size || 0) : (b.files || 0);
  if (va === vb) {
    const an = String(a.name || ''), bn = String(b.name || '');
    return an < bn ? -1 : an > bn ? 1 : 0;
  }
  return (va - vb) * dir;
}

function applySorting(raw, sorting, tab) {
  const s = sorting && sorting.length ? sorting[0] : null;
  if (tab === 'appdata') {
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

  const [scanning, setScanning] = useState(false);
  const [scanTitle, setScanTitle] = useState('드라이브 스캔 중…');
  const [scanSub, setScanSub] = useState('');
  const [progress, setProgress] = useState({ percent: 0, itemsScanned: 0, bytesSeen: 0, elapsedMs: 0, path: '' });

  const [tab, setTab] = useState('tree');
  const [view, setView] = useState('sunburst');
  const [zoomNode, setZoomNode] = useState(0);
  const [path, setPath] = useState([{ i: 0, name: 'C:' }]);
  const [slices, setSlices] = useState({ sunburst: null, treemap: null });
  const [extStats, setExtStats] = useState([]);
  const [appdata, setAppdata] = useState({ groups: [] });

  const [rawRows, setRawRows] = useState([]);
  const [listInfo, setListInfo] = useState(null);
  const [listLoading, setListLoading] = useState(false);
  const [sorting, setSorting] = useState([{ id: 'size', desc: true }]);
  const [expandedGroups, setExpandedGroups] = useState(new Set());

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

  const rawRowsMemo = useMemo(() => applySorting(rawRows, sorting, tab), [rawRows, sorting, tab]);
  const rows = rawRowsMemo;
  rowsRef.current = rows;
  focusIndexRef.current = focusIndex;
  basketRef.current = basket;
  hoverKeyRef.current = hoverKey;
  highlightExtRef.current = highlightExt;
  pathRef.current = path;
  modeRef.current = mode;
  volumeRef.current = volume;
  zoomNodeRef.current = zoomNode;

  const basketEntries = useMemo(() => Array.from(basket.values()), [basket]);
  const basketKeys = useMemo(() => new Set(basket.keys()), [basket]);
  const basketTotal = useMemo(() => basketEntries.reduce((s, e) => s + (e.size || 0), 0), [basketEntries]);
  const slice = view === 'sunburst' ? slices.sunburst : slices.treemap;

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
    const color = colorForNode(node);
    let sub;
    if (node.other) sub = node.count + '개 항목 합산';
    else if (node.dir) sub = '폴더 · 파일 ' + formatCount(node.files) + '개' + (node.childCount ? ' · 하위 ' + formatCount(node.childCount) + '개' : '');
    else sub = (node.ext ? '.' + node.ext + ' 파일' : '파일');
    el.innerHTML =
      '<div class="tt-name">' + escapeHtml(node.name) + '</div>' +
      '<div class="tt-size">' + formatBytes(node.size) + '</div>' +
      '<div class="tt-row"><span class="dot" style="background:' + color + '"></span>' + escapeHtml(sub) + '</div>' +
      '<div class="tt-row">현재 범위의 ' + (pct >= 10 ? pct.toFixed(1) : pct.toFixed(2)) + '%' +
      (node.dir && !node.other ? ' · 더블클릭 → 확대' : '') + '</div>';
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
    setTab('tree'); setSorting([{ id: 'size', desc: true }]);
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
    setDataRev((r) => r + 1);
    perfMark('ds:data-ready');
  }, [loadSlices, showToast]);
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

  /* ── 목록 로드 (탭/폴더/검색/스크롤 범위/데이터 변경 시) ── */
  useEffect(() => {
    if (!stats || !backendRef.current) return undefined;
    const backend = backendRef.current;
    const token = ++listTokenRef.current;
    let cancelled = false;
    const key = [tab, zoomNode, query, searchPath, dataRev].join('|');
    const resetFocus = listKeyRef.current !== key;
    if (resetFocus) { listKeyRef.current = key; setFocusIndex(0); setSelectedKey(null); }

    (async () => {
      setListLoading(true);
      try {
        const total = stats.logical || 0;
        let newRows = [];
        let info = null;
        const q = query.trim();

        if (tab === 'tree') {
          if (q) {
            const flags = 1 | 2 | (searchPath ? 4 : 0) | 16;
            const res = await backend.search({
              substring: q, extension: '', categoryMask: 0, scope: 0xFFFFFFFF,
              flags, sortMode: 0, maxResults: 500, offset: 0, minSize: 0, maxSize: 0,
            });
            const items = (res && res.items) || [];
            newRows = items.map((n) => ({
              key: nodeKey(n.i), kind: 'node', node: n, name: n.name, title: n.path || n.name,
              sub: searchPath ? '' : '',
              size: n.size || 0, files: n.dir ? n.files : null,
              pct: total > 0 ? ((n.size || 0) / total) * 100 : 0,
              dir: !!n.dir, color: colorForNode(n),
            }));
            info = (<><b>{formatCount((res && res.total) || items.length)}</b>개 결과 · "{q}" {searchPath ? '(경로)' : '(이름)'} · {formatCount(items.length)}개 표시</>);
          } else {
            const res = await backend.getChildren(zoomNode, 0, 3000, 0);
            const items = (res && res.items) || [];
            const folderTotal = sliceSizeRef.current || (zoomNode === 0 ? total : 0);
            newRows = items.map((n) => ({
              key: nodeKey(n.i), kind: 'node', node: n, name: n.name, title: n.name,
              size: n.size || 0, files: n.dir ? n.files : null,
              pct: folderTotal > 0 ? ((n.size || 0) / folderTotal) * 100 : 0,
              dir: !!n.dir, color: colorForNode(n),
            }));
            const scopeName = pathRef.current.length ? pathRef.current[pathRef.current.length - 1].name : volumeRef.current;
            info = (<><b>{scopeName}</b> 직계 {formatCount(items.length)}개 항목 · Enter/더블클릭으로 진입 · Space/D 바구니</>);
          }
        } else if (tab === 'big') {
          const flags = 1 | (searchPath ? 4 : 0) | 16;
          const res = await backend.search({
            substring: q, extension: '', categoryMask: 0, scope: 0xFFFFFFFF,
            flags, sortMode: 0, maxResults: 500, offset: 0,
            minSize: q ? 0 : 10 * MB, maxSize: 0,
          });
          const items = (res && res.items) || [];
          newRows = items.map((n) => ({
            key: nodeKey(n.i), kind: 'node', node: n, name: n.name, title: n.path || n.name,
            sub: n.path ? String(n.path).replace(/\\[^\\]*$/, '') : '',
            size: n.size || 0, files: n.dir ? n.files : null,
            pct: total > 0 ? ((n.size || 0) / total) * 100 : 0,
            dir: !!n.dir, color: colorForNode(n),
          }));
          info = (<><b>큰 파일</b> {formatCount((res && res.total) || items.length)}개{q ? ` · "${q}"` : ' · 10 MB 이상'} · {formatCount(items.length)}개 표시 · 전체 기준</>);
        } else if (tab === 'appdata') {
          const all = (appdata && appdata.groups) || [];
          const sub = q.toLowerCase();
          const groups = all.filter((g) => {
            if (!sub) return true;
            if ((g.name || '').toLowerCase().includes(sub)) return true;
            if ((g.publisher || '').toLowerCase().includes(sub)) return true;
            return (g.paths || []).some((p) => String(p.path || '').toLowerCase().includes(sub));
          });
          newRows = groups.map((g) => {
            const paths = g.paths || [];
            const size = g.size != null ? g.size : paths.reduce((s, p) => s + (p.size || 0), 0);
            const expanded = expandedGroups.has(g.id);
            const kids = expanded ? paths.map((p) => ({
              key: entryKeyForPathItem(p), kind: 'path', pathItem: p, parentKey: 'g:' + g.id,
              name: p.path, title: p.path + (p.note ? ' — ' + p.note : ''), sub: '',
              size: p.size || 0, files: null,
              pct: total > 0 ? ((p.size || 0) / total) * 100 : 0,
              dir: true, safety: p.safety || g.safety || 'caution', cat: p.cat || 0,
            })) : [];
            return {
              key: 'g:' + g.id, kind: 'group', group: g, name: g.name,
              sub: g.publisher || (g.kind === 'orphan' ? '설치 기록 없음' : ''),
              orphan: !!g.orphan, confidence: g.confidence || 'unknown', safety: g.safety || 'caution',
              size, files: paths.length, pct: total > 0 ? (size / total) * 100 : 0,
              dir: true, expanded, _kids: kids,
            };
          });
          const orphanCount = groups.filter((g) => g.orphan).length;
          info = (<>앱 <b>{formatCount(groups.length)}</b>개 그룹 · 고아 <b>{formatCount(orphanCount)}</b>개 · Enter 로 경로 펼치기 · 그룹 담기 = 모든 경로</>);
        } else if (tab === 'ext') {
          const sub = q.toLowerCase().replace(/^\./, '');
          const list = extStats.filter((it) => !sub || it.ext.toLowerCase().includes(sub));
          newRows = list.map((it) => ({
            key: 'x:' + it.ext, kind: 'ext', name: '.' + it.ext, ext: it.ext,
            size: it.size || 0, files: it.count || 0,
            pct: total > 0 ? ((it.size || 0) / total) * 100 : 0,
            cat: it.cat | 0, dir: false, color: extColor(it.ext, it.cat | 0),
          }));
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
  }, [stats, tab, zoomNode, query, searchPath, expandedGroups, appdata, extStats, dataRev, backendRef]);

  /* ── 폴더 이동 ── */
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
    if (!row || row.kind === 'ext') return;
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
    const entry = row.kind === 'path' ? entryFromPathItem(row.pathItem, row.safety) : entryFromNode(row.node);
    if (!entry) return;
    setBasket((prev) => {
      const next = new Map(prev);
      if (next.has(entry.key)) next.delete(entry.key);
      else next.set(entry.key, entry);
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
      const entries = Array.from(basketRef.current.values());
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
          setDataRev((r) => r + 1);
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
  }, [basketBusy, loadSlices, showToast, startScan]);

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
    if (idx >= 0) setFocusIndex(idx);
  }, [hideTooltip]);

  const onChartDblClick = useCallback((node) => {
    if (node && node.dir && !node.other) zoomTo(node.i);
  }, [zoomTo]);

  const onView = useCallback((v) => {
    if (v === 'treemap') perfMark('ds:treemap-click');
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
    setSorting([{ id: 'size', desc: true }]);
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
    if (row.kind === 'node' && row.node && row.node.dir && !row.node.other) zoomTo(row.node.i);
    else if (row.kind === 'group') {
      setExpandedGroups((prev) => {
        const next = new Set(prev);
        if (next.has(row.group.id)) next.delete(row.group.id); else next.add(row.group.id);
        return next;
      });
    } else if (row.kind === 'path' && row.pathItem && row.pathItem.i != null) zoomTo(row.pathItem.i);
  }, [zoomTo]);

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
    if (row.kind === 'node' && row.node && row.node.dir && !row.node.other) zoomTo(row.node.i);
    else if (row.kind === 'group') {
      setExpandedGroups((prev) => {
        const next = new Set(prev);
        if (next.has(row.group.id)) next.delete(row.group.id); else next.add(row.group.id);
        return next;
      });
    } else if (row.kind === 'path' && row.pathItem && row.pathItem.i != null) zoomTo(row.pathItem.i);
  }, [zoomTo]);

  const onRowBasket = useCallback((idx) => {
    const row = rowsRef.current[idx];
    toggleBasketRow(row);
  }, [toggleBasketRow]);

  const onSortingChange = useCallback((updater) => {
    setSorting((prev) => (typeof updater === 'function' ? updater(prev) : updater));
    setFocusIndex(0);
  }, []);

  /* ── 브레드크럼 ── */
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
      else showToast('관리자 재실행을 시작하지 못했습니다.', 'warn');
    } catch (e) { showToast('관리자 재실행 실패: ' + e.message, 'err'); }
  }, [showToast]);
  const onCancelScan = useCallback(() => {
    const backend = backendRef.current;
    if (backend) backend.cancelScan();
  }, []);

  /* ── 키보드 내비게이션 (ncdu 스타일) ── */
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
        if (row.kind === 'node' && row.node && row.node.dir && !row.node.other) zoomTo(row.node.i);
        else if (row.kind === 'group') {
          setExpandedGroups((prev) => {
            const next = new Set(prev);
            if (next.has(row.group.id)) next.delete(row.group.id); else next.add(row.group.id);
            return next;
          });
        } else if (row.kind === 'path' && row.pathItem && row.pathItem.i != null) zoomTo(row.pathItem.i);
        else if (row.kind === 'ext') setHighlightExt((prev) => (prev === row.ext ? null : row.ext));
        return;
      }
      if (key === 'ArrowLeft' || key === 'Backspace') {
        ev.preventDefault();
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
  }, [onSearchChange, startScan, toggleBasketRow, zoomTo, zoomUp]);

  /* ── 디버그/측정용 상태 노출 ── */
  if (typeof window !== 'undefined') {
    window.__dsDebug = {
      getState: () => ({
        mode: modeRef.current, scanning: scanningRef.current, tab, view, zoomNode,
        rowCount: rowsRef.current.length, basketSize: basketRef.current.size,
        focusIndex: focusIndexRef.current, search: query, highlightExt: highlightExtRef.current,
        stats: stats ? { files: stats.files, dirs: stats.dirs, nodes: stats.nodes, logical: stats.logical, elapsedMs: stats.elapsedMs, mode: stats.mode } : null,
        path: pathRef.current,
      }),
    };
  }

  const scopeLabel = path.length ? path[path.length - 1].name : volume;

  return (
    <div id="app">
      <TopBar
        mode={mode} isAdmin={isAdmin} volumes={volumes} volume={volume}
        onVolumeChange={onVolumeChange} scanning={scanning} stats={stats}
        search={search} onSearchChange={onSearchChange} searchPath={searchPath}
        onToggleSearchPath={onToggleSearchPath} onClearSearch={onClearSearch}
        onSearchKeyDown={onSearchKeyDown}
        searchInputRef={searchRef} onAdmin={onAdmin} onRescan={onRescan}
      />

      <div className="crumbbar" id="crumbbar">
        <span className="crumb-label">위치</span>
        <nav className="breadcrumb" aria-label="현재 경로">
          {path.map((seg, idx) => (
            <React.Fragment key={idx + ':' + seg.i}>
              {idx > 0 && <span className="crumb-sep">›</span>}
              <button
                type="button"
                className={'crumb' + (idx === path.length - 1 ? ' current' : '')}
                data-crumb={idx}
                title={seg.name}
                onClick={() => onCrumb(idx)}
              >{idx === 0 ? (seg.name || volume) : seg.name}</button>
            </React.Fragment>
          ))}
        </nav>
        <button
          type="button"
          className={'btn ghost small' + (path.length <= 1 ? ' hidden' : '')}
          id="zoomUpBtn"
          title="상위 폴더로 (← / Backspace)"
          onClick={zoomUp}
        >↑ 상위로</button>
        <span className="crumb-hint" id="crumbHint">
          ↑↓ 이동 · Enter/→ 진입 · ←/Backspace 상위 · Space/D 바구니
        </span>
      </div>

      <main className="workspace" id="workspace">
        <ListPanel
          rows={rows}
          tab={tab}
          onTab={onTab}
          appdataCount={(appdata && appdata.groups && appdata.groups.length) || 0}
          listInfo={listInfo}
          loading={listLoading}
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
        />

        <ChartPanel
          view={view}
          onView={onView}
          slice={slice}
          stats={stats}
          extStats={extStats}
          highlightExt={highlightExt}
          onToggleExt={onToggleExt}
          selectedKey={selectedKey}
          hoverKey={hoverKey}
          onHover={onHover}
          onChartClick={onChartClick}
          onChartDblClick={onChartDblClick}
          onCenterClick={zoomUp}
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

      <div id="tooltip" ref={tooltipRef} className="tooltip hidden" role="tooltip" />
      <ToastHost toasts={toasts} />
    </div>
  );
}

function escapeHtml(s) {
  return String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}
