import test from 'node:test';
import assert from 'node:assert/strict';
import { flattenTreeRows, compareTreeNodes, activeSizeOf, treeRowStats } from '../src/treeModel.js';

const n = (i, name, extra) => ({ i, name, dir: false, size: 0, alloc: 0, files: 0, childCount: 0, mtime: 0, cat: 0, ...extra });

function sampleTree() {
  const root = n(0, 'C:', { dir: true, size: 1000, alloc: 900, files: 10, childCount: 3, mtime: 1000 });
  const users = n(1, 'Users', { dir: true, size: 600, alloc: 520, files: 6, childCount: 2, mtime: 2000 });
  const win = n(5, 'Windows', { dir: true, size: 300, alloc: 300, files: 3, childCount: 0, mtime: 3000, cat: 16 });
  const page = n(6, 'pagefile.sys', { size: 100, alloc: 80, mtime: 4000 });
  const mingyun = n(2, 'mingyun', { dir: true, size: 500, alloc: 420, files: 4, childCount: 1, mtime: 2500 });
  const videos = n(3, 'Videos', { dir: true, size: 300, alloc: 260, files: 2, childCount: 1, mtime: 2600 });
  const clips = n(4, 'clip.mp4', { size: 250, alloc: 220, mtime: 2700, ext: 'mp4', cat: 32 });
  const cache = new Map([
    [0, [users, win, page]],
    [1, [mingyun]],
    [2, [videos]],
    [3, [clips]],
    [5, []],
  ]);
  return { root, cache };
}

test('activeSizeOf: 논리/할당 선택', () => {
  assert.equal(activeSizeOf({ size: 100, alloc: 40 }, 'logical'), 100);
  assert.equal(activeSizeOf({ size: 100, alloc: 40 }, 'alloc'), 40);
  assert.equal(activeSizeOf({ logical: 50, alloc: 20 }, 'logical'), 50);
  assert.equal(activeSizeOf(null, 'logical'), 0);
});

test('flattenTreeRows: 루트 펼침 시 1단계 자식만 깊이 우선으로', () => {
  const { root, cache } = sampleTree();
  const rows = flattenTreeRows({
    root, childrenByParent: cache, expanded: new Set([0]), sort: { id: 'pct', desc: true }, sizeMode: 'logical', total: 1000, volume: 'C:',
  });
  assert.deepEqual(rows.map((r) => r.name), ['C:\\', 'Users', 'Windows', 'pagefile.sys']);
  assert.deepEqual(rows.map((r) => r.depth), [0, 1, 1, 1]);
  assert.equal(rows[0].path, 'C:\\');
  assert.equal(rows[1].path, 'C:\\Users');
  assert.equal(rows[1].hasChildren, true);
  assert.equal(rows[1].expanded, false);
  assert.equal(rows[2].key, 'n5');
  assert.equal(rows[3].key, 'n6');
  // % 점유: 분모(1000) 기준
  assert.equal(Math.round(rows[1].pct), 60);
  assert.equal(Math.round(rows[0].pct), 100);
  // 논리/할당 크기 모두 행에 유지
  assert.equal(rows[1].logicalSize, 600);
  assert.equal(rows[1].allocSize, 520);
  // 안전도 힌트 부착
  assert.equal(rows[3].hint.level, 'protected');
});

test('flattenTreeRows: 폴더를 제자리에서 펼치면 자식이 아래에 끼어든다', () => {
  const { root, cache } = sampleTree();
  const expanded = new Set([0, 1]);
  const rows = flattenTreeRows({
    root, childrenByParent: cache, expanded, sort: { id: 'pct', desc: true }, sizeMode: 'logical', total: 1000,
  });
  assert.deepEqual(rows.map((r) => r.name), ['C:\\', 'Users', 'mingyun', 'Windows', 'pagefile.sys']);
  assert.equal(rows[2].depth, 2);
  assert.equal(rows[2].path, 'C:\\Users\\mingyun');
  // mingyun 은 펼쳐지지 않았으므로 videos 는 보이지 않는다
  assert.ok(!rows.some((r) => r.name === 'Videos'));
  // 형제끼리 비교 가능: Users(600) > Windows(300) > pagefile(100)
  assert.ok(rows.indexOf(rows.find((r) => r.name === 'Users')) < rows.indexOf(rows.find((r) => r.name === 'Windows')));
});

test('flattenTreeRows: 다시 접으면 하위 행이 사라진다', () => {
  const { root, cache } = sampleTree();
  const rows = flattenTreeRows({
    root, childrenByParent: cache, expanded: new Set([0, 1, 2, 3]), sort: { id: 'pct', desc: true }, sizeMode: 'logical', total: 1000,
  });
  assert.deepEqual(rows.map((r) => r.name), ['C:\\', 'Users', 'mingyun', 'Videos', 'clip.mp4', 'Windows', 'pagefile.sys']);
  assert.equal(treeRowStats(rows).maxDepth, 4);
  const collapsed = flattenTreeRows({
    root, childrenByParent: cache, expanded: new Set([0]), sort: { id: 'pct', desc: true }, sizeMode: 'logical', total: 1000,
  });
  assert.deepEqual(collapsed.map((r) => r.name), ['C:\\', 'Users', 'Windows', 'pagefile.sys']);
  assert.equal(collapsed[1].expanded, false);
});

test('flattenTreeRows: 루트를 접으면 루트 행만 남는다', () => {
  const { root, cache } = sampleTree();
  const rows = flattenTreeRows({ root, childrenByParent: cache, expanded: new Set(), sort: { id: 'name', desc: false }, sizeMode: 'logical', total: 1000 });
  assert.equal(rows.length, 1);
  assert.equal(rows[0].name, 'C:\\');
  assert.equal(rows[0].expanded, false);
});

test('flattenTreeRows: 형제 정렬 — 이름/논리/할당/수정일/파일 수', () => {
  const { root, cache } = sampleTree();
  const base = { root, childrenByParent: cache, expanded: new Set([0]), sizeMode: 'logical', total: 1000 };
  const namesOf = (sort) => flattenTreeRows({ ...base, sort }).slice(1).map((r) => r.name);

  assert.deepEqual(namesOf({ id: 'name', desc: false }), ['pagefile.sys', 'Users', 'Windows']);
  assert.deepEqual(namesOf({ id: 'name', desc: true }), ['Windows', 'Users', 'pagefile.sys']);
  assert.deepEqual(namesOf({ id: 'logical', desc: true }), ['Users', 'Windows', 'pagefile.sys']);
  assert.deepEqual(namesOf({ id: 'logical', desc: false }), ['pagefile.sys', 'Windows', 'Users']);
  // 할당 크기 기준: Windows(300) > pagefile(80)?? Users(520) > Windows(300) > pagefile(80)
  assert.deepEqual(namesOf({ id: 'alloc', desc: true }), ['Users', 'Windows', 'pagefile.sys']);
  // 수정일 최신순
  assert.deepEqual(namesOf({ id: 'mtime', desc: true }), ['pagefile.sys', 'Windows', 'Users']);
  // 파일 수 많은 순
  assert.deepEqual(namesOf({ id: 'files', desc: true }), ['Users', 'Windows', 'pagefile.sys']);
});

test('flattenTreeRows: 할당 모드에서는 pct 가 할당 크기 기준', () => {
  const { root, cache } = sampleTree();
  const rows = flattenTreeRows({
    root, childrenByParent: cache, expanded: new Set([0]), sort: { id: 'pct', desc: true }, sizeMode: 'alloc', total: 900,
  });
  assert.equal(Math.round(rows[1].pct), Math.round(520 / 900 * 100));
});

test('flattenTreeRows: 자식 미로드(로딩 중) 폴더는 행만 표시하고 하위를 만들지 않는다', () => {
  const { root } = sampleTree();
  const partial = new Map([[0, [n(1, 'Users', { dir: true, size: 600, alloc: 520, files: 6, childCount: 2 })]]]);
  const rows = flattenTreeRows({
    root, childrenByParent: partial, expanded: new Set([0, 1]), loading: new Set([1]), sort: { id: 'pct', desc: true }, sizeMode: 'logical', total: 1000,
  });
  assert.deepEqual(rows.map((r) => r.name), ['C:\\', 'Users']);
  assert.equal(rows[1].expanded, true);
  assert.equal(rows[1].loadingKids, true);
});

test('flattenTreeRows: 자식 없는 폴더는 hasChildren=false, 펼침 무시', () => {
  const { root, cache } = sampleTree();
  const rows = flattenTreeRows({ root, childrenByParent: cache, expanded: new Set([0, 5]), sort: { id: 'pct', desc: true }, sizeMode: 'logical', total: 1000 });
  const win = rows.find((r) => r.name === 'Windows');
  assert.equal(win.hasChildren, false);
  assert.equal(win.expanded, false);
});

test('flattenTreeRows: 순환 참조 데이터에도 무한 루프 없이 방어', () => {
  const root = n(0, 'C:', { dir: true, size: 10, alloc: 10, childCount: 1 });
  const a = n(1, 'A', { dir: true, size: 10, alloc: 10, childCount: 1 });
  a.cycle = root;
  const cache = new Map([[0, [a]], [1, [a]]]);
  const rows = flattenTreeRows({ root, childrenByParent: cache, expanded: new Set([0, 1]), sort: { id: 'pct', desc: true }, sizeMode: 'logical', total: 10 });
  assert.deepEqual(rows.map((r) => r.name), ['C:\\', 'A']);
});

test('compareTreeNodes: 동률이면 이름→인덱스로 결정적', () => {
  const a = n(2, 'beta', { size: 10 });
  const b = n(1, 'alpha', { size: 10 });
  const c = n(3, 'alpha', { size: 10 });
  assert.ok(compareTreeNodes(b, a, { id: 'pct', desc: true }, 'logical') < 0);
  assert.ok(compareTreeNodes(b, c, { id: 'pct', desc: true }, 'logical') < 0);
});

test('flattenTreeRows: 루트 정보가 없어도 volume 으로 합성', () => {
  const cache = new Map([[0, [n(1, 'Users', { dir: true, size: 10, alloc: 10, files: 1, childCount: 0 })]]]);
  const rows = flattenTreeRows({ root: null, childrenByParent: cache, expanded: new Set([0]), sort: { id: 'pct', desc: true }, sizeMode: 'logical', total: 0, volume: 'D:' });
  assert.equal(rows[0].name, 'D:\\');
  assert.equal(rows[0].key, 'n0');
  assert.equal(rows[1].name, 'Users');
  assert.equal(rows[1].pct, 100); // total 미지정 시 루트 합에서 추정
});
