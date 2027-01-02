import test from 'node:test';
import assert from 'node:assert/strict';
import { buildSnapshot, diffSnapshots, formatDelta, normalizePath, snapshotMeta } from '../src/snapshotDiff.js';

const GB = 1024 * 1024 * 1024;

const prev = buildSnapshot({
  id: 'prev', name: '이전', volume: 'C:', takenAt: 1000,
  entries: [
    { path: 'C:\\Videos', name: 'Videos', dir: true, size: 10 * GB, alloc: 10 * GB },
    { path: 'C:\\Windows\\WinSxS', name: 'WinSxS', dir: true, size: 14 * GB, alloc: 14 * GB },
    { path: 'C:\\Temp', name: 'Temp', dir: true, size: 5 * GB, alloc: 5 * GB },
    { path: 'C:\\Old', name: 'Old', dir: true, size: 2.2 * GB, alloc: 2.2 * GB },
  ],
});

const cur = buildSnapshot({
  id: 'cur', name: '현재', volume: 'C:', takenAt: 2000,
  entries: [
    { path: 'C:\\Videos', name: 'Videos', dir: true, size: 22.4 * GB, alloc: 22.4 * GB },
    { path: 'C:\\Windows\\WinSxS', name: 'WinSxS', dir: true, size: 14.0 * GB, alloc: 14.0 * GB },
    { path: 'C:\\Temp', name: 'Temp', dir: true, size: 1.9 * GB, alloc: 1.9 * GB },
    { path: 'C:\\NewFolder', name: 'NewFolder', dir: true, size: 3.3 * GB, alloc: 3.3 * GB },
  ],
});

test('diffSnapshots: 증가/감소/신규/삭제 분류와 델타', () => {
  const d = diffSnapshots(cur, prev);
  const byName = Object.fromEntries(d.items.map((i) => [i.name, i]));
  assert.equal(byName.Videos.kind, 'increase');
  assert.ok(Math.abs(byName.Videos.delta - 12.4 * GB) < 1);
  assert.equal(byName.Temp.kind, 'decrease');
  assert.ok(Math.abs(byName.Temp.delta - (-3.1 * GB)) < 1);
  assert.equal(byName.NewFolder.kind, 'new');
  assert.equal(byName.NewFolder.delta, 3.3 * GB);
  assert.equal(byName.Old.kind, 'removed');
  assert.equal(byName.Old.delta, -2.2 * GB);
  // 변동 없는 WinSxS 제외
  assert.equal(byName.WinSxS, undefined);
  assert.equal(d.totals.counts.increase, 1);
  assert.equal(d.totals.counts.decrease, 1);
  assert.equal(d.totals.counts.new, 1);
  assert.equal(d.totals.counts.removed, 1);
});

test('diffSnapshots: 증가 큰 순 정렬 (신규 포함)', () => {
  const d = diffSnapshots(cur, prev);
  assert.deepEqual(d.items.map((i) => i.name), ['Videos', 'NewFolder', 'Temp', 'Old']);
  assert.equal(formatDelta(d.items[0].delta), '+12.4 GB');
  assert.equal(formatDelta(d.items[2].delta), '-3.1 GB');
  assert.equal(formatDelta(0), '0 B');
});

test('diffSnapshots: 할당 모드에서는 alloc 으로 비교', () => {
  const p = buildSnapshot({ entries: [{ path: 'C:\\Cloud', name: 'Cloud', dir: true, size: 10 * GB, alloc: 0 }] });
  const c = buildSnapshot({ entries: [{ path: 'C:\\Cloud', name: 'Cloud', dir: true, size: 10 * GB, alloc: 4 * GB }] });
  assert.equal(diffSnapshots(c, p, { mode: 'logical' }).items.length, 0);
  const dAlloc = diffSnapshots(c, p, { mode: 'alloc' });
  assert.equal(dAlloc.items.length, 1);
  assert.equal(dAlloc.items[0].kind, 'increase');
  assert.equal(dAlloc.items[0].delta, 4 * GB);
});

test('normalizePath: 대소문자/슬래시/끝 백슬래시 무시', () => {
  assert.equal(normalizePath('C:/Users/Mingyun/'), 'c:\\users\\mingyun');
  const c = buildSnapshot({ entries: [{ path: 'c:/users/mingyun', size: 100 }] });
  const p = buildSnapshot({ entries: [{ path: 'C:\\Users\\mingyun\\', size: 50 }] });
  const d = diffSnapshots(c, p);
  assert.equal(d.items.length, 1);
  assert.equal(d.items[0].delta, 50);
});

test('buildSnapshot/snapshotMeta: 경량 메타 요약', () => {
  const s = buildSnapshot({ name: '테스트', volume: 'C:', takenAt: 123, entries: [{ path: 'a', size: 10, alloc: 12 }, { path: 'b', size: 5, alloc: 8 }] });
  assert.equal(s.version, 1);
  assert.equal(s.totalLogical, 15);
  assert.equal(s.totalAlloc, 20);
  const m = snapshotMeta(s);
  assert.equal(m.entryCount, 2);
  assert.equal(m.name, '테스트');
});
