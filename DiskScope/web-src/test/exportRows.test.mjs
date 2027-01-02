import test from 'node:test';
import assert from 'node:assert/strict';
import { buildExportRows, rowsToCsv, rowsToJson, exportFileName } from '../src/exportRows.js';

const rows = [
  { kind: 'node', name: 'Videos', title: 'Videos', size: 22.4 * 1024 ** 3, alloc: 22.4 * 1024 ** 3, logicalSize: 22.4 * 1024 ** 3, allocSize: 22.4 * 1024 ** 3, dir: true, files: 12, cat: 32, path: 'C:\\Videos', mtime: 1700000000000, hint: { level: 'data', text: '폴더 설명' } },
  { kind: 'diff', name: 'Temp', title: 'C:\\Temp', size: 1024, delta: -3.1 * 1024 ** 3, deltaKind: 'decrease', dir: true, logicalSize: 1024, allocSize: 2048 },
  { kind: 'dupgroup', name: '중복 2개', dupGroup: { size: 5 } },
  { kind: 'ext', name: '.mp4', ext: 'mp4', size: 9 * 1024 ** 3, files: 10, cat: 32 },
];

test('buildExportRows: 행 변환 및 그룹 헤더 제외', () => {
  const out = buildExportRows(rows, { mode: 'alloc' });
  assert.equal(out.length, 3);
  assert.equal(out[0].path, 'C:\\Videos');
  assert.equal(out[0].type, 'folder');
  assert.equal(out[0].size, 22.4 * 1024 ** 3);
  assert.equal(out[0].hint, '폴더 설명');
  assert.equal(out[1].change, 'decrease');
  assert.equal(out[1].size_active, 2048);
  assert.equal(out[2].type, 'extension');
  assert.equal(out[2].path, '*.mp4');
});

test('rowsToCsv: UTF-8 BOM + 헤더 + 인용부호 이스케이프', () => {
  const csv = rowsToCsv([
    { name: 'a "quoted", file.txt', path: 'C:\\x\\a', type: 'file', size: 10, alloc: 12 },
  ]);
  assert.equal(csv.charCodeAt(0), 0xFEFF);
  assert.ok(csv.includes('name,path,type,size,size_active,alloc'));
  assert.ok(csv.includes('"a ""quoted"", file.txt"'));
  assert.ok(csv.includes('\r\n'));
});

test('rowsToJson: 메타/행 수 포함 유효한 JSON', () => {
  const json = rowsToJson([{ name: 'x', size: 1 }], { volume: 'C:', mode: 'logical' });
  const obj = JSON.parse(json);
  assert.equal(obj.app, 'DiskScope');
  assert.equal(obj.count, 1);
  assert.equal(obj.meta.volume, 'C:');
  assert.equal(obj.rows[0].name, 'x');
});

test('exportFileName: 볼륨/확장자', () => {
  assert.match(exportFileName('C:', 'csv'), /^DiskScope-C-\d{8}-\d{6}\.csv$/);
  assert.match(exportFileName('d:', 'json'), /^DiskScope-d-\d{8}-\d{6}\.json$/);
});
