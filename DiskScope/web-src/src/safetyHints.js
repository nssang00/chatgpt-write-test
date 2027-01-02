/* safetyHints.js — 삭제 안전도 등급 + 한 줄 한국어 설명 (순수 모듈, Node 단위 테스트 대상)
 *
 * 등급:
 *   safe      안전 — 삭제해도 앱/OS 가 재생성하거나 복구에 영향 없음
 *   caution   주의 — 재생성되지 않거나 일부 손실 가능, 내용 확인 후 삭제
 *   protected 보호 — 시스템/복구에 필수, 직접 삭제 금지 (도구·설정으로만 관리)
 *   data      사용자 데이터 — 휴지통 이동 시 복구 가능하지만 사용자 파일
 *
 * AppData 규칙(appdata_rules.json)의 폴더명 규칙 + 주요 Windows 시스템 항목 + 클라우드/스파스 플래그를 함께 판정.
 */
import { CAT } from './format.js';

export const DS_FLAG = {
  DIRECTORY: 0x0001,
  REPARSE: 0x0002,
  HARDLINK_DUPLICATE: 0x0010,
  UNREADABLE: 0x0020,
  RESIDENT: 0x0040,
  COMPRESSED: 0x0080,
  SPARSE: 0x0100,
  CLOUD_RECALL: 0x0200,
  OFFLINE: 0x0400,
};

export const SAFETY_LEVELS = {
  safe: { label: '안전', tone: 'safe', order: 0, title: '삭제해도 재생성되거나 복구에 영향 없음' },
  caution: { label: '주의', tone: 'caution', order: 1, title: '내용 확인 후 삭제 — 재생성되지 않거나 일부 손실 가능' },
  protected: { label: '보호', tone: 'protected', order: 2, title: '시스템/복구에 필수 — 직접 삭제 금지' },
  data: { label: '사용자 데이터', tone: 'data', order: 1, title: '사용자 파일 — 휴지통 이동으로 복구 가능' },
};

/** 바구니(SAFETY_INFO: safe/caution/data) 등급으로 변환 */
export function toBasketSafety(level) {
  if (level === 'safe') return 'safe';
  if (level === 'caution') return 'caution';
  return 'data';
}

const RULES = [
  // ── 최우선: 시스템 필수 파일 ──────────────────────────────────────────
  {
    id: 'pagefile', level: 'protected', regen: true,
    test: (c) => c.name === 'pagefile.sys',
    text: 'pagefile.sys — Windows 가상 메모리 페이징 파일입니다. 시스템이 관리하며 직접 삭제하면 안 됩니다. 크기·위치는 "시스템 속성 → 고급 → 가상 메모리"에서만 조정하세요.',
  },
  {
    id: 'hiberfil', level: 'protected', regen: true,
    test: (c) => c.name === 'hiberfil.sys',
    text: 'hiberfil.sys — 최대 절전/빠른 시작 파일입니다. 직접 삭제할 수 없고, 관리자 명령 "powercfg /h off" 로만 제거됩니다.',
  },
  {
    id: 'swapfile', level: 'protected', regen: true,
    test: (c) => c.name === 'swapfile.sys',
    text: 'swapfile.sys — UWP 앱용 스왑 파일입니다. Windows 가 관리하므로 삭제하지 마세요.',
  },
  {
    id: 'svi', level: 'protected', regen: true,
    test: (c) => c.hasSeg('system volume information'),
    text: 'System Volume Information — 볼륨 복원 지점·섀도 복사본 저장소입니다. 직접 삭제 금지, "시스템 보호" 설정에서만 관리하세요.',
  },
  {
    id: 'winsxs', level: 'caution', regen: false,
    test: (c) => c.name === 'winsxs' || c.hasSeg('winsxs'),
    text: 'WinSxS(Windows 구성요소 저장소) — 직접 지우면 Windows 업데이트·복구가 깨집니다. "DISM /Online /Cleanup-Image /StartComponentCleanup" 으로만 정리하세요.',
  },
  {
    id: 'servicing', level: 'caution', regen: true,
    test: (c) => c.name === 'softwaredistribution' || c.hasSeg('softwaredistribution'),
    text: 'SoftwareDistribution — Windows Update 다운로드·캐시입니다. 다시 생기지만 업데이트 서비스를 멈춘 뒤 정리해야 안전합니다.',
  },
  {
    id: 'msi-installer', level: 'caution', regen: false,
    test: (c) => c.hasSeg('windows\\installer'),
    text: 'Windows Installer 캐시 — MSI 설치/제거·복구용 데이터입니다. 지우면 설치된 프로그램을 제거하거나 수정하지 못할 수 있습니다.',
  },
  {
    id: 'recycle', level: 'safe', regen: false,
    test: (c) => c.hasSeg('$recycle.bin'),
    text: '$Recycle.Bin(휴지통) — 비우면 파일이 영구 삭제되어 복구할 수 없습니다. 비우기 전 내용을 확인하세요.',
  },
  {
    id: 'crashdumps', level: 'safe', regen: true,
    test: (c) => c.name === 'crashdumps' || c.hasSeg('crashdumps'),
    text: 'CrashDumps — 앱 충돌 덤프입니다. 디버깅용이 아니면 삭제해도 앱 동작에 영향이 없습니다(필요 시 다시 생성).',
  },
  {
    id: 'memorydmp', level: 'safe', regen: true,
    test: (c) => c.name === 'memory.dmp' || (c.name.endsWith('.dmp') && c.name === 'memory.dmp'),
    text: 'MEMORY.DMP — 시스템 블루스크린 메모리 덤프입니다. 지원 요청용이 아니면 삭제해도 괜찮습니다.',
  },
  {
    id: 'temp-dir', level: 'safe', regen: true,
    test: (c) => c.name === 'temp' || c.name === 'tmp',
    text: 'Temp(임시 폴더) — 사용 중이 아닌 파일은 삭제해도 앱/Windows 가 필요할 때 다시 만듭니다.',
  },
  {
    id: 'windows-old', level: 'caution', regen: false,
    test: (c) => c.name === 'windows.old',
    text: 'Windows.old — 이전 Windows 버전 백업입니다. 직접 삭제보다 "디스크 정리 → 이전 Windows 설치"로 제거하는 것이 안전합니다.',
  },
  {
    id: 'win-upgrade', level: 'caution', regen: true,
    test: (c) => c.name === '$windows.~bt' || c.name === '$winreagent',
    text: 'Windows 업그레이드 임시 파일 — 업데이트가 끝났다면 "디스크 정리"로 제거하는 것이 안전합니다.',
  },
  {
    id: 'pkg-cache', level: 'caution', regen: false,
    test: (c) => c.hasSeg('programdata\\package cache'),
    text: 'Package Cache — Visual Studio·런타임 설치 관리자 캐시입니다. 지우면 복구/수정 설치가 실패할 수 있습니다.',
  },
  {
    id: 'wsl-vhdx', level: 'caution', regen: false,
    test: (c) => c.name === 'ext4.vhdx' || c.name === 'docker_data.vhdx' || c.hasSeg('wsl\\disk'),
    text: 'WSL/Docker 가상 디스크(.vhdx) — 배포판·컨테이너·이미지 전체가 들어 있습니다. 직접 삭제하면 데이터 손실 — "wsl --unregister" 또는 "docker system prune" 을 쓰세요.',
  },
  {
    id: 'vhdx', level: 'caution', regen: false,
    test: (c) => c.ext === 'vhdx' || c.ext === 'vhd' || c.ext === 'vmdk' || c.ext === 'avhdx',
    text: '가상 디스크 이미지 — VM/백업 데이터가 들어 있습니다. 삭제하면 복구할 수 없으니 VM 연결 상태를 확인하세요.',
  },

  // ── AppData / 캐시 규칙 (appdata_rules.json 요지와 같은 방향) ───────────
  {
    id: 'browser-cache', level: 'safe', regen: true,
    test: (c) => c.isDir && ['cache', 'cache_data', 'code cache', 'gpucache', 'service worker', 'cachestorage', 'inetcache', 'shadercache', 'd3dscache', 'dxcache', 'glcache', 'webcache', 'temporary internet files', 'crashpad', 'd3dscache'].includes(c.name),
    text: '브라우저·앱 캐시 폴더 — 삭제해도 로그인·설정·북마크에는 영향이 없고 사용하면서 다시 생성됩니다.',
  },
  {
    id: 'dev-cache', level: 'safe', regen: true,
    test: (c) => c.isDir && ['node_modules', '.npm', '.gradle', '.cargo', '.nuget', '.m2', '__pycache__', 'pip', 'npm-cache', '.yarn', '.pnpm-store', '.cache', '.vscode', '.pytest_cache'].includes(c.name),
    text: '개발 도구 캐시/의존성 폴더 — 빌드·실행 시 다시 받거나 생성됩니다. 오프라인 빌드가 필요하면 보관하세요.',
  },
  {
    id: 'ide-cache', level: 'safe', regen: true,
    test: (c) => c.isDir && ['caches', 'index', 'tmp', 'logs'].includes(c.name) && (c.hasSeg('jetbrains') || c.hasSeg('idea')),
    text: 'IDE 캐시·색인 — 삭제하면 다음 실행에서 다시 색인합니다(첫 로딩이 느려짐).',
  },
  {
    id: 'uwp-packages', level: 'caution', regen: false,
    test: (c) => c.name === 'packages' && c.hasSeg('appdata\\local\\packages'),
    text: 'Microsoft Store 앱(UWP) 데이터 — 앱 설정·다운로드가 섞여 있습니다. "설정 → 앱 → 초기화"를 권장합니다.',
  },
  {
    id: 'appdata-programs', level: 'caution', regen: false,
    test: (c) => c.hasSeg('appdata\\local\\programs'),
    text: '사용자 설치 프로그램 폴더 — 설정 파일을 지우면 앱 설정이 사라집니다. 제거 프로그램을 사용하세요.',
  },
  {
    id: 'appdata-local', level: 'caution', regen: false,
    test: (c) => c.isDir && c.hasSeg('appdata\\local') && c.depth === 0,
    text: 'AppData\\Local 앱 데이터 — 앱 설정·캐시·사용자 데이터가 섞여 있습니다. 앱 탭에서 안전도를 확인하세요.',
  },
  {
    id: 'temp-ext', level: 'safe', regen: true,
    test: (c) => ['tmp', 'temp', 'log', 'bak', 'old', 'dmp', 'part', 'crdownload'].includes(c.ext),
    text: '임시/로그/백업 확장자 파일 — 보통 재생성되지만 내용이 필요한지 먼저 확인하세요.',
  },

  // ── 클라우드/특수 파일 ────────────────────────────────────────────────
  {
    id: 'cloud-stub', level: 'safe', regen: true,
    test: (c) => (c.flags & (DS_FLAG.CLOUD_RECALL | DS_FLAG.OFFLINE)) !== 0 && !c.isDir,
    text: '클라우드 온라인 전용 파일(OneDrive 등) — 로컬 할당 공간을 거의 쓰지 않으며, 열 때 다시 내려받습니다. 로컬에서 지우면 클라우드 원본도 삭제될 수 있습니다.',
  },
  {
    id: 'sparse', level: 'caution', regen: false,
    test: (c) => (c.flags & DS_FLAG.SPARSE) !== 0 && !c.isDir,
    text: '스파스 파일 — 논리 크기보다 실제 디스크 할당이 작습니다. 내용에 따라 지우면 데이터가 사라집니다.',
  },
];

function makeCtx(entry) {
  const path = String((entry && entry.path) || '').replace(/\//g, '\\');
  const name = String((entry && entry.name) || path.split('\\').pop() || '').toLowerCase();
  const pathLower = path.toLowerCase();
  const segs = pathLower.split('\\').filter(Boolean);
  const dot = name.lastIndexOf('.');
  const ext = dot > 0 ? name.slice(dot + 1) : '';
  const dir = !!(entry && entry.dir);
  return {
    path: pathLower,
    name,
    ext,
    dir,
    isDir: dir,
    flags: Number((entry && entry.flags) || 0),
    cat: Number((entry && entry.cat) || 0),
    segs,
    hasSeg(s) { return s.includes('\\') ? pathLower.includes(s) : segs.includes(s); },
  };
}

function fallbackHint(ctx) {
  if ((ctx.cat & CAT.TEMP) !== 0) {
    return { level: 'safe', label: '안전', text: '임시/캐시 항목 — 삭제해도 보통 다시 생성됩니다.', regen: true, ruleId: 'cat-temp' };
  }
  if ((ctx.cat & CAT.ORPHAN) !== 0) {
    return { level: 'caution', label: '주의', text: '설치 기록이 없는 AppData 잔여 폴더 — 내용을 확인한 뒤 삭제하세요.', regen: false, ruleId: 'cat-orphan' };
  }
  if (ctx.dir) {
    return { level: 'data', label: '사용자 데이터', text: '폴더 — 안에 있는 파일에 따라 안전도가 달라집니다. 펼쳐서 확인하세요.', regen: false, ruleId: 'generic-dir' };
  }
  return { level: 'data', label: '사용자 데이터', text: '사용자 파일일 수 있습니다 — 휴지통으로 이동하면 복구할 수 있습니다.', regen: false, ruleId: 'generic-file' };
}

/** entry: { path, name?, dir?, flags?, cat? } → { level, label, tone, title, text, regen, ruleId } */
export function getSafetyHint(entry) {
  const ctx = makeCtx(entry);
  for (const r of RULES) {
    let hit = false;
    try { hit = r.test(ctx); } catch (e) { hit = false; }
    if (hit) {
      const meta = SAFETY_LEVELS[r.level] || SAFETY_LEVELS.data;
      return { level: r.level, label: meta.label, tone: meta.tone, title: meta.title, text: r.text, regen: !!r.regen, ruleId: r.id };
    }
  }
  const fb = fallbackHint(ctx);
  const meta = SAFETY_LEVELS[fb.level] || SAFETY_LEVELS.data;
  return { ...fb, tone: meta.tone, title: meta.title };
}

export function safetyBadgeLabel(hint) {
  if (!hint) return '';
  return hint.label;
}

export const SAFETY_RULE_IDS = RULES.map((r) => r.id);
