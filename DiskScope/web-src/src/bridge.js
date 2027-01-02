/* bridge.js — WebView2 네이티브 브리지 + 데모(mock_data.js) 자동 선택
 *
 *  JS→C#: { id, cmd, payload }        C#→JS: { id, ok, data } | { id, ok:false, error }
 *  C#→JS 이벤트: { event:'scanProgress', data:{...DsProgress, path} }
 *  명령/페이로드/응답 모양은 C# MainWindow.xaml.cs 와 100% 동일하게 유지한다.
 */
export function createNativeBridge() {
  const webview = window.chrome.webview;
  let nextId = 1;
  const pending = new Map();
  const progressListeners = [];
  webview.addEventListener('message', (ev) => {
    let msg;
    try { msg = typeof ev.data === 'string' ? JSON.parse(ev.data) : ev.data; } catch (e) { return; }
    if (!msg || typeof msg !== 'object') return;
    if (msg.event === 'scanProgress') {
      const data = msg.data || {};
      for (const cb of progressListeners) { try { cb(data); } catch (e) { /* noop */ } }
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
      pending.set(id, { resolve, reject });
      try {
        webview.postMessage(JSON.stringify({ id, cmd, payload: payload || {} }));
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
    onProgress: (cb) => { progressListeners.push(cb); },
    scanStart: (vol) => call('scanStart', { volume: vol }),
    cancelScan: () => call('scanCancel'),
    getVolumeStats: () => call('getVolumeStats'),
    getChildren: (parent, offset, limit, sort) => call('getChildren', { parent, offset, limit, sort }),
    search: (q) => call('search', q),
    getTreemapSlice: (node, depth, maxChildren, minFraction) => call('getTreemapSlice', { node, depth, maxChildren, minFraction }),
    getExtensionStats: (topN) => call('getExtensionStats', { topN }),
    getNodeInfo: (i) => call('getNodeInfo', { node: i }),
    getNodePath: (i) => call('getNodePath', { node: i }),
    getAppDataMap: () => call('getAppDataMap'),
    openInExplorer: (path, select) => call('openInExplorer', { path, select: !!select }),
    copyPath: (text) => call('copyPath', { text }),
    moveToRecycleBin: (paths) => call('moveToRecycleBin', { paths }),
    exportCsv: (rows) => call('exportCsv', { rows }),
    restartAsAdmin: () => call('restartAsAdmin'),
    // v3 기능
    getScanIssues: (offset, limit) => call('getScanIssues', { offset, limit }),
    getAgeHistogram: (scope, nowMs) => call('getAgeHistogram', { scope, nowMs }),
    listSnapshots: () => call('listSnapshots'),
    saveSnapshot: (snapshot) => call('saveSnapshot', { snapshot }),
    loadSnapshot: (id) => call('loadSnapshot', { id }),
    deleteSnapshot: (id) => call('deleteSnapshot', { id }),
    findDuplicates: (minSize) => call('findDuplicates', { minSize }),
    saveExport: (format, fileName, content) => call('saveExport', { format, fileName, content }),
  };
}

/** WebView2 가 있으면 네이티브, 없거나 ScannerCore.dll 이 없으면 데모(mock) 백엔드. */
export async function selectBackend() {
  const nativeAvailable = !!(window.chrome && window.chrome.webview);
  let backend = nativeAvailable ? createNativeBridge() : window.DiskScopeMock.createBackend();
  let info;
  try {
    info = await backend.init();
  } catch (e) {
    info = null;
  }
  if (nativeAvailable && (!info || info.native === false || info.mode === 'demo')) {
    backend = window.DiskScopeMock.createBackend();
    info = await backend.init();
  }
  const volumes = (info && info.volumes && info.volumes.length ? info.volumes : await backend.listVolumes()) || [];
  return {
    backend,
    info: info || { mode: 'demo', native: false, volumes, isAdmin: false },
    volumes: volumes.length ? volumes : [{ root: 'C:\\', name: 'C:', label: 'Windows', fs: 'NTFS', total: 0, free: 0, fixed: true }],
  };
}
