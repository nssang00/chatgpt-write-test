import test from 'node:test';
import assert from 'node:assert/strict';
import { getSafetyHint, toBasketSafety, DS_FLAG, SAFETY_LEVELS } from '../src/safetyHints.js';

test('시스템 파일: pagefile/hiberfil/swapfile 은 보호', () => {
  for (const name of ['pagefile.sys', 'hiberfil.sys', 'swapfile.sys']) {
    const h = getSafetyHint({ path: 'C:\\' + name, name, dir: false });
    assert.equal(h.level, 'protected', name);
    assert.ok(h.text.length > 10);
    assert.match(h.text, /삭제/);
  }
});

test('Windows 시스템 폴더: WinSxS/SoftwareDistribution/Installer 는 주의, $Recycle.Bin/CrashDumps/Temp 는 안전', () => {
  assert.equal(getSafetyHint({ path: 'C:\\Windows\\WinSxS', name: 'WinSxS', dir: true }).level, 'caution');
  assert.match(getSafetyHint({ path: 'C:\\Windows\\WinSxS', name: 'WinSxS', dir: true }).text, /DISM/);
  assert.equal(getSafetyHint({ path: 'C:\\Windows\\SoftwareDistribution\\Download', name: 'Download', dir: true }).level, 'caution');
  assert.equal(getSafetyHint({ path: 'C:\\Windows\\Installer', name: 'Installer', dir: true }).level, 'caution');
  assert.equal(getSafetyHint({ path: 'C:\\$Recycle.Bin\\S-1-5-21', name: 'S-1-5-21', dir: true }).level, 'safe');
  assert.equal(getSafetyHint({ path: 'C:\\Users\\me\\AppData\\Local\\CrashDumps', name: 'CrashDumps', dir: true }).level, 'safe');
  assert.equal(getSafetyHint({ path: 'C:\\Windows\\Temp', name: 'Temp', dir: true }).level, 'safe');
});

test('가상 디스크: docker/ext4 vhdx 는 주의(데이터 손실)', () => {
  const docker = getSafetyHint({ path: 'C:\\Users\\me\\AppData\\Local\\Docker\\wsl\\disk\\docker_data.vhdx', name: 'docker_data.vhdx', dir: false });
  assert.equal(docker.level, 'caution');
  assert.match(docker.text, /docker system prune|wsl/);
  const ext4 = getSafetyHint({ path: 'D:\\WSL\\Ubuntu\\ext4.vhdx', name: 'ext4.vhdx', dir: false });
  assert.equal(ext4.level, 'caution');
  assert.equal(ext4.regen, false);
});

test('AppData 캐시 규칙: Cache/Code Cache/node_modules 안전, Packages 주의', () => {
  assert.equal(getSafetyHint({ path: 'C:\\Users\\me\\AppData\\Local\\Google\\Chrome\\User Data\\Default\\Cache', name: 'Cache', dir: true }).level, 'safe');
  assert.equal(getSafetyHint({ path: 'C:\\Users\\me\\AppData\\Local\\Discord\\Code Cache', name: 'Code Cache', dir: true }).level, 'safe');
  assert.equal(getSafetyHint({ path: 'C:\\projects\\web\\node_modules', name: 'node_modules', dir: true }).level, 'safe');
  assert.equal(getSafetyHint({ path: 'C:\\Users\\me\\AppData\\Local\\Packages', name: 'Packages', dir: true }).level, 'caution');
  assert.equal(getSafetyHint({ path: 'C:\\Users\\me\\AppData\\Local\\Programs\\Microsoft VS Code', name: 'Microsoft VS Code', dir: true }).level, 'caution');
});

test('클라우드 스텁/스파스 플래그', () => {
  const cloud = getSafetyHint({ path: 'C:\\Users\\me\\OneDrive\\cloud.psd', name: 'cloud.psd', dir: false, flags: DS_FLAG.CLOUD_RECALL });
  assert.equal(cloud.level, 'safe');
  assert.match(cloud.text, /클라우드/);
  const sparse = getSafetyHint({ path: 'D:\\VM\\disk.vhdx', name: 'disk.vhdx', dir: false, flags: DS_FLAG.SPARSE });
  // vhdx 규칙이 스파스 규칙보다 먼저 적용
  assert.equal(sparse.level, 'caution');
  const sparse2 = getSafetyHint({ path: 'D:\\data\\sparse.bin', name: 'sparse.bin', dir: false, flags: DS_FLAG.SPARSE });
  assert.equal(sparse2.ruleId, 'sparse');
});

test('일반 파일/폴더 기본값과 바구니 등급 변환', () => {
  const f = getSafetyHint({ path: 'C:\\Users\\me\\Documents\\report.pdf', name: 'report.pdf', dir: false });
  assert.equal(f.level, 'data');
  assert.equal(toBasketSafety('safe'), 'safe');
  assert.equal(toBasketSafety('caution'), 'caution');
  assert.equal(toBasketSafety('protected'), 'data');
  assert.ok(SAFETY_LEVELS.protected.label === '보호');
});
