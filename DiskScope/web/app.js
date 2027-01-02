/* app.js — DiskScope WebUI 컨트롤러
 *
 *  - 백엔드: WebView2 네이티브 브리지(chrome.webview postMessage) 또는 데모(mock_data.js)
 *    두 백엔드 모두 같은 JSON 모양을 돌려주므로 아래 렌더링 코드는 공용이다.
 *  - 좌측: 스마트 필터 칩 + 탭(폴더 트리 / 파일 목록 / AppData 앱별) + 가상 스크롤
 *  - 우측: TreemapView ↔ SunburstView 토글, 브레드크럼 줌, 확장자 범례 하이라이트
 *  - 하단: 선택 항목이 있을 때만 나타나는 액션 바 (탐색기/복사/CSV/휴지통)
 */
(function () {
  'use strict';
  const DS = window.DS;
  const $ = (id) => document.getElementById(id);
  const esc = DS.escapeHtml;

  // ─────────────────────────────────────────────────────────────────────
  // 네이티브 브리지 (C# MainWindow.xaml.cs 와 postMessage JSON 프로토콜)
  //   JS→C#: { id, cmd, payload }        C#→JS: { id, ok, data } | { id, ok:false, error }
  //   C#→JS 이벤트: { event:'scanProgress', data:{...DsProgress, path} }
  // ─────────────────────────────────────────────────────────────────────
  function createNativeBridge() {
    const webview = window.chrome.webview;
    let nextId = 1;
    const pending = new Map();
    const progressListeners = [];
    webview.addEventListener('message', (ev) => {
      let msg;
      try { msg = typeof ev.data === 'string' ? JSON.parse(ev.data) : ev.data; } catch (e) { return; }
      if (!msg || typeof msg !== 'object') return;
      if (msg.event === 'scanProgress') {
        for (const cb of progressListeners) { try { cb(msg.data || {}); } catch (e) { /* noop */ } }
        return;
      }
      if (msg.id != null && pending.has(msg.id)) {
        const p = pending.get(msg.id);
        pending.delete(msg.id);
        if (msg.ok) p.resolve(msg.data);
        else p.reject(new Error(msg.error || '요청이 실패했습니다.'));
      }
    });
    function call(cmd, payload) {
      return new Promise((resolve, reject) => {
        const id = nextId++;
        pending.set(id, { resolve: resolve, reject: reject });
        try {
          webview.postMessage(JSON.stringify({ id: id, cmd: cmd, payload: payload || {} }));
        } catch (e) {
          pending.delete(id);
          reject(e);
        }
      });
    }
    return {
      mode: 'native', native: true,
      init: () => call('init'),
      listVolumes: () => call('listVolumes'),
      onProgress: (cb) => progressListeners.push(cb),
      scanStart: (vol) => call('scanStart', { volume: vol }),
      cancelScan: () => call('scanCancel'),
      getVolumeStats: () => call('getVolumeStats'),
      getChildren: (parent, offset, limit, sort) => call('getChildren', { parent: parent, offset: offset, limit: limit, sort: sort }),
      search: (q) => call('search', q),
      getTreemapSlice: (node, depth, maxChildren, minFraction) => call('getTreemapSlice', { node: node, depth: depth, maxChildren: maxChildren, minFraction: minFraction }),
      getExtensionStats: (topN) => call('getExtensionStats', { topN: topN }),
      getNodeInfo: (i) => call('getNodeInfo', { node: i }),
      getNodePath: (i) => call('getNodePath', { node: i }),
      getAppDataMap: () => call('getAppDataMap'),
      openInExplorer: (path, select) => call('openInExplorer', { path: path, select: !!select }),
      copyPath: (text) => call('copyPath', { text: text }),
      moveToRecycleBin: (paths) => call('moveToRecycleBin', { paths: paths }),
      exportCsv: (rows) => call('exportCsv', { rows: rows }),
      restartAsAdmin: () => call('restartAsAdmin')
    };
  }

  // ─────────────────────────────────────────────────────────────────────
  // 상태
  // ─────────────────────────────────────────────────────────────────────
  const state = {
    backend: null,
    mode: 'demo',
    isAdmin: false,
    volumes: [],
    volume: 'C:',
    stats: null,
    scanning: false,
    tab: 'tree',
    view: 'treemap',
    filter: 'all',
    search: { text: '', pathMode: false },
    zoomNode: 0,
    path: [{ i: 0, name: 'C:' }],
    slice: null,
    extStats: [],
    sel: new Map(),          // key → entry
    lastSelectedKey: null,
    appdata: null,           // {groups:[...]}
    appdataExpanded: new Set(),
    highlightExt: null,
    flat: null,              // {q, items, total, done, loading}
    loadToken: 0,
    treeExpanded: new Set(),
    treeChildren: new Map(),
    treeRows: []
  };

  const ui = {};
  let treemap = null, sunburst = null, list = null, scanOverlayState = null;
  let searchDebounce = 0;

  // ─────────────────────────────────────────────────────────────────────
  // 가상 스크롤 리스트
  // ─────────────────────────────────────────────────────────────────────
  class VirtualList {
    constructor(viewport, inner, rowHeight) {
      this.viewport = viewport;
      this.inner = inner;
      this.rowHeight = rowHeight;
      this.rows = [];
      this.renderRow = null;
      this.onNearEnd = null;
      this.viewport.addEventListener('scroll', () => {
        this._render();
        if (this.onNearEnd) {
          const v = this.viewport;
          if (v.scrollTop + v.clientHeight >= v.scrollHeight - 320) this.onNearEnd();
        }
      });
      window.addEventListener('resize', () => this._render());
    }
    setRows(rows, renderRow, keepScroll) {
      this.rows = rows || [];
      if (renderRow) this.renderRow = renderRow;
      this.inner.style.height = (this.rows.length * this.rowHeight) + 'px';
      if (!keepScroll) this.viewport.scrollTop = 0;
      this._render();
    }
    refresh() {
      this.inner.style.height = (this.rows.length * this.rowHeight) + 'px';
      this._render();
    }
    _render() {
      if (!this.renderRow) return;
      const st = this.viewport.scrollTop;
      const h = this.viewport.clientHeight || 600;
      const start = Math.max(0, Math.floor(st / this.rowHeight) - 4);
      const end = Math.min(this.rows.length, Math.ceil((st + h) / this.rowHeight) + 4);
      const frag = document.createDocumentFragment();
      for (let i = start; i < end; i++) {
        const div = document.createElement('div');
        div.className = 'vrow';
        div.style.transform = 'translateY(' + (i * this.rowHeight) + 'px)';
        div.dataset.index = String(i);
        this.renderRow(this.rows[i], i, div);
        frag.appendChild(div);
      }
      this.inner.replaceChildren(frag);
      this._first = start; this._last = end;
    }
  }

  // ─────────────────────────────────────────────────────────────────────
  // 작은 UI 도우미
  // ─────────────────────────────────────────────────────────────────────
  function toast(msg, kind, ms) {
    const el = document.createElement('div');
    el.className = 'toast ' + (kind || 'ok');
    el.textContent = msg;
    ui.toastHost.appendChild(el);
    setTimeout(() => {
      el.style.transition = 'opacity .25s';
      el.style.opacity = '0';
      setTimeout(() => el.remove(), 260);
    }, ms || 2800);
  }

  function nodeKey(i) { return 'n' + i; }

  function extBadgeHtml(node) {
    if (node.dir) return '<span class="ficon dir">📁</span>';
    const ext = (node.ext || '');
    const label = (ext ? ext.toUpperCase() : 'FILE').slice(0, 4);
    const color = DS.extColor(ext, node.cat | 0);
    return '<span class="ficon" style="background:' + color + ';color:#08131c">' + esc(label) + '</span>';
  }

  function formatDate(ms) {
    if (!ms) return '';
    try {
      const d = new Date(ms);
      const p = (n) => String(n).padStart(2, '0');
      return d.getFullYear() + '. ' + p(d.getMonth() + 1) + '. ' + p(d.getDate()) + '.';
    } catch (e) { return ''; }
  }

  // ─────────────────────────────────────────────────────────────────────
  // 안전도
  // ─────────────────────────────────────────────────────────────────────
  function entrySafety(e) {
    if (e.safety) return e.safety;
    const c = e.cat | 0;
    if (c & DS.CAT.ORPHAN) return 'caution';
    if (c & (DS.CAT.TEMP | DS.CAT.DEV)) return 'safe';
    if (c & (DS.CAT.APPDATA | DS.CAT.SYSTEM)) return 'caution';
    return 'data';
  }
  const SAFETY_INFO = {
    safe: { label: '안전', title: '캐시·임시 파일 — 삭제해도 앱이 재생성합니다', long: '✓ 안전 — 캐시/임시 (재생성됨)' },
    caution: { label: '주의', title: '앱 데이터·시스템 영역 — 내용을 확인한 뒤 이동하세요', long: '⚠ 주의 — 앱 데이터/시스템 (내용 확인)' },
    data: { label: '사용자 데이터 주의', title: '사용자 데이터일 수 있습니다 — 휴지통으로 이동하면 복구할 수 있습니다', long: '⚠ 사용자 데이터 주의 — 휴지통에서 복구 가능' }
  };
  function combineSafety(entries) {
    let level = 'safe';
    for (const e of entries) {
      const s = entrySafety(e);
      if (s === 'data') return 'data';
      if (s === 'caution') level = 'caution';
    }
    return level;
  }

  // ─────────────────────────────────────────────────────────────────────
  // 브레드크럼
  // ─────────────────────────────────────────────────────────────────────
  function renderBreadcrumb() {
    const parts = [];
    state.path.forEach((seg, idx) => {
      if (idx > 0) parts.push('<span class="crumb-sep">›</span>');
      const cls = idx === state.path.length - 1 ? 'crumb current' : 'crumb';
      const label = idx === 0 ? (seg.name || state.volume) : seg.name;
      parts.push('<button class="' + cls + '" data-crumb="' + idx + '" title="' + esc(label) + '">' + esc(label) + '</button>');
    });
    ui.breadcrumb.innerHTML = parts.join('');
    ui.zoomUpBtn.classList.toggle('hidden', state.path.length <= 1);
  }

  // ─────────────────────────────────────────────────────────────────────
  // 스캔 / 볼륨 로드
  // ─────────────────────────────────────────────────────────────────────
  function populateDrives() {
    ui.driveSelect.innerHTML = state.volumes.map((v) => {
      const used = Math.max(0, (v.total || 0) - (v.free || 0));
      return '<option value="' + esc(v.name) + '">' + esc(v.name) + ' · ' + esc(v.label || '로컬 디스크') + ' (' + esc(v.fs || '') + ') — ' +
        DS.formatBytes(used) + ' 사용 / ' + DS.formatBytes(v.total) + '</option>';
    }).join('');
    ui.driveSelect.value = state.volume;
  }

  function modeLabel(mode) {
    if (mode === 'mft') return '$MFT 직접 스캔';
    if (mode === 'usn') return 'USN 저널';
    if (mode === 'win32') return 'Win32 폴더 순회';
    return '데모 시뮬레이션';
  }

  async function startScan(volume) {
    if (state.scanning) return;
    if (!state.volumes.some((v) => v.name === volume)) volume = state.volumes[0] ? state.volumes[0].name : 'C:';
    state.volume = volume;
    state.scanning = true;
    state.zoomNode = 0;
    state.path = [{ i: 0, name: volume }];
    clearSelection(true);
    state.flat = null;
    state.appdata = null;
    state.treeExpanded.clear();
    state.treeChildren.clear();
    ui.driveSelect.value = volume;
    ui.searchInput.value = '';
    ui.searchClearBtn.classList.add('hidden');
    state.search.text = '';
    state.filter = 'all';
    document.querySelectorAll('.chip').forEach((c) => c.classList.toggle('active', c.dataset.filter === 'all'));

    // 오버레이 표시
    const volMeta = state.volumes.find((v) => v.name === volume);
    ui.scanTitle.textContent = volume + ' 드라이브 스캔 중…';
    ui.scanSub.textContent = state.mode === 'demo'
      ? '데모 모드 — 샘플 트리 스캔 (실제 빌드에서는 NTFS $MFT 직접 파싱)'
      : 'NTFS $MFT 직접 파싱 · 관리자 권한 고속 경로' + (volMeta ? ' · ' + DS.formatBytes(volMeta.total) : '');
    updateScanOverlay({ state: 1, percent: 0, itemsScanned: 0, bytesSeen: 0, elapsedMs: 0, path: volume + '\\' });
    ui.scanOverlay.classList.remove('hidden');

    try {
      await state.backend.scanStart(volume);
    } catch (e) {
      state.scanning = false;
      ui.scanOverlay.classList.add('hidden');
      toast('스캔을 시작하지 못했습니다: ' + e.message, 'err', 4200);
      showEmptyState('스캔을 시작하지 못했습니다');
      return;
    }
  }

  function updateScanOverlay(p) {
    const pct = Math.max(0, Math.min(100, p.percent || 0));
    ui.scanBarFill.style.width = pct + '%';
    ui.scanPercent.textContent = pct + '%';
    ui.scanItems.textContent = DS.formatCount(p.itemsScanned || 0);
    ui.scanBytes.textContent = DS.formatBytes(p.bytesSeen || 0);
    ui.scanElapsed.textContent = ((p.elapsedMs || 0) / 1000).toFixed(1) + '초';
    if (p.path) ui.scanPath.textContent = p.path;
  }

  function onScanProgress(p) {
    if (!state.scanning) return;
    if (p.state === 1) { updateScanOverlay(p); return; }
    if (p.state === 2) {
      updateScanOverlay(p);
      state.scanning = false;
      setTimeout(() => { ui.scanOverlay.classList.add('hidden'); }, 160);
      loadScannedVolume();
      return;
    }
    if (p.state === 3) {
      state.scanning = false;
      ui.scanOverlay.classList.add('hidden');
      toast('스캔을 취소했습니다.', 'warn');
      return;
    }
    if (p.state === 4) {
      state.scanning = false;
      ui.scanOverlay.classList.add('hidden');
      toast('스캔 실패: ' + (p.error || '알 수 없는 오류'), 'err', 5000);
      showEmptyState('스캔에 실패했습니다');
    }
  }

  function showEmptyState(msg) {
    ui.badgeTime.textContent = '—'; ui.badgeFiles.textContent = '—'; ui.badgeSize.textContent = '—';
    ui.listInfo.textContent = msg || '';
    ui.viewTitle.textContent = '';
    ui.legend.innerHTML = '';
    list.setRows([], renderItemRow);
    [treemap, sunburst].forEach((v) => { if (v) { v.setData(null); } });
  }

  async function loadScannedVolume() {
    const stats = await state.backend.getVolumeStats();
    state.stats = stats;
    if (!stats || stats.finalized === false) {
      if (stats && stats.error) toast('스캔 오류: ' + stats.error, 'err', 4500);
      showEmptyState(stats && stats.error ? stats.error : '스캔 결과가 없습니다');
      return;
    }
    state.zoomNode = 0;
    state.path = [{ i: 0, name: stats.volume || state.volume }];
    state.treeExpanded.clear();
    state.treeChildren.clear();
    state.loadToken++;

    const vIdx = state.volumes.findIndex((v) => v.name === state.volume);
    if (vIdx >= 0) {
      state.volumes[vIdx].total = stats.total || state.volumes[vIdx].total;
      state.volumes[vIdx].free = stats.free != null ? stats.free : state.volumes[vIdx].free;
      populateDrives();
    }

    ui.badgeTime.textContent = '⏱ ' + DS.formatSeconds(stats.elapsedMs) + ' · ' + modeLabel(stats.mode);
    ui.badgeTime.title = DS.formatSeconds(stats.elapsedMs) + ' 동안 ' + DS.formatCount(stats.nodes) + '개 노드 (' + modeLabel(stats.mode) + ')';
    ui.badgeFiles.textContent = '파일 ' + DS.formatCount(stats.files);
    ui.badgeFiles.title = '폴더 ' + DS.formatCount(stats.dirs) + '개 · 노드 ' + DS.formatCount(stats.nodes) + '개';
    ui.badgeSize.textContent = '총 ' + DS.formatBytes(stats.logical);
    ui.badgeSize.title = '디스크 할당 ' + DS.formatBytes(stats.alloc);

    // AppData 그룹 (탭 배지 + 고아 태그 반영)
    try {
      state.appdata = await state.backend.getAppDataMap();
      const groups = (state.appdata && state.appdata.groups) || [];
      ui.appdataCount.textContent = String(groups.length);
    } catch (e) {
      state.appdata = { groups: [] };
      ui.appdataCount.textContent = '';
    }

    await refreshAfterDataChange();
    renderBreadcrumb();
  }

  async function refreshAfterDataChange() {
    await Promise.all([refreshSlice(), refreshLegend()]);
    await refreshList();
  }

  // ─────────────────────────────────────────────────────────────────────
  // 우측 시각화
  // ─────────────────────────────────────────────────────────────────────
  async function refreshSlice() {
    if (!state.stats) return;
    const isSun = state.view === 'sunburst';
    // depth: 슬라이스에 포함할 단계 수(root 포함). 가지치기(minFraction)로 화면에 보일 만한 큰 타일만 더 깊이 펼친다.
    const depth = isSun ? 5 : 6;
    const maxChildren = isSun ? 14 : 24;
    const minFraction = isSun ? 0.004 : 0.012;
    let slice;
    try {
      slice = await state.backend.getTreemapSlice(state.zoomNode, depth, maxChildren, minFraction);
    } catch (e) {
      toast('시각화 데이터를 불러오지 못했습니다: ' + e.message, 'err');
      return;
    }
    if (!slice || slice.error) { slice = null; }
    state.slice = slice;
    const view = isSun ? sunburst : treemap;
    if (!view) return;
    view.resize();
    view.setData(slice);
    const hasKids = !!(slice && slice.children && slice.children.length && slice.size > 0);
    ui.canvasEmpty.classList.toggle('hidden', hasKids);
    ui.canvasEmpty.textContent = slice ? (slice.size > 0 ? '이 폴더는 비어 있습니다' : '표시할 항목이 없습니다') : '데이터가 없습니다';

    if (slice) {
      const root = state.stats;
      const share = root.logical > 0 ? (slice.size / root.logical * 100) : 0;
      const shareTxt = share >= 99.5 ? '' : ' · 전체의 ' + (share >= 10 ? share.toFixed(1) : share.toFixed(2)) + '%';
      ui.viewTitle.innerHTML = '<b>' + esc(slice.name) + '</b> · ' + DS.formatBytes(slice.size) + shareTxt +
        (slice.dir ? ' · ' + DS.formatCount(slice.files) + '개 파일' : '');
    } else {
      ui.viewTitle.textContent = '';
    }
  }

  async function refreshLegend() {
    let res;
    try { res = await state.backend.getExtensionStats(9); } catch (e) { return; }
    const items = (res && res.items) || [];
    state.extStats = items;
    const chips = items.map((it) =>
      '<button class="legend-item' + (state.highlightExt === it.ext ? ' active' : '') + '" data-ext="' + esc(it.ext) + '" title="' +
      esc('.' + it.ext + ' · ' + DS.formatCount(it.count) + '개 · ' + DS.formatBytes(it.size) + ' — 클릭하면 강조') + '">' +
      '<span class="dot" style="background:' + DS.extColor(it.ext, it.cat | 0) + '"></span>' +
      '<span class="lname">.' + esc(it.ext) + '</span><span class="lsize">' + DS.formatBytes(it.size) + '</span></button>').join('');
    ui.legend.innerHTML = '<span class="legend-label">확장자</span>' + chips +
      (items.length ? '<span class="legend-sep"></span><span class="legend-note">클릭 → 해당 확장자만 강조</span>' : '');
  }

  function applyHighlightExt(ext) {
    state.highlightExt = ext || null;
    treemap.setHighlightExt(state.highlightExt);
    sunburst.setHighlightExt(state.highlightExt);
    document.querySelectorAll('.legend-item').forEach((el) => el.classList.toggle('active', el.dataset.ext === state.highlightExt));
  }

  function switchView(view) {
    if (view === state.view) return;
    state.view = view;
    document.querySelectorAll('#viewToggle .seg').forEach((b) => b.classList.toggle('active', b.dataset.view === view));
    const isSun = view === 'sunburst';
    treemap.setEnabled(!isSun);
    sunburst.setEnabled(isSun);
    ui.crumbHint.textContent = isSun
      ? '가운데 원 클릭 = 상위 폴더 · 더블클릭 = 확대'
      : '클릭 = 선택 · 더블클릭 = 확대 · Esc = 상위 폴더';
    refreshSlice();
  }

  // ─────────────────────────────────────────────────────────────────────
  // 툴팁
  // ─────────────────────────────────────────────────────────────────────
  function showTooltip(node, entry, cx, cy) {
    if (!node) { ui.tooltip.classList.add('hidden'); return; }
    const rootSize = state.slice ? state.slice.size : 0;
    const pct = rootSize > 0 ? (node.size / rootSize * 100) : 0;
    const color = DS.colorForNode(node);
    let sub;
    if (node.other) sub = node.count + '개 항목 합산';
    else if (node.dir) sub = '폴더 · 파일 ' + DS.formatCount(node.files) + '개' + (node.childCount ? ' · 하위 ' + DS.formatCount(node.childCount) + '개' : '');
    else sub = (node.ext ? '.' + node.ext + ' 파일' : '파일');
    ui.tooltip.innerHTML =
      '<div class="tt-name">' + esc(node.name) + '</div>' +
      '<div class="tt-size">' + DS.formatBytes(node.size) + '</div>' +
      '<div class="tt-row"><span class="dot" style="background:' + color + '"></span>' + esc(sub) + '</div>' +
      '<div class="tt-row">현재 범위의 ' + (pct >= 10 ? pct.toFixed(1) : pct.toFixed(2)) + '%' +
      (node.dir && !node.other ? ' · 더블클릭 → 확대' : '') + '</div>';
    ui.tooltip.classList.remove('hidden');
    const tw = ui.tooltip.offsetWidth || 240, th = ui.tooltip.offsetHeight || 80;
    let x = cx + 16, y = cy + 16;
    if (x + tw > window.innerWidth - 8) x = cx - tw - 12;
    if (y + th > window.innerHeight - 8) y = cy - th - 12;
    ui.tooltip.style.left = Math.max(6, x) + 'px';
    ui.tooltip.style.top = Math.max(6, y) + 'px';
  }

  // ─────────────────────────────────────────────────────────────────────
  // 선택 / 액션 바
  // ─────────────────────────────────────────────────────────────────────
  function entryFromNode(n) {
    return {
      key: nodeKey(n.i), node: n.i, name: n.name, path: n.path || null, dir: !!n.dir,
      size: n.size || 0, alloc: n.alloc || 0, cat: n.cat || 0, safety: null
    };
  }

  function ensurePaths() {
    for (const e of state.sel.values()) {
      if (e.path == null && e.node != null) {
        e.pathLoading = true;
        state.backend.getNodePath(e.node).then((p) => {
          e.path = p || '';
          e.pathLoading = false;
          updateActionNames();
        }).catch(() => { e.pathLoading = false; });
      }
    }
  }

  function updateSelectionUI() {
    const entries = Array.from(state.sel.values());
    const count = entries.length;
    ui.actionBar.classList.toggle('hidden', count === 0);
    if (count === 0) {
      treemap.setSelected(null); sunburst.setSelected(null);
      list.refresh();
      return;
    }
    const total = entries.reduce((s, e) => s + (e.size || 0), 0);
    ui.actionCount.textContent = count + '개 선택';
    ui.actionSize.textContent = DS.formatBytes(total);
    const level = combineSafety(entries);
    const info = SAFETY_INFO[level];
    ui.actionSafety.className = 'safety-badge ' + level;
    ui.actionSafety.textContent = info.long;
    ui.actionSafety.title = info.title;
    updateActionNames();
    ui.btnExplorer.disabled = count !== 1;
    ui.btnCopyPath.disabled = count === 0;
    ui.btnExport.disabled = count === 0;
    ui.btnRecycle.disabled = count === 0;

    const singleKey = count === 1 ? entries[0].key : null;
    treemap.setSelected(singleKey);
    sunburst.setSelected(singleKey);
    list.refresh();
  }

  function updateActionNames() {
    const entries = Array.from(state.sel.values());
    if (!entries.length) return;
    const names = entries.slice(0, 3).map((e) => e.name).join(', ');
    ui.actionNames.textContent = entries.length > 3 ? names + ' 외 ' + (entries.length - 3) + '개' : names;
    ui.actionNames.title = entries.map((e) => e.path || e.name).join('\n');
  }

  function clearSelection(silent) {
    if (state.sel.size === 0) return;
    state.sel.clear();
    state.lastSelectedKey = null;
    if (!silent) updateSelectionUI();
  }

  function selectNodeByItem(node, additive) {
    if (!node || node.other) return;
    const key = nodeKey(node.i);
    if (additive) {
      if (state.sel.has(key)) state.sel.delete(key);
      else state.sel.set(key, entryFromNode(node));
    } else {
      if (state.sel.size === 1 && state.sel.has(key)) { /* 같은 항목 재클릭: 유지 */ }
      else { state.sel.clear(); state.sel.set(key, entryFromNode(node)); }
    }
    state.lastSelectedKey = state.sel.has(key) ? key : (state.sel.size ? Array.from(state.sel.keys())[state.sel.size - 1] : null);
    updateSelectionUI();
    ensurePaths();
  }

  function entryKeyForPathItem(item) {
    return item.i != null ? nodeKey(item.i) : 'p:' + item.path;
  }
  function entryFromPathItem(item, safety) {
    return {
      key: entryKeyForPathItem(item), node: item.i != null ? item.i : null, name: item.path.split('\\').pop() || item.path,
      path: item.path, dir: true, size: item.size || 0, alloc: item.alloc || 0, cat: 0, safety: safety || item.safety || 'caution'
    };
  }

  function selectGroup(group, additive) {
    const keys = group.paths.map(entryKeyForPathItem);
    const allIn = keys.every((k) => state.sel.has(k));
    if (!additive) state.sel.clear();
    if (additive && allIn) {
      keys.forEach((k) => state.sel.delete(k));
    } else {
      group.paths.forEach((it) => {
        const e = entryFromPathItem(it, it.safety);
        state.sel.set(e.key, e);
      });
    }
    state.lastSelectedKey = keys.length ? keys[keys.length - 1] : null;
    updateSelectionUI();
  }

  function selectPathItem(group, item, additive) {
    const e = entryFromPathItem(item, item.safety);
    if (additive) {
      if (state.sel.has(e.key)) state.sel.delete(e.key); else state.sel.set(e.key, e);
    } else {
      state.sel.clear(); state.sel.set(e.key, e);
    }
    state.lastSelectedKey = state.sel.has(e.key) ? e.key : null;
    updateSelectionUI();
  }

  // ─────────────────────────────────────────────────────────────────────
  // 좌측 리스트
  // ─────────────────────────────────────────────────────────────────────
  function currentFilterQuery() {
    const text = state.search.text.trim();
    const q = {
      substring: text, extension: '', categoryMask: 0, scope: state.zoomNode,
      flags: 0, sortMode: 0, maxResults: 200, offset: 0, minSize: 0, maxSize: 0
    };
    if (state.search.pathMode) q.flags |= 4;  // DS_SEARCH_MATCH_PATH
    switch (state.filter) {
      case 'big': q.minSize = DS.GB; break;
      case 'installer': q.categoryMask = DS.CAT.INSTALLER | DS.CAT.DISKIMAGE; break;
      case 'temp': q.categoryMask = DS.CAT.TEMP; break;
      case 'devcache': q.categoryMask = DS.CAT.DEV; break;
      case 'orphan': q.categoryMask = DS.CAT.ORPHAN; break;
      default: break;
    }
    return q;
  }

  function isFiltering() {
    return state.filter !== 'all' || state.search.text.trim() !== '';
  }

  function chipLabel() {
    const map = { big: '> 1 GB', installer: '설치파일', temp: '임시/캐시', devcache: '개발 캐시', orphan: '고아 AppData' };
    return map[state.filter] || '';
  }

  function scopeName() {
    return state.path.length ? state.path[state.path.length - 1].name : state.volume;
  }

  function showListLoading(on) {
    ui.listLoading.classList.toggle('hidden', !on);
  }

  async function refreshList() {
    if (!state.stats) return;
    const token = ++state.loadToken;
    state.flat = null;
    if (state.tab === 'appdata') { renderAppDataList(); return; }
    if (state.tab === 'tree' && !isFiltering()) { await renderTreeTab(token); return; }
    await startFlatSearch(token);
  }

  // ---- 폴더 트리 탭 (지연 확장) ----
  async function renderTreeTab(token) {
    const root = state.zoomNode;
    if (!state.treeChildren.has(root)) {
      showListLoading(true);
      try {
        const res = await state.backend.getChildren(root, 0, 3000, 0);
        state.treeChildren.set(root, res.items || []);
      } catch (e) {
        toast('폴더 목록을 불러오지 못했습니다: ' + e.message, 'err');
        state.treeChildren.set(root, []);
      }
      showListLoading(false);
    }
    if (token !== state.loadToken) return;
    rebuildTreeRows();
    list.setRows(state.treeRows, renderTreeRow);
    const count = (state.treeChildren.get(root) || []).length;
    ui.listInfo.innerHTML = '<b>' + esc(scopeName()) + '</b> 직계 ' + count + '개 항목 · 크기순 · ▶ 로 하위 폴더 펼치기';
  }

  function rebuildTreeRows() {
    const out = [];
    const walk = (items, depth) => {
      for (const n of items) {
        const expanded = n.dir && state.treeExpanded.has(n.i);
        out.push({ type: 'tree', node: n, depth: depth, expanded: expanded });
        if (expanded && state.treeChildren.has(n.i)) walk(state.treeChildren.get(n.i), depth + 1);
      }
    };
    walk(state.treeChildren.get(state.zoomNode) || [], 0);
    state.treeRows = out;
  }

  function renderTreeRow(row, i, div) {
    const n = row.node;
    const hasKids = n.dir && n.childCount > 0;
    div.innerHTML =
      '<span class="caret' + (hasKids ? (row.expanded ? ' open' : '') : ' none') + '" data-act="toggle">▶</span>' +
      extBadgeHtml(n) +
      '<span class="rname">' + esc(n.name) + '</span>' +
      (n.dir && n.files ? '<span class="rmeta">' + DS.formatCount(n.files) + '개</span>' : '') +
      '<span class="rsize">' + DS.formatBytes(n.size) + '</span>';
    div.style.paddingLeft = (8 + row.depth * 15) + 'px';
    div.classList.toggle('selected', state.sel.has(nodeKey(n.i)));
  }

  async function toggleTreeRow(row) {
    const n = row.node;
    if (!n.dir || !n.childCount) return;
    const idx = n.i;
    if (state.treeExpanded.has(idx)) {
      state.treeExpanded.delete(idx);
      rebuildTreeRows();
      list.setRows(state.treeRows, renderTreeRow, true);
      return;
    }
    state.treeExpanded.add(idx);
    if (!state.treeChildren.has(idx)) {
      try {
        const res = await state.backend.getChildren(idx, 0, 2000, 0);
        state.treeChildren.set(idx, res.items || []);
      } catch (e) {
        toast('하위 폴더를 불러오지 못했습니다: ' + e.message, 'err');
        state.treeChildren.set(idx, []);
      }
    }
    rebuildTreeRows();
    list.setRows(state.treeRows, renderTreeRow, true);
  }

  // ---- 평면 검색 결과(파일 목록 / 필터 결과) ----
  async function startFlatSearch(token) {
    const q = currentFilterQuery();
    q.flags |= 1;  // files
    if (state.tab === 'tree') q.flags |= 2;  // 필터 결과는 폴더도 포함
    state.flat = { q: q, items: [], total: 0, done: false, loading: false, token: token };
    showListLoading(true);
    await loadFlatPage(true);
  }

  async function loadFlatPage(first) {
    const f = state.flat;
    if (!f || f.done || f.loading || f.token !== state.loadToken) return;
    f.loading = true;
    showListLoading(true);
    const q = Object.assign({}, f.q, { offset: f.items.length, maxResults: 200 });
    try {
      const res = await state.backend.search(q);
      if (f.token !== state.loadToken) return;
      f.total = res.total || 0;
      const items = res.items || [];
      f.items = f.items.concat(items);
      f.done = items.length === 0 || f.items.length >= f.total;
    } catch (e) {
      toast('검색 실패: ' + e.message, 'err');
      f.done = true;
    } finally {
      f.loading = false;
      showListLoading(false);
    }
    if (f.token !== state.loadToken) return;
    applyFlatRows(first);
    updateFlatInfo();
  }

  function applyFlatRows(resetScroll) {
    const f = state.flat;
    if (!f) return;
    const rows = f.items.map((n) => ({ type: 'item', node: n }));
    list.setRows(rows, renderItemRow, !resetScroll);
  }

  function updateFlatInfo() {
    const f = state.flat;
    if (!f) return;
    const bits = [];
    bits.push('<b>' + DS.formatCount(f.total) + '</b>개 결과');
    if (state.filter !== 'all') bits.push('<span class="info-pill">' + esc(chipLabel()) + '</span>');
    if (state.search.text.trim()) bits.push('"' + esc(state.search.text.trim()) + '" ' + (state.search.pathMode ? '(경로)' : '(이름)'));
    bits.push(esc(scopeName()) + ' 기준 · 큰 것부터');
    if (state.tab === 'files' && !isFiltering()) bits.unshift('<b>' + esc(scopeName()) + '</b> 아래 파일');
    ui.listInfo.innerHTML = bits.join(' · ');
  }

  function renderItemRow(row, i, div) {
    const n = row.node;
    div.innerHTML =
      extBadgeHtml(n) +
      '<span class="rname">' + esc(n.name) + '</span>' +
      (n.dir && n.files ? '<span class="rmeta">' + DS.formatCount(n.files) + '개 파일</span>' : '') +
      '<span class="rsize">' + DS.formatBytes(n.size) + '</span>';
    div.classList.toggle('selected', state.sel.has(nodeKey(n.i)));
  }

  // ---- AppData 앱별 탭 ----
  function renderAppDataList() {
    const all = (state.appdata && state.appdata.groups) || [];
    const sub = state.search.text.trim().toLowerCase();
    const rows = [];
    let shownGroups = 0, orphanCount = 0;
    for (const g of all) {
      if (g.orphan) orphanCount++;
      let paths = g.paths || [];
      // 필터 칩: 경로 단위로 적용
      if (state.filter === 'orphan') { if (!g.orphan) continue; }
      else if (state.filter === 'big') { paths = paths.filter((p) => p.size >= DS.GB); if (!paths.length) continue; }
      else if (state.filter === 'temp') { paths = paths.filter((p) => (p.cat & DS.CAT.TEMP) || p.safety === 'safe' || true); }
      if (sub) {
        const inName = (g.name || '').toLowerCase().indexOf(sub) >= 0 || (g.publisher || '').toLowerCase().indexOf(sub) >= 0;
        const hitPaths = paths.filter((p) => p.path.toLowerCase().indexOf(sub) >= 0);
        if (!inName && !hitPaths.length) continue;
      }
      if (state.tab === 'appdata' && state.filter === 'orphan' && !g.orphan) continue;
      shownGroups++;
      const expanded = state.appdataExpanded.has(g.id);
      rows.push({ type: 'group', group: g, expanded: expanded, paths: paths });
      if (expanded) for (const p of paths) rows.push({ type: 'path', group: g, item: p });
    }
    list.setRows(rows, renderAppDataRow);
    const bits = ['앱 <b>' + shownGroups + '</b>개 그룹'];
    if (state.filter === 'orphan') bits.push('<span class="info-pill">고아 AppData</span>');
    bits.push('고아 <b>' + orphanCount + '</b>개 · 그룹을 클릭하면 전체 선택');
    ui.listInfo.innerHTML = bits.join(' · ');
  }

  function renderAppDataRow(row, i, div) {
    if (row.type === 'group') {
      const g = row.group;
      const allSel = g.paths.length > 0 && g.paths.every((p) => state.sel.has(entryKeyForPathItem(p)));
      div.className = 'vrow group-head' + (allSel ? ' selected' : '');
      const initial = (g.name || '?').trim().charAt(0).toUpperCase();
      const safety = g.safety || 'caution';
      const confLabel = { exact: '정확', inferred: '추정', unknown: '미상' }[g.confidence] || g.confidence;
      div.innerHTML =
        '<span class="caret' + (row.expanded ? ' open' : '') + '" data-act="grp-toggle">▶</span>' +
        '<span class="grp-ico' + (g.orphan ? ' orphan' : '') + '">' + esc(initial) + '</span>' +
        '<span class="rname">' + esc(g.name) +
        (g.orphan ? ' <span class="badge-orphan">고아</span>' : '') +
        ' <span class="badge-conf ' + esc(g.confidence || 'unknown') + '">' + esc(confLabel) + '</span>' +
        '<span class="sub">' + esc(g.publisher || (g.kind === 'orphan' ? '설치 기록 없음' : '')) + (g.ruleId ? ' · rule:' + esc(g.ruleId) : '') + '</span></span>' +
        '<span class="safety-dot ' + esc(safety) + '" title="' + esc((SAFETY_INFO[safety] || SAFETY_INFO.caution).title) + '"></span>' +
        '<span class="rmeta">' + g.folderCount + '개 경로</span>' +
        '<span class="rsize">' + DS.formatBytes(row.paths.reduce((s, p) => s + p.size, 0)) + '</span>';
      return;
    }
    const p = row.item;
    const e = entryFromPathItem(p, p.safety);
    div.className = 'vrow path-row' + (state.sel.has(e.key) ? ' selected' : '');
    const safety = p.safety || 'caution';
    div.innerHTML =
      '<span class="safety-dot ' + esc(safety) + '" title="' + esc((SAFETY_INFO[safety] || SAFETY_INFO.caution).title) + '"></span>' +
      '<span class="rname" title="' + esc(p.path + (p.note ? ' — ' + p.note : '')) + '">' + esc(p.path) + '</span>' +
      '<span class="rsize">' + DS.formatBytes(p.size) + '</span>';
  }

  // ─────────────────────────────────────────────────────────────────────
  // 목록 클릭 위임
  // ─────────────────────────────────────────────────────────────────────
  function onListClick(ev) {
    const rowEl = ev.target.closest('.vrow');
    if (!rowEl) return;
    const idx = Number(rowEl.dataset.index);
    const row = list.rows[idx];
    if (!row) return;
    const additive = ev.ctrlKey || ev.metaKey || ev.shiftKey;

    if (row.type === 'tree') {
      if (ev.target.closest('[data-act="toggle"]')) { toggleTreeRow(row); return; }
      selectNodeByItem(row.node, additive);
      return;
    }
    if (row.type === 'item') {
      selectNodeByItem(row.node, additive);
      return;
    }
    if (row.type === 'group') {
      if (ev.target.closest('[data-act="grp-toggle"]')) {
        const id = row.group.id;
        if (state.appdataExpanded.has(id)) state.appdataExpanded.delete(id); else state.appdataExpanded.add(id);
        renderAppDataList();
        return;
      }
      selectGroup(row.group, additive);
      return;
    }
    if (row.type === 'path') {
      selectPathItem(row.group, row.item, additive);
    }
  }

  function onListDblClick(ev) {
    const rowEl = ev.target.closest('.vrow');
    if (!rowEl) return;
    const row = list.rows[Number(rowEl.dataset.index)];
    if (!row) return;
    if ((row.type === 'tree' || row.type === 'item') && row.node && row.node.dir && !row.node.other) {
      zoomTo(row.node.i);
    }
  }

  // ─────────────────────────────────────────────────────────────────────
  // 줌 / 브레드크럼
  // ─────────────────────────────────────────────────────────────────────
  async function rebuildPath(idx) {
    const chain = [];
    let cur = idx, guard = 0;
    while (cur != null && cur >= 0 && guard++ < 80) {
      let info;
      try { info = await state.backend.getNodeInfo(cur); } catch (e) { break; }
      if (!info || info.found === false) break;
      chain.unshift({ i: info.i, name: info.name });
      cur = info.parent;
    }
    if (!chain.length) chain.push({ i: 0, name: state.volume });
    state.path = chain;
  }

  async function zoomTo(idx) {
    if (idx === state.zoomNode) return;
    state.zoomNode = idx;
    await rebuildPath(idx);
    state.treeExpanded.clear();
    state.treeChildren.clear();
    renderBreadcrumb();
    clearSelection();
    await refreshSlice();
    await refreshList();
  }

  function zoomUp() {
    if (state.path.length <= 1) return;
    const parent = state.path[state.path.length - 2];
    zoomTo(parent.i);
  }

  // ─────────────────────────────────────────────────────────────────────
  // 액션
  // ─────────────────────────────────────────────────────────────────────
  async function selectedEntriesWithPaths() {
    const entries = Array.from(state.sel.values());
    await Promise.all(entries.map(async (e) => {
      if (e.path == null && e.node != null) {
        try { e.path = await state.backend.getNodePath(e.node); } catch (err) { e.path = ''; }
      }
    }));
    return entries;
  }

  async function actionOpenExplorer() {
    const entries = await selectedEntriesWithPaths();
    if (entries.length !== 1) return;
    const e = entries[0];
    if (!e.path) { toast('경로를 확인하지 못했습니다.', 'err'); return; }
    try {
      const res = await state.backend.openInExplorer(e.path, !e.dir);
      if (res && res.ok) toast((res.simulated ? '데모 모드: ' : '') + '탐색기에서 열었습니다 — ' + e.path, 'ok', 2600);
      else toast('탐색기를 열지 못했습니다.', 'err');
    } catch (err) { toast('탐색기를 열지 못했습니다: ' + err.message, 'err'); }
  }

  async function actionCopyPath() {
    const entries = await selectedEntriesWithPaths();
    if (!entries.length) return;
    const text = entries.map((e) => e.path || e.name).join('\r\n');
    try {
      const res = await state.backend.copyPath(text);
      if (res && res.ok) toast('경로 ' + entries.length + '개를 클립보드에 복사했습니다.', 'ok');
      else toast('클립보드에 복사하지 못했습니다.', 'warn');
    } catch (err) { toast('복사 실패: ' + err.message, 'err'); }
  }

  async function actionExportCsv() {
    const entries = await selectedEntriesWithPaths();
    if (!entries.length) return;
    const rows = entries.map((e) => ({
      name: e.name, path: e.path || '', dir: e.dir, size: e.size, alloc: e.alloc,
      cat: e.cat, safety: entrySafety(e)
    }));
    try {
      const res = await state.backend.exportCsv(rows);
      if (res && res.ok) toast('CSV로 내보냈습니다 (' + (res.count != null ? res.count : rows.length) + '개 항목)' + (res.path ? ' — ' + res.path : ''), 'ok', 3200);
      else if (res && res.canceled) { /* 사용자가 취소 */ }
      else toast('CSV 내보내기에 실패했습니다.', 'err');
    } catch (err) { toast('CSV 내보내기 실패: ' + err.message, 'err'); }
  }

  async function actionRecycle() {
    const entries = await selectedEntriesWithPaths();
    if (!entries.length) return;
    const total = entries.reduce((s, e) => s + (e.size || 0), 0);
    const level = combineSafety(entries);
    const msg =
      '선택한 ' + entries.length + '개 항목 (' + DS.formatBytes(total) + ')을 휴지통으로 이동할까요?\n\n' +
      entries.slice(0, 5).map((e) => '• ' + (e.path || e.name)).join('\n') +
      (entries.length > 5 ? '\n… 외 ' + (entries.length - 5) + '개' : '') +
      '\n\n' + SAFETY_INFO[level].long;
    if (!window.confirm(msg)) return;
    const paths = entries.map((e) => e.path).filter(Boolean);
    if (!paths.length) { toast('이동할 경로가 없습니다.', 'warn'); return; }
    try {
      const res = await state.backend.moveToRecycleBin(paths);
      const moved = res && res.moved != null ? res.moved : 0;
      const failed = (res && res.failed) || [];
      if (moved > 0) toast('휴지통으로 이동했습니다: ' + moved + '개 (' + DS.formatBytes(res.freed || total) + ')' + (failed.length ? ' · 실패 ' + failed.length + '개' : ''), 'ok', 3400);
      else toast('휴지통으로 이동하지 못했습니다.' + (failed.length ? ' (' + failed.length + '개 실패)' : ''), 'err', 3600);
      clearSelection();
      if (state.mode === 'demo') {
        // 데모: 트리에서 제거되었으므로 화면 갱신
        const stats = await state.backend.getVolumeStats();
        state.stats = stats;
        ui.badgeFiles.textContent = '파일 ' + DS.formatCount(stats.files);
        ui.badgeSize.textContent = '총 ' + DS.formatBytes(stats.logical);
        state.appdata = await state.backend.getAppDataMap();
        ui.appdataCount.textContent = String((state.appdata.groups || []).length);
        await refreshAfterDataChange();
      } else {
        // 네이티브: 디스크가 바뀌었으므로 자동 재스캔
        toast('변경 사항을 반영하려고 다시 스캔합니다…', 'ok', 2200);
        setTimeout(() => startScan(state.volume), 700);
      }
    } catch (err) { toast('휴지통 이동 실패: ' + err.message, 'err', 4200); }
  }

  // ─────────────────────────────────────────────────────────────────────
  // 이벤트 바인딩
  // ─────────────────────────────────────────────────────────────────────
  function bindEvents() {
    // 상단
    ui.driveSelect.addEventListener('change', () => { startScan(ui.driveSelect.value); });
    ui.rescanBtn.addEventListener('click', () => { if (!state.scanning) startScan(state.volume); });
    ui.adminBtn.addEventListener('click', async () => {
      try {
        const res = await state.backend.restartAsAdmin();
        if (res && res.ok) toast('관리자 권한으로 다시 실행합니다…', 'ok');
        else toast('관리자 재실행을 시작하지 못했습니다.', 'warn');
      } catch (e) { toast('관리자 재실행 실패: ' + e.message, 'err'); }
    });
    ui.searchInput.addEventListener('input', () => {
      state.search.text = ui.searchInput.value;
      ui.searchClearBtn.classList.toggle('hidden', ui.searchInput.value.length === 0);
      clearTimeout(searchDebounce);
      searchDebounce = setTimeout(onSearchChanged, 150);
    });
    ui.searchInput.addEventListener('keydown', (ev) => {
      if (ev.key === 'Enter') { clearTimeout(searchDebounce); onSearchChanged(); }
    });
    ui.searchClearBtn.addEventListener('click', () => {
      ui.searchInput.value = ''; state.search.text = '';
      ui.searchClearBtn.classList.add('hidden');
      onSearchChanged(); ui.searchInput.focus();
    });
    ui.searchModeBtn.addEventListener('click', () => {
      state.search.pathMode = !state.search.pathMode;
      ui.searchModeBtn.textContent = state.search.pathMode ? '경로' : '이름';
      ui.searchModeBtn.classList.toggle('path', state.search.pathMode);
      if (state.search.text.trim()) onSearchChanged();
    });
    ui.scanCancelBtn.addEventListener('click', () => { state.backend.cancelScan(); });

    // 브레드크럼
    ui.breadcrumb.addEventListener('click', (ev) => {
      const b = ev.target.closest('[data-crumb]');
      if (!b) return;
      const idx = Number(b.dataset.crumb);
      const seg = state.path[idx];
      if (seg && seg.i !== state.zoomNode) zoomTo(seg.i);
    });
    ui.zoomUpBtn.addEventListener('click', zoomUp);

    // 좌측 칩/탭
    ui.chips.addEventListener('click', (ev) => {
      const chip = ev.target.closest('.chip');
      if (!chip) return;
      state.filter = chip.dataset.filter;
      document.querySelectorAll('.chip').forEach((c) => c.classList.toggle('active', c === chip));
      refreshList();
    });
    ui.tabs.addEventListener('click', (ev) => {
      const tab = ev.target.closest('.tab');
      if (!tab) return;
      state.tab = tab.dataset.tab;
      document.querySelectorAll('.tab').forEach((t) => t.classList.toggle('active', t === tab));
      refreshList();
    });
    ui.listViewport.addEventListener('click', onListClick);
    ui.listViewport.addEventListener('dblclick', onListDblClick);
    list.onNearEnd = () => { if (state.tab !== 'tree' && state.flat && !state.flat.done) loadFlatPage(false); };

    // 우측 시각화
    ui.viewToggle.addEventListener('click', (ev) => {
      const b = ev.target.closest('.seg');
      if (b) switchView(b.dataset.view);
    });
    ui.legend.addEventListener('click', (ev) => {
      const item = ev.target.closest('.legend-item');
      if (!item) return;
      const ext = item.dataset.ext;
      applyHighlightExt(state.highlightExt === ext ? null : ext);
    });

    // 하단 액션 바
    ui.btnExplorer.addEventListener('click', actionOpenExplorer);
    ui.btnCopyPath.addEventListener('click', actionCopyPath);
    ui.btnExport.addEventListener('click', actionExportCsv);
    ui.btnRecycle.addEventListener('click', actionRecycle);
    ui.btnClearSel.addEventListener('click', () => clearSelection());

    // 키보드
    document.addEventListener('keydown', (ev) => {
      const tag = (ev.target && ev.target.tagName) || '';
      const typing = tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT';
      if ((ev.ctrlKey || ev.metaKey) && ev.key.toLowerCase() === 'f') {
        ev.preventDefault(); ui.searchInput.focus(); ui.searchInput.select(); return;
      }
      if (ev.key === 'F5') { ev.preventDefault(); if (!state.scanning) startScan(state.volume); return; }
      if (ev.key === 'Escape') {
        if (state.highlightExt) { applyHighlightExt(null); return; }
        if (typing) { ui.searchInput.blur(); return; }
        if (state.sel.size > 0) { clearSelection(); return; }
        if (state.path.length > 1) zoomUp();
      }
    });

    window.addEventListener('resize', () => {
      treemap.resize(); sunburst.resize();
    });
  }

  function onSearchChanged() {
    if (!state.stats) return;
    refreshList();
  }

  // ─────────────────────────────────────────────────────────────────────
  // 부팅
  // ─────────────────────────────────────────────────────────────────────
  async function boot() {
    ui.driveSelect = $('driveSelect'); ui.searchInput = $('searchInput'); ui.searchModeBtn = $('searchModeBtn');
    ui.searchClearBtn = $('searchClearBtn'); ui.badgeTime = $('badgeTime'); ui.badgeFiles = $('badgeFiles');
    ui.badgeSize = $('badgeSize'); ui.adminBtn = $('adminBtn'); ui.rescanBtn = $('rescanBtn');
    ui.breadcrumb = $('breadcrumb'); ui.crumbHint = $('crumbHint'); ui.chips = $('chips'); ui.tabs = $('tabs');
    ui.appdataCount = $('appdataCount'); ui.listInfo = $('listInfo'); ui.listViewport = $('listViewport');
    ui.listInner = $('listInner'); ui.listLoading = $('listLoading'); ui.viewToggle = $('viewToggle');
    ui.viewTitle = $('viewTitle'); ui.canvasWrap = $('canvasWrap'); ui.canvas = $('viewCanvas');
    ui.canvasEmpty = $('canvasEmpty'); ui.zoomUpBtn = $('zoomUpBtn'); ui.legend = $('legend');
    ui.actionBar = $('actionBar'); ui.actionCount = $('actionCount'); ui.actionSize = $('actionSize');
    ui.actionSafety = $('actionSafety'); ui.actionNames = $('actionNames'); ui.btnExplorer = $('btnExplorer');
    ui.btnCopyPath = $('btnCopyPath'); ui.btnExport = $('btnExport'); ui.btnRecycle = $('btnRecycle');
    ui.btnClearSel = $('btnClearSel'); ui.scanOverlay = $('scanOverlay'); ui.scanTitle = $('scanTitle');
    ui.scanSub = $('scanSub'); ui.scanBarFill = $('scanBarFill'); ui.scanPercent = $('scanPercent');
    ui.scanItems = $('scanItems'); ui.scanBytes = $('scanBytes'); ui.scanElapsed = $('scanElapsed');
    ui.scanPath = $('scanPath'); ui.scanCancelBtn = $('scanCancelBtn'); ui.tooltip = $('tooltip');
    ui.toastHost = $('toastHost');

    // 백엔드 선택: WebView2 네이티브가 있으면 네이티브, 없으면 데모
    const nativeAvailable = !!(window.chrome && window.chrome.webview);
    state.backend = nativeAvailable ? createNativeBridge() : window.DiskScopeMock.createBackend();
    state.mode = state.backend.mode;

    let info = { mode: state.mode, native: nativeAvailable, volumes: [], isAdmin: false };
    let initOk = true;
    try { info = await state.backend.init(); } catch (e) { initOk = false; console.error('init 실패', e); }
    if (nativeAvailable && (!initOk || info.native === false || info.mode === 'demo')) {
      // WebView2 호스트는 있지만 ScannerCore.dll 이 없는 경우 → 자동으로 데모(mock) 백엔드로 폴백
      state.backend = window.DiskScopeMock.createBackend();
      info = await state.backend.init();
      state.mode = 'demo';
    } else {
      state.mode = info.mode || state.mode;
    }
    state.isAdmin = !!info.isAdmin;
    state.volumes = (info.volumes && info.volumes.length ? info.volumes : await state.backend.listVolumes()) || [];
    if (!state.volumes.length) state.volumes = [{ root: 'C:\\', name: 'C:', label: 'Windows', fs: 'NTFS', total: 0, free: 0, fixed: true }];
    state.volume = state.volumes.some((v) => v.name === 'C:') ? 'C:' : state.volumes[0].name;
    populateDrives();
    ui.adminBtn.classList.toggle('hidden', !(state.mode === 'native' && !state.isAdmin));

    // 리스트/뷰 초기화
    list = new VirtualList(ui.listViewport, ui.listInner, 32);

    const viewCallbacks = {
      onHover: (node, entry, cx, cy) => showTooltip(node, entry, cx, cy),
      onClick: (node, entry) => {
        if (!node) { clearSelection(); return; }
        if (node.other) return;
        selectNodeByItem(node, false);
      },
      onDblClick: (node, entry) => {
        if (!node || node.other) return;
        if (node.dir) zoomTo(node.i);
        else selectNodeByItem(node, false);
      },
      onCenterClick: () => zoomUp()
    };
    treemap = new window.TreemapView(ui.canvas, viewCallbacks);
    sunburst = new window.SunburstView(ui.canvas, viewCallbacks);
    treemap.setEnabled(state.view === 'treemap');
    sunburst.setEnabled(state.view === 'sunburst');

    bindEvents();
    state.backend.onProgress(onScanProgress);
    renderBreadcrumb();
    await startScan(state.volume);
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot);
  else boot();
})();
