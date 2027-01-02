/* exportRows.js — 현재 목록을 CSV(UTF-8 BOM) / JSON 으로 변환 (순수 모듈, Node 단위 테스트 대상) */

export const EXPORT_COLUMNS = [
  'name', 'path', 'type', 'size', 'size_active', 'alloc', 'files', 'category', 'safety',
  'mtime', 'delta', 'change', 'hint',
];

function csvCell(v) {
  const s = v == null ? '' : String(v);
  return '"' + s.replace(/"/g, '""') + '"';
}

/** App 의 화면 행을 내보내기용 평면 객체로 변환 */
export function buildExportRows(rows, opts) {
  const o = opts || {};
  const mode = o.mode === 'alloc' ? 'alloc' : 'logical';
  const out = [];
  for (const r of rows || []) {
    if (!r) continue;
    if (r.kind === 'dupgroup' && r.dupGroup) continue;  // 그룹 헤더는 파일 행으로 대표
    let type = r.dir ? 'folder' : 'file';
    if (r.kind === 'ext') type = 'extension';
    else if (r.kind === 'group') type = 'appdata-group';
    else if (r.kind === 'diff') type = r.dir ? 'folder' : 'file';
    else if (r.kind === 'dupfile') type = 'file';
    const logical = r.logicalSize != null ? r.logicalSize : (r.size || 0);
    const alloc = r.allocSize != null ? r.allocSize : (r.alloc || 0);
    const path = r.path || r.title || r.sub || r.name || '';
    const row = {
      name: r.name || '',
      path: r.kind === 'ext' ? '*' + r.name : path,
      type,
      size: logical,
      size_active: mode === 'alloc' ? alloc : logical,
      alloc,
      files: r.files != null ? r.files : '',
      category: r.cat != null ? r.cat : (r.node && r.node.cat) || '',
      safety: r.safety || (r.hint && r.hint.level) || '',
      mtime: r.mtime || 0,
      delta: r.kind === 'diff' ? r.delta : '',
      change: r.kind === 'diff' ? r.deltaKind : '',
      hint: r.hint ? r.hint.text : '',
    };
    out.push(row);
  }
  return out;
}

export function rowsToCsv(rows) {
  const lines = [EXPORT_COLUMNS.join(',')];
  for (const r of rows || []) {
    lines.push(EXPORT_COLUMNS.map((c) => csvCell(r[c])).join(','));
  }
  return '\ufeff' + lines.join('\r\n') + '\r\n';
}

export function rowsToJson(rows, meta) {
  const payload = {
    app: 'DiskScope',
    formatVersion: 1,
    exportedAt: new Date().toISOString(),
    meta: meta || {},
    count: (rows || []).length,
    rows: rows || [],
  };
  return JSON.stringify(payload, null, 2);
}

export function exportFileName(volume, format) {
  const d = new Date();
  const p = (x) => String(x).padStart(2, '0');
  const stamp = d.getFullYear() + p(d.getMonth() + 1) + p(d.getDate()) + '-' + p(d.getHours()) + p(d.getMinutes()) + p(d.getSeconds());
  const vol = String(volume || 'C').replace(/[^A-Za-z0-9]/g, '') || 'C';
  return 'DiskScope-' + vol + '-' + stamp + '.' + (format === 'json' ? 'json' : 'csv');
}
