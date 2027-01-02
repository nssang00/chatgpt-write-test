/* mock_data.js — WebView2 없이 브라우저에서도 완전히 동작하는 데모 백엔드
 *
 *  - 현실감 있는 Windows 1TB C: 드라이브 + 2TB D: 데이터 드라이브 트리를 결정적(seed 고정)으로 생성
 *  - core/flat_tree 와 동일한 규칙으로 카테고리를 계산하고, 롤업·검색·트리맵 슬라이스·확장자 통계를
 *    네이티브 ScannerCore JSON 과 "같은 모양"으로 돌려준다 (app.js 의 렌더링 코드가 두 모드 공용).
 *  - AppData 앱별 매핑(규칙/레지스트리/PE/고아 폴더) 샘플 포함, 휴지통 이동 시 데모 트리에서 실제 제거.
 */
(function () {
  'use strict';

  const GB = 1024 * 1024 * 1024;
  const MB = 1024 * 1024;
  const KB = 1024;

  const CAT = { INSTALLER: 1, TEMP: 2, DEV: 4, APPDATA: 8, SYSTEM: 16, MEDIA: 32, ARCHIVE: 64, DISKIMAGE: 128, DOCUMENT: 256, DEVB: 512, ORPHAN: 1024 };
  const FLAGS = { HARDLINK_DUP: 0x0010, SPARSE: 0x0100, CLOUD_RECALL: 0x0200, OFFLINE: 0x0400 };
  const DAY_MS = 86400000;
  const DEV = CAT.DEV | CAT.TEMP;

  // ── core/flat_tree.cpp 의 DirRules 와 동일한 이름 규칙 ──
  const DIR_RULES = {
    'appdata': CAT.APPDATA,
    'winsxs': CAT.SYSTEM, 'system32': CAT.SYSTEM, 'syswow64': CAT.SYSTEM, '$winreagent': CAT.SYSTEM, '$windows.~bt': CAT.SYSTEM, 'boot': CAT.SYSTEM,
    'temp': CAT.TEMP, 'tmp': CAT.TEMP, 'cache': CAT.TEMP, 'caches': CAT.TEMP, 'temporary internet files': CAT.TEMP, 'inetcache': CAT.TEMP,
    '$recycle.bin': CAT.TEMP, 'crashdumps': CAT.TEMP, 'webcache': CAT.TEMP, 'gpucache': CAT.TEMP, 'code cache': CAT.TEMP, 'service worker': CAT.TEMP,
    'crashpad': CAT.TEMP, 'd3dscache': CAT.TEMP, 'dxcache': CAT.TEMP, 'glcache': CAT.TEMP, 'logs': CAT.TEMP, 'wer': CAT.TEMP,
    'cachestorage': CAT.TEMP, 'shadercache': CAT.TEMP, 'download cache': CAT.TEMP,
    'node_modules': DEV, '.npm': DEV, '.gradle': DEV, '.cargo': DEV, '.nuget': DEV, '.m2': DEV, '.pub-cache': DEV, '__pycache__': DEV,
    '.pytest_cache': DEV, '.mypy_cache': DEV, '.yarn': DEV, '.pnpm-store': DEV, 'pnpm-store': DEV, '.deno': DEV, '.bun': DEV,
    '.parcel-cache': DEV, '.next': DEV, '.nuxt': DEV, '.sass-cache': DEV, 'bower_components': DEV, '.dart_tool': DEV, '.terraform': DEV,
    '.ivy2': DEV, '.sbt': DEV, '.cache': DEV, 'npm-cache': DEV, '_cacache': DEV, 'yarn-cache': DEV, '.yarn-cache': DEV, 'pip': DEV
  };

  // ── core/flat_tree.cpp 의 ExtRules 와 동일한 확장자 규칙 ──
  const EXT_RULES = {};
  function addExt(catBits, list) { for (const e of list.split(' ')) EXT_RULES[e] = catBits; }
  addExt(CAT.INSTALLER, 'exe msi msix msixbundle appx appxbundle msp msu cab');
  addExt(CAT.DISKIMAGE, 'iso img vhd vhdx wim esd dmg');
  addExt(CAT.MEDIA, 'mp4 mkv avi mov wmv webm flv mpg mpeg m4v ts m2ts 3gp');
  addExt(CAT.MEDIA, 'mp3 flac wav aac m4a ogg wma opus');
  addExt(CAT.MEDIA, 'jpg jpeg png gif bmp webp heic heif tif tiff raw cr2 nef arw dng psd svg');
  addExt(CAT.ARCHIVE, 'zip 7z rar tar gz tgz xz bz2 zst lz4 zipx alz');
  addExt(CAT.ARCHIVE | CAT.DEVB, 'jar');
  addExt(CAT.DOCUMENT, 'pdf doc docx xls xlsx ppt pptx hwp hwpx txt md csv rtf odt');
  addExt(CAT.DEVB, 'obj pdb ilk lib o a class pyc pyo dylib exp ipdb');
  addExt(CAT.TEMP, 'tmp temp log dmp mdmp part crdownload bak old chk gid etl');
  addExt(CAT.SYSTEM, 'sys dll mui drv ocx cpl');

  // ── 결정적 난수 ──
  function rng(seed) {
    let s = seed >>> 0;
    return function () {
      s |= 0; s = (s + 0x6D2B79F5) | 0;
      let t = Math.imul(s ^ (s >>> 15), 1 | s);
      t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
      return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
  }
  const NOW = Date.UTC(2027, 0, 2, 1, 0, 0);
  function mtime(r, days) { return Math.round(NOW - r() * (days || 150) * 86400000); }

  function Dir(name, children, extra) {
    const d = { name: name, dir: true, children: children || [] };
    if (extra) Object.assign(d, extra);
    return d;
  }
  function File(name, size, extra) {
    const f = { name: name, size: Math.max(1, Math.round(size)) };
    if (extra) Object.assign(f, extra);
    return f;
  }
  function hash64(str) {
    let h1 = 2166136261, h2 = 0x9e3779b9;
    for (let i = 0; i < str.length; i++) {
      const c = str.charCodeAt(i);
      h1 ^= c; h1 = Math.imul(h1, 16777619);
      h2 = Math.imul(h2 ^ c, 0x85ebca6b); h2 ^= h2 >>> 13;
    }
    let out = '';
    let a = h1 >>> 0, b = h2 >>> 0, c3 = (h1 ^ h2) >>> 0, d = (h1 + h2) >>> 0;
    for (let r = 0; r < 4; r++) {
      for (const x of [a, b, c3, d]) out += (x >>> 0).toString(16).padStart(8, '0');
      a = Math.imul(a ^ b, 0x01000193) >>> 0; b = Math.imul(b ^ c3, 0x9e3779b1) >>> 0;
      c3 = Math.imul(c3 ^ d, 0x85ebca6b) >>> 0; d = Math.imul(d ^ a, 0xc2b2ae35) >>> 0;
    }
    return out.slice(0, 64);
  }

  // dir.children 에 count 개 파일을 total 바이트가 되도록 분배해 추가
  function spread(dir, count, totalBytes, exts, prefix, r) {
    const weights = [];
    let sumW = 0;
    for (let i = 0; i < count; i++) { const w = 0.35 + r() * 1.3; weights.push(w); sumW += w; }
    let remaining = Math.round(totalBytes);
    for (let i = 0; i < count; i++) {
      let sz;
      if (i === count - 1) sz = Math.max(1, remaining);
      else { sz = Math.max(1, Math.floor(totalBytes * weights[i] / sumW)); if (sz > remaining) sz = remaining; }
      remaining -= sz;
      const ext = exts[i % exts.length];
      const nm = (prefix || 'file') + '_' + String(i + 1).padStart(4, '0') + (ext ? '.' + ext : '');
      const ageDays = r() < 0.16 ? 365 + r() * 1600 : r() * 300;
      dir.children.push({ name: nm, size: sz, mtime: Math.round(NOW - ageDays * DAY_MS) });
    }
    return dir;
  }
  // count 개 파일을 균등 크기로: 각 sizeBytes
  function fill(dir, count, eachBytes, exts, prefix, r) {
    return spread(dir, count, count * eachBytes, exts, prefix, r);
  }

  // =========================================================================
  // C: 드라이브 (1TB, 시스템)
  // =========================================================================
  function makeC() {
    const r = rng(20270102);

    // ---- Windows ----
    const system32 = Dir('System32');
    system32.children.push({ name: 'ntoskrnl.exe', size: 14 * MB, mtime: mtime(r) });
    system32.children.push({ name: 'kernel32.dll', size: 0.8 * MB, mtime: mtime(r) });
    system32.children.push({ name: 'shell32.dll', size: 21 * MB, mtime: mtime(r) });
    spread(system32, 640, 9.55 * GB, ['dll', 'sys', 'exe', 'mui', 'dll'], 'systemmod', r);
    const winsxs = Dir('WinSxS');
    spread(winsxs, 900, 14.2 * GB, ['dll', 'manifest', 'mum', 'cab', 'dll'], 'amd64_microsoft_windows', r);
    const winInstaller = Dir('Installer');
    spread(winInstaller, 24, 2.1 * GB, ['msi', 'msp', 'msi'], 'pkg', r);
    const winTemp = Dir('Temp');
    spread(winTemp, 45, 0.9 * GB, ['tmp', 'log', 'tmp', 'cab'], 'tmp', r);
    const winFonts = Dir('Fonts');
    spread(winFonts, 220, 0.4 * GB, ['ttf', 'otf', 'ttc'], 'font', r);
    const winDrivers = Dir('drivers');
    spread(winDrivers, 80, 1.1 * GB, ['sys', 'dll'], 'driver', r);
    const softDist = Dir('SoftwareDistribution', [Dir('Download')]);
    spread(softDist.children[0], 35, 2.6 * GB, ['cab', 'esd', 'cab'], 'wu', r);
    const windows = Dir('Windows', [system32, winsxs, winInstaller, winTemp, winFonts, winDrivers, softDist]);

    // ---- Program Files ----
    const riotVal = Dir('VALORANT'); spread(riotVal, 320, 13.4 * GB, ['pak', 'bin', 'exe'], 'valorant', r);
    const riotLol = Dir('League of Legends'); spread(riotLol, 280, 11.2 * GB, ['pak', 'bin', 'dll'], 'lol', r);
    const pfRiot = Dir('Riot Games', [riotVal, riotLol]);
    const pfDocker = Dir('Docker', [Dir('Docker')]); spread(pfDocker.children[0], 60, 3.1 * GB, ['exe', 'dll', 'bin'], 'docker', r);
    const pfOffice = Dir('Microsoft Office', [Dir('root')]); spread(pfOffice.children[0], 140, 2.6 * GB, ['dll', 'exe', 'dat'], 'office', r);
    const pfChrome = Dir('Google', [Dir('Chrome', [Dir('Application')])]); spread(pfChrome.children[0].children[0], 45, 1.2 * GB, ['dll', 'exe', 'pak'], 'chrome', r);
    const pfNvidia = Dir('NVIDIA Corporation', [Dir('DisplayDriver')]); spread(pfNvidia.children[0], 12, 1.7 * GB, ['exe', 'dll', 'sys'], 'nvdrv', r);
    const pfCommon = Dir('Common Files'); spread(pfCommon, 90, 1.9 * GB, ['dll', 'exe', 'ocx'], 'common', r);
    const pfWindowsApps = Dir('WindowsApps'); spread(pfWindowsApps, 18, 2.4 * GB, ['dll', 'exe', 'pri'], 'uwp', r);
    const pfVlc = Dir('VideoLAN', [Dir('VLC')]); spread(pfVlc.children[0], 25, 0.2 * GB, ['dll', 'exe'], 'vlc', r);
    const pfGit = Dir('Git'); spread(pfGit, 70, 0.4 * GB, ['exe', 'dll', 'pack'], 'git', r);
    const pfDotnet = Dir('dotnet'); spread(pfDotnet, 50, 0.9 * GB, ['dll', 'exe', 'json'], 'dotnet', r);
    const pfIdea = Dir('JetBrains', [spread(Dir('IntelliJ IDEA 2026.1'), 60, 2.1 * GB, ['jar', 'dll', 'exe'], 'idea', r)]);
    const programFiles = Dir('Program Files', [pfRiot, pfDocker, pfOffice, pfChrome, pfNvidia, pfCommon, pfWindowsApps, pfVlc, pfGit, pfDotnet, pfIdea]);

    // ---- Program Files (x86) ----
    const steamCommon = Dir('common', [
      Dir('Cyberpunk 2077'), Dir('ELDEN RING'), Dir('Stardew Valley'), Dir('Hollow Knight')
    ]);
    spread(steamCommon.children[0], 60, 6.2 * GB, ['archive', 'bin', 'pak'], 'cyberpunk', r);
    spread(steamCommon.children[1], 48, 4.9 * GB, ['bdt', 'bin', 'chunk'], 'eldenring', r);
    spread(steamCommon.children[2], 22, 0.8 * GB, ['xnb', 'json', 'bin'], 'stardew', r);
    spread(steamCommon.children[3], 26, 1.4 * GB, ['assets', 'bin', 'dll'], 'hollow', r);
    const steamShader = Dir('shadercache'); spread(steamShader, 90, 1.6 * GB, ['bin', 'dat'], 'shader', r);
    const steamAppCache = Dir('appcache'); spread(steamAppCache, 30, 0.4 * GB, ['bin', 'dat', 'cache'], 'appcache', r);
    const steam = Dir('Steam', [Dir('steamapps', [steamCommon]), steamShader, steamAppCache]);
    const pf86Edge = Dir('Microsoft', [Dir('Edge', [spread(Dir('Application'), 40, 0.7 * GB, ['dll', 'exe', 'pak'], 'msedge', r)])]);
    const pf86Common = Dir('Common Files'); spread(pf86Common, 55, 1.1 * GB, ['dll', 'exe'], 'x86common', r);
    const pf86Kits = Dir('Windows Kits'); spread(pf86Kits, 32, 0.9 * GB, ['exe', 'dll', 'msi'], 'kits', r);
    const pf86IE = Dir('Internet Explorer'); spread(pf86IE, 14, 0.1 * GB, ['dll', 'exe'], 'ie', r);
    const programFilesX86 = Dir('Program Files (x86)', [steam, pf86Edge, pf86Common, pf86Kits, pf86IE]);

    // ---- ProgramData ----
    const pdDocker = Dir('Docker'); spread(pdDocker, 25, 2.2 * GB, ['bin', 'dat', 'log'], 'dockerdata', r);
    const pdPkgCache = Dir('Package Cache'); spread(pdPkgCache, 60, 2.9 * GB, ['cab', 'msi', 'exe'], 'vcache', r);
    pdPkgCache.children.push(File('Docker Desktop Installer.exe', 0.6 * GB, { cid: 'docker-installer' }));
    const pdNvidia = Dir('NVIDIA Corporation'); spread(pdNvidia, 16, 0.8 * GB, ['exe', 'dll', 'bin'], 'nvdata', r);
    const pdDefender = Dir('Microsoft', [spread(Dir('Windows Defender'), 20, 0.9 * GB, ['bin', 'dat', 'dll'], 'defender', r)]);
    const pdRiot = Dir('Riot Games'); spread(pdRiot, 10, 0.3 * GB, ['pak', 'dat'], 'riotdata', r);
    const pdAdobe = Dir('Adobe'); spread(pdAdobe, 14, 0.5 * GB, ['dat', 'bin'], 'adobedata', r);
    const programData = Dir('ProgramData', [pdDocker, pdPkgCache, pdNvidia, pdDefender, pdRiot, pdAdobe]);

    // ---- Users\mingyun\AppData ----
    const chromeDefault = Dir('Default');
    chromeDefault.children.push(File('Bookmarks', 0.3 * MB), File('Cookies', 0.6 * MB), File('Login Data', 0.2 * MB), File('History', 4 * MB), File('Web Data', 6 * MB), File('Preferences', 0.12 * MB));
    const chromeCache = spread(Dir('Cache'), 260, 1.75 * GB, ['bin', 'dat', 'bin'], 'f_0000', r);
    const chromeCodeCache = spread(Dir('Code Cache'), 150, 0.42 * GB, ['code', 'bin'], 'cc', r);
    // Code Cache\js 구조로 한 단계 더
    chromeCodeCache.children = [spread(Dir('js'), 150, 0.42 * GB, ['code', 'bin'], 'index', r)];
    const chromeSW = Dir('Service Worker', [spread(Dir('CacheStorage'), 90, 0.31 * GB, ['bin', 'dat'], 'sw', r)]);
    chromeDefault.children.push(chromeCache, chromeCodeCache, chromeSW);
    const chromeUserData = Dir('Google', [Dir('Chrome', [Dir('User Data', [chromeDefault])])]);

    const edgeDefault = Dir('Default');
    edgeDefault.children.push(File('Bookmarks', 0.2 * MB), File('History', 2 * MB), File('Cookies', 0.3 * MB), File('Preferences', 0.08 * MB));
    edgeDefault.children.push(Dir('Cache', [spread(Dir('Cache_Data'), 180, 1.25 * GB, ['bin', 'dat'], 'ed', r)]));
    edgeDefault.children.push(Dir('Code Cache', [spread(Dir('js'), 75, 0.3 * GB, ['code'], 'ej', r)]));
    const edgeUserData = Dir('Microsoft', [Dir('Edge', [Dir('User Data', [edgeDefault])])]);

    const discordLocal = Dir('Discord', [
      spread(Dir('Cache'), 60, 1.05 * GB, ['bin', 'dat'], 'dc', r),
      spread(Dir('Code Cache'), 80, 0.62 * GB, ['code', 'bin'], 'dcj', r),
      spread(Dir('GPUCache'), 12, 0.31 * GB, ['bin', 'dat'], 'gd', r),
      Dir('Local Storage', [File('leveldb.log', 2 * MB), File('000005.ldb', 30 * MB), File('000007.ldb', 18 * MB)]),
      spread(Dir('app-1.0.9174'), 15, 0.37 * GB, ['dll', 'exe', 'pak'], 'dcapp', r)
    ]);

    const slackLocal = Dir('Slack', [
      spread(Dir('Cache'), 50, 0.74 * GB, ['bin', 'dat'], 'sc', r),
      spread(Dir('Code Cache'), 40, 0.48 * GB, ['code', 'bin'], 'sj', r),
      spread(Dir('GPUCache'), 10, 0.18 * GB, ['bin', 'dat'], 'sg', r),
      Dir('Service Worker', [spread(Dir('CacheStorage'), 55, 0.25 * GB, ['bin'], 'sw', r)])
    ]);

    const vscode = spread(Dir('Microsoft VS Code'), 70, 1.1 * GB, ['dll', 'exe', 'pak', 'js'], 'vscode', r);
    const programs = Dir('Programs', [vscode, spread(Dir('Notion'), 25, 0.31 * GB, ['dll', 'exe', 'pak'], 'notion', r)]);

    const ideaCaches = Dir('JetBrains', [Dir('IntelliJIdea2026.1', [
      spread(Dir('caches'), 150, 1.9 * GB, ['bin', 'dat', 'bin'], 'cache', r),
      spread(Dir('index'), 90, 1.1 * GB, ['bin', 'dat'], 'idx', r),
      spread(Dir('tmp'), 20, 0.4 * GB, ['dat', 'tmp'], 'tmp', r)
    ])]);

    const dockerWsl = Dir('wsl', [Dir('disk', [File('docker_data.vhdx', 5.4 * GB)])]);
    const dockerLocal = Dir('Docker', [dockerWsl, spread(Dir('log'), 8, 0.1 * GB, ['log', 'json'], 'dockerlog', r)]);

    const riotLocal = Dir('Riot Games', [
      spread(Dir('Riot Client'), 30, 0.4 * GB, ['pak', 'json', 'dll'], 'riotclient', r),
      spread(Dir('VALORANT'), 25, 0.4 * GB, ['pak', 'bin'], 'riotval', r),
      spread(Dir('League of Legends'), 25, 0.4 * GB, ['pak', 'bin'], 'riotlol', r)
    ]);

    const nvidiaLocal = Dir('NVIDIA', [
      spread(Dir('DXCache'), 140, 2.8 * GB, ['bin', 'dat'], 'dx', r),
      spread(Dir('GLCache'), 25, 0.4 * GB, ['bin', 'dat'], 'gl', r)
    ]);

    const npmCache = Dir('npm-cache', [
      spread(Dir('_cacache'), 420, 1.05 * GB, ['bin', ''], 'sha512', r),
      spread(Dir('_logs'), 12, 10 * MB, ['log'], 'npm', r)
    ]);

    const pipCache = Dir('pip', [Dir('Cache', [spread(Dir('wheels'), 120, 0.7 * GB, ['whl', 'body'], 'wh', r), spread(Dir('http-v2'), 210, 1.1 * GB, ['body', 'hash'], 'h', r)])]);

    const tempLocal = spread(Dir('Temp'), 240, 3.7 * GB, ['tmp', 'log', 'dmp', 'tmp'], 'tmp', r);

    const crashDumps = Dir('CrashDumps');
    for (let i = 0; i < 9; i++) crashDumps.children.push(File('chrome.exe.' + (12000 + i) + '.dmp', (0.1 + r() * 0.2) * GB));

    const kakaoLocal = Dir('KakaoTalk', [
      spread(Dir('Cache'), 120, 0.9 * GB, ['dat', 'bin'], 'kakao', r),
      spread(Dir('user'), 60, 1.3 * GB, ['dat', 'db'], 'kakaouser', r)
    ]);

    const packages = Dir('Packages', [
      spread(Dir('Microsoft.WindowsStore_8wekyb3d8bbwe'), 14, 0.5 * GB, ['dat', 'bin', 'db'], 'store', r),
      spread(Dir('Microsoft.WindowsTerminal_8wekyb3d8bbwe'), 10, 0.3 * GB, ['dat', 'json', 'db'], 'wt', r),
      spread(Dir('Microsoft.YourPhone_8wekyb3d8bbwe'), 12, 0.4 * GB, ['dat', 'db'], 'phone', r),
      spread(Dir('SpotifyAB.SpotifyMusic_zpdnekdrzrea0'), 40, 1.1 * GB, ['dat', 'bin', 'db'], 'spm', r),
      spread(Dir('Microsoft.HEIFImageExtension_8wekyb3d8bbwe'), 6, 0.1 * GB, ['dll', 'dat'], 'heif', r),
      spread(Dir('Microsoft.DesktopAppInstaller_8wekyb3d8bbwe'), 8, 0.8 * GB, ['dll', 'exe', 'dat'], 'winget', r)
    ]);

    const orphanNox = Dir('NoxDownloader', [
      spread(Dir('data'), 40, 1.2 * GB, ['dat', 'bin'], 'noxdata', r),
      spread(Dir('logs'), 25, 0.4 * GB, ['log', 'txt'], 'noxlog', r)
    ]);
    const orphanPhoto = Dir('OldPhotoSuite', [
      spread(Dir('cache'), 80, 1.5 * GB, ['dat', 'bin', 'cache'], 'opsc', r),
      spread(Dir('library'), 30, 0.8 * GB, ['db', 'dat'], 'opslib', r)
    ]);

    const inetCache = Dir('Microsoft', [Dir('Windows', [
      spread(Dir('INetCache'), 40, 0.18 * GB, ['tmp', 'dat', 'js'], 'inetc', r),
      spread(Dir('Explorer'), 12, 0.06 * GB, ['dat', 'db'], 'iconcache', r)
    ])]);
    const connected = spread(Dir('ConnectedDevicesPlatform'), 4, 50 * MB, ['dat', 'db'], 'cdp', r);

    const localBase = Dir('Local', [
      chromeUserData, edgeUserData, discordLocal, slackLocal, programs, ideaCaches, dockerLocal, riotLocal,
      nvidiaLocal, npmCache, pipCache, tempLocal, crashDumps, kakaoLocal, packages, orphanNox, orphanPhoto,
      inetCache, connected
    ]);
    // Local 안에 Microsoft 폴더는 inetCache 하나 → Edge 경로가 Local\Microsoft\Edge\... 로 합쳐지도록 재구성
    const msFolder = Dir('Microsoft', [Dir('Edge', [Dir('User Data', [edgeDefault])])]);
    msFolder.children.push(Dir('Windows', [
      spread(Dir('INetCache'), 40, 0.18 * GB, ['tmp', 'dat', 'js'], 'inetc', r),
      spread(Dir('Explorer'), 12, 0.06 * GB, ['dat', 'db'], 'iconcache', r)
    ]));
    // localBase 에서 edgeUserData, inetCache 제거 후 msFolder 추가
    localBase.children = localBase.children.filter(function (c) { return c !== edgeUserData && c !== inetCache; });
    localBase.children.splice(2, 0, msFolder);

    const teamsRoaming = Dir('Microsoft', [Dir('Teams', [
      spread(Dir('Cache'), 40, 0.55 * GB, ['bin', 'dat'], 'tcache', r),
      spread(Dir('Code Cache'), 20, 0.2 * GB, ['code'], 'tcode', r),
      File('settings.json', 0.02 * MB)
    ])]);
    const roamingBase = Dir('Roaming', [
      spread(Dir('Discord'), 30, 0.5 * GB, ['json', 'dat', 'ldb'], 'rdisc', r),
      spread(Dir('Slack'), 20, 0.4 * GB, ['dat', 'ldb', 'json'], 'rslack', r),
      spread(Dir('KakaoTalk'), 45, 0.9 * GB, ['dat', 'db', 'json'], 'rkakao', r),
      teamsRoaming,
      spread(Dir('Spotify'), 30, 0.6 * GB, ['dat', 'db', 'bin'], 'rspot', r),
      spread(Dir('Adobe', [Dir('Common')]), 18, 0.3 * GB, ['dat', 'bin'], 'radobe', r),
      Dir('Code', [Dir('User', [File('settings.json', 0.12 * MB), File('state.vscdb', 4 * MB), Dir('workspaceStorage', [File('state.vscdb', 8 * MB)])])]),
      spread(Dir('npm'), 6, 0.2 * GB, ['json', 'bin'], 'rnpm', r)
    ]);
    const localLow = Dir('LocalLow', [
      spread(Dir('Unity', [Dir('DefaultCompany', [Dir('MyGame')])]).children[0].children[0], 30, 0.25 * GB, ['dat', 'assets', 'log'], 'unity', r),
      spread(Dir('Oracle', [Dir('Java')]), 5, 0.1 * GB, ['jar', 'dat'], 'rjava', r)
    ]);
    const appData = Dir('AppData', [localBase, roamingBase, localLow]);

    // ---- 홈 폴더 ----
    const docs = Dir('Documents', [
      spread(Dir('Work'), 90, 5.6 * GB, ['docx', 'xlsx', 'pptx', 'pdf'], 'work', r),
      spread(Dir('Reports'), 40, 2.4 * GB, ['pdf', 'xlsx'], 'report', r),
      spread(Dir('Photos'), 220, 3.1 * GB, ['jpg', 'png', 'jpg'], 'img', r),
      spread(Dir('Taxes_2026'), 25, 1.2 * GB, ['pdf', 'xlsx', 'hwp'], 'tax', r),
      spread(Dir('개인문서'), 60, 1.9 * GB, ['hwp', 'pdf', 'docx'], '개인', r)
    ]);

    const dlInstallers = Dir('Installers');
    dlInstallers.children.push(
      File('Docker Desktop Installer.exe', 0.6 * GB, { cid: 'docker-installer' }), File('Adobe_Photoshop_2026.msi', 2.9 * GB),
      File('IntelliJ_IDEA_2026.1.exe', 1.1 * GB), File('SteamSetup.exe', 18 * MB, { cid: 'steam-setup' }),
      File('NodeJS_22.14_x64.msi', 32 * MB), File('JetBrains_Toolbox.exe', 140 * MB),
      File('VSCodeUserSetup-x64.exe', 108 * MB), File('RiotClientInstaller.exe', 24 * MB)
    );
    spread(dlInstallers, 6, 2.88 * GB, ['exe', 'msi', 'msix'], 'installer', r);
    const dlArchives = Dir('Archives');
    dlArchives.children.push(File('backup_2026.zip', 3.2 * GB, { cid: 'backup-2026' }), File('photos_2025.7z', 1.8 * GB));
    dlArchives.children.push(File('Win11_24H2_Korean (1).iso', 5.6 * GB, { cid: 'win11-iso' }));
    spread(dlArchives, 8, 1.9 * GB, ['zip', 'rar', '7z'], 'archive', r);
    const dlIso = Dir('ISO');
    dlIso.children.push(File('Win11_24H2_Korean.iso', 5.6 * GB, { cid: 'win11-iso' }), File('memtest86.iso', 30 * MB), File('ubuntu-22.04-mini.iso', 170 * MB));
    const dlVideos = Dir('Videos');
    dlVideos.children.push(File('vacation_jeju_4k.mp4', 1.4 * GB, { cid: 'jeju-4k' }), File('kids_recital_2026.mp4', 0.6 * GB), File('plane_spotting.mp4', 0.4 * GB));
    const dlFiles = spread(Dir('Files'), 22, 0.7 * GB, ['pdf', 'docx', 'xlsx', 'hwp', 'zip'], 'download', r);
    dlFiles.children.push(File('backup_2026 (copy).zip', 3.2 * GB, { cid: 'backup-2026' }), File('SteamSetup (1).exe', 18 * MB, { cid: 'steam-setup' }));
    const downloads = Dir('Downloads', [dlInstallers, dlArchives, dlIso, dlVideos, dlFiles]);

    const videosRecordings = spread(Dir('Recordings'), 9, 3.2 * GB, ['mp4', 'mov'], 'rec', r);
    videosRecordings.children.push(File('vacation_jeju_4k_copy.mp4', 1.4 * GB, { cid: 'jeju-4k' }));
    const videos = Dir('Videos', [
      spread(Dir('Movies'), 12, 26.3 * GB, ['mkv', 'mp4', 'mp4'], 'movie', r),
      spread(Dir('Series'), 24, 8.9 * GB, ['mp4', 'mkv'], 'episode', r),
      videosRecordings
    ]);
    const pics2026 = spread(Dir('2026'), 320, 3.4 * GB, ['jpg', 'jpg', 'png'], 'IMG_2026', r);
    pics2026.children.push(File('IMG_2026_family_trip.jpg', 18 * MB, { cid: 'family-trip-jpg' }));
    const picShots = spread(Dir('Screenshots'), 140, 0.5 * GB, ['png'], 'Screenshot', r);
    picShots.children.push(File('IMG_2026_family_trip.jpg', 18 * MB, { cid: 'family-trip-jpg' }));
    const pictures = Dir('Pictures', [pics2026,
      spread(Dir('2025'), 280, 2.9 * GB, ['jpg', 'heic', 'jpg'], 'IMG_2025', r),
      picShots
    ]);
    const desktop = spread(Dir('Desktop'), 30, 0.6 * GB, ['lnk', 'docx', 'pdf', 'png', 'zip'], 'desk', r);

    const gradle = Dir('.gradle', [spread(Dir('caches'), 300, 2.2 * GB, ['bin', 'jar', 'lock'], 'gradle', r), spread(Dir('wrapper'), 20, 0.4 * GB, ['zip', 'jar'], 'wrapper', r)]);
    const cargo = Dir('.cargo', [spread(Dir('registry'), 260, 1.15 * GB, ['crate', 'bin', 'json'], 'crate', r)]);
    const nuget = Dir('.nuget', [spread(Dir('packages'), 180, 0.9 * GB, ['dll', 'nupkg', 'xml'], 'pkg', r)]);
    const npmHome = Dir('.npm', [spread(Dir('_cacache'), 120, 0.3 * GB, ['bin', ''], 'sha512', r)]);
    const vscodeExt = Dir('.vscode', [spread(Dir('extensions'), 110, 1.45 * GB, ['js', 'json', 'vsix', 'dll'], 'ext', r)]);
    const m2 = Dir('.m2', [spread(Dir('repository'), 95, 0.58 * GB, ['jar', 'pom', 'xml'], 'm2', r)]);

    const projects = Dir('projects', [
      spread(Dir('DiskScope'), 120, 0.4 * GB, ['obj', 'cpp', 'h', 'hpp', 'js', 'cs', 'png'], 'ds', r),
      spread(Dir('valorant-store'), 90, 0.5 * GB, ['apk', 'java', 'kt', 'png', 'json'], 'vs', r),
      spread(Dir('gps-route-sim'), 70, 0.3 * GB, ['apk', 'java', 'xml', 'png'], 'gps', r),
      spread(Dir('es-r929'), 240, 1.2 * GB, ['java', 'class', 'dex', 'smali'], 'es', r),
      spread(Dir('cpp11-ipc'), 60, 0.2 * GB, ['obj', 'cpp', 'h', 'pdb'], 'ipc', r),
      spread(Dir('scratch'), 80, 1.3 * GB, ['bin', 'dat', 'tmp', 'iso'], 'scratch', r)
    ]);
    const nodeModules = spread(Dir('node_modules'), 420, 0.9 * GB, ['js', 'ts', 'json', 'map'], 'pkgfile', r);
    const source = Dir('source', [Dir('repos', [
      Dir('web-frontend', [nodeModules]),
      spread(Dir('api-server'), 60, 0.5 * GB, ['js', 'json', 'ts'], 'api', r),
      spread(Dir('ml-notes'), 40, 0.7 * GB, ['ipynb', 'csv', 'py'], 'ml', r)
    ])]);

    const oneDrive = Dir('OneDrive', [
      File('cloud_photos_2025.zip', 4.2 * GB, { cloud: true }),
      File('video_project_backup.prproj', 1.8 * GB, { cloud: true }),
      Dir('Documents', [
        File('contract_2026.pdf', 120 * MB, { cloud: true }),
        File('meeting_notes.docx', 8 * MB, { cloud: true }),
        File('product_demo_4k.mp4', 2.6 * GB, { cloud: true })
      ])
    ]);
    const home = Dir('mingyun', [
      appData, docs, downloads, videos, pictures, desktop, oneDrive,
      gradle, cargo, nuget, npmHome, vscodeExt, m2, projects, source,
      File('NTUSER.DAT', 48 * MB), File('.gitconfig', 2 * KB), File('.bash_history', 64 * KB)
    ]);
    const users = Dir('Users', [home,
      Dir('Public', [spread(Dir('Documents'), 20, 0.8 * GB, ['pdf', 'docx', 'jpg'], 'pubdoc', r), spread(Dir('Downloads'), 8, 0.3 * GB, ['zip', 'exe'], 'pubdl', r), spread(Dir('Desktop'), 10, 0.2 * GB, ['jpg', 'txt'], 'pubdesk', r)]),
      Dir('Default', [File('NTUSER.DAT', 16 * MB)])
    ]);

    // ---- 기타 루트 ----
    const recycle = Dir('$Recycle.Bin', [Dir('S-1-5-21-3174862052-1967345317-2846510233-1001', [
      File('vacation_old_4k.mp4', 1.8 * GB), File('setup_old.exe', 0.6 * GB), File('folder_backup.zip', 0.9 * GB),
      spread(Dir('photos_old'), 40, 0.9 * GB, ['jpg', 'png'], 'del', r)
    ])]);
    const svi = Dir('System Volume Information', [Dir('{6b2f1c1a-9d2e-4d7b-a0d6-3f7d1f9a6c21}', [spread(Dir('{3808876b-c176-4e48-b7ae-04046e6cc752}'), 12, 0.8 * GB, ['bin'], 'shadow', r)])]);
    const recovery = spread(Dir('Recovery'), 6, 0.5 * GB, ['wim', 'log', 'bin'], 'recovery', r);
    const perfLogs = Dir('PerfLogs', [File('PerfLog.log', 8 * MB)]);

    const root = Dir('C:', [
      windows, programFiles, programFilesX86, programData, users, recycle, svi, recovery, perfLogs,
      File('pagefile.sys', 16 * GB), File('swapfile.sys', 0.3 * GB), File('hiberfil.sys', 6.4 * GB), File('bootmgr', 0.4 * MB)
    ]);
    return root;
  }

  // =========================================================================
  // D: 드라이브 (2TB, 데이터)
  // =========================================================================
  function makeD() {
    const r = rng(777001);
    const steamCommon = Dir('common', [
      Dir('Black Desert'), Dir("Baldur's Gate 3"), Dir('Counter-Strike 2'), Dir('Grand Theft Auto V'), Dir('Microsoft Flight Simulator')
    ]);
    spread(steamCommon.children[0], 80, 78 * GB, ['paz', 'bin', 'dat'], 'bdo', r);
    spread(steamCommon.children[1], 70, 142 * GB, ['pak', 'lsv', 'bin'], 'bg3', r);
    spread(steamCommon.children[2], 40, 38 * GB, ['vpk', 'bin'], 'cs2', r);
    spread(steamCommon.children[3], 60, 112 * GB, ['rpf', 'bin', 'dat'], 'gtav', r);
    spread(steamCommon.children[4], 50, 190 * GB, ['fsarchive', 'bin', 'dat'], 'msfs', r);
    const games = Dir('Games', [
      Dir('SteamLibrary', [Dir('steamapps', [steamCommon]), spread(Dir('shadercache'), 60, 8 * GB, ['bin', 'dat'], 'dshader', r)]),
      Dir('EpicGames', [spread(Dir('Fortnite'), 30, 52 * GB, ['pak', 'bin', 'dat'], 'fn', r)])
    ]);
    const media = Dir('Media', [
      spread(Dir('Movies_4K'), 20, 210 * GB, ['mkv', 'mkv', 'mp4'], 'uhdmovie', r),
      spread(Dir('Drama'), 36, 86 * GB, ['mkv', 'mp4'], 'drama', r),
      spread(Dir('Music'), 420, 24 * GB, ['flac', 'mp3', 'flac'], 'track', r),
      spread(Dir('Photos_Backup'), 1400, 64 * GB, ['jpg', 'arw', 'jpg'], 'DSC', r)
    ]);
    const backup = Dir('Backup', [
      spread(Dir('PC_Backup_2026-11'), 40, 118 * GB, ['vhdx', 'zip', 'bin'], 'pcbk', r),
      spread(Dir('Phone_Backup'), 60, 38 * GB, ['zip', 'jpg', 'mp4'], 'phonebk', r),
      spread(Dir('Documents_Backup'), 80, 56 * GB, ['pdf', 'docx', 'hwp', 'zip'], 'docbk', r),
      spread(Dir('SystemImages'), 6, 44 * GB, ['wim', 'vhdx'], 'sysimg', r)
    ]);
    const downloads = Dir('Downloads', [
      spread(Dir('Installers'), 14, 22 * GB, ['exe', 'msi', 'iso'], 'dl', r),
      spread(Dir('Torrents'), 8, 22 * GB, ['mkv', 'iso', 'zip'], 'torrent', r)
    ]);
    const vm = Dir('VM', [
      File('Ubuntu_Dev.vhdx', 90 * GB, { sparse: true, allocFrac: 0.12 }),
      File('Win11_Test.vhdx', 30 * GB, { sparse: true, allocFrac: 0.35 }),
      spread(Dir('Snapshots'), 6, 4 * GB, ['bin', 'vmsn'], 'snap', r)
    ]);
    return Dir('D:', [games, media, backup, downloads, vm]);
  }

  // =========================================================================
  // 트리 정규화: id/부모/경로/카테고리/롤업 계산
  // =========================================================================
  function classifyNode(node, parentCat, depth) {
    let cat = parentCat;
    const lname = node.name.toLowerCase();
    if (node.dir) {
      if (Object.prototype.hasOwnProperty.call(DIR_RULES, lname)) cat |= DIR_RULES[lname];
      if (depth === 1 && lname === 'windows') cat |= CAT.SYSTEM;
    } else {
      const dot = lname.lastIndexOf('.');
      if (dot > 0 && dot < lname.length - 1 && lname.length - dot - 1 <= 16) {
        const ext = lname.slice(dot + 1);
        if (Object.prototype.hasOwnProperty.call(EXT_RULES, ext)) cat |= EXT_RULES[ext];
      }
      if (parentCat & CAT.SYSTEM) cat &= ~CAT.INSTALLER;
    }
    return cat | 0;
  }

  function buildVolume(rootName) {
    const root = rootName === 'C:' ? makeC() : makeD();
    root.name = rootName;
    const nodes = [];
    const pathIndex = new Map();

    (function walk(node, parent, depth, parentPath) {
      node.i = nodes.length;
      nodes.push(node);
      node.parent = parent ? parent.i : -1;
      node.dir = !!node.dir;
      node.path = depth === 0 ? node.name : (parentPath + '\\' + node.name);
      node.depth = depth;
      node.flags = node.dir ? 1 : 0;  // 1 = kFlagDirectory
      if (node.cloud) node.flags |= FLAGS.CLOUD_RECALL;
      if (node.sparse) node.flags |= FLAGS.SPARSE;
      if (node.dir) {
        node.ext = '';
      } else {
        const dot = node.name.lastIndexOf('.');
        node.ext = (dot > 0 && dot < node.name.length - 1 && node.name.length - dot - 1 <= 16) ? node.name.slice(dot + 1).toLowerCase() : '';
        if (node.cloud) {
          node.alloc = 0;  // 온라인 전용 스텁 — 로컬 할당 없음
        } else if (node.sparse) {
          const frac = node.allocFrac || 0.1;
          node.alloc = Math.max(4096, Math.ceil((node.size * frac) / 4096) * 4096);
        } else {
          node.alloc = Math.ceil(node.size / 4096) * 4096;
        }
        node.files = 0; node.childCount = 0;
      }
      // 부모 카테고리는 이미 계산되어 있으므로 자식 순회 전에 분류한다
      node.cat = classifyNode(node, parent ? (parent.cat | 0) : 0, depth);
      if (node.dir) {
        let size = 0, alloc = 0, files = 0;
        for (const c of node.children) {
          walk(c, node, depth + 1, node.path);
          size += c.size; alloc += c.alloc; files += c.dir ? c.files : 1;
        }
        node.size = size; node.alloc = alloc; node.files = files; node.childCount = node.children.length;
      }
      if (!node.mtime) {
        if (node.dir) {
          node.mtime = NOW - 30 * DAY_MS;
        } else {
          // 명시 파일도 결정적이고 다양한 연령(20일~약 4년)을 갖도록
          let h = 0;
          for (let k = 0; k < node.name.length; k++) h = (Math.imul(h, 31) + node.name.charCodeAt(k)) >>> 0;
          node.mtime = NOW - (20 + (h % 1400)) * DAY_MS;
        }
      }
      pathIndex.set(node.path.toLowerCase(), node);
    })(root, null, 0, '');

    const tree = { root: root, nodes: nodes, pathIndex: pathIndex };
    // 고아 AppData 폴더 태깅 (C# AppDataMapper → ds_tag_category_by_names 와 동일 역할)
    for (const [base, name] of ORPHAN_DIRS) {
      const baseNode = pathIndex.get(base.toLowerCase());
      if (!baseNode) continue;
      const child = baseNode.children.find(function (c) { return c.name.toLowerCase() === name.toLowerCase(); });
      if (child) tagSubtree(child, CAT.ORPHAN);
    }
    return tree;
  }

  function tagSubtree(node, mask) {
    node.cat |= mask;
    if (node.dir) for (const c of node.children) tagSubtree(c, mask);
  }

  const ORPHAN_DIRS = [
    ['C:\\Users\\mingyun\\AppData\\Local', 'NoxDownloader'],
    ['C:\\Users\\mingyun\\AppData\\Local', 'OldPhotoSuite']
  ];

  // =========================================================================
  // AppData 앱별 매핑 샘플 (AppDataMapper 결과와 같은 모양)
  // =========================================================================
  const LA = 'C:\\Users\\mingyun\\AppData\\Local';
  const RA = 'C:\\Users\\mingyun\\AppData\\Roaming';
  const HOME = 'C:\\Users\\mingyun';
  const PF86 = 'C:\\Program Files (x86)';

  const APPDATA_GROUPS = [
    { id: 'chrome', name: 'Google Chrome', publisher: 'Google LLC', kind: 'rule', confidence: 'exact', safety: 'safe', ruleId: 'chrome-cache',
      note: '브라우저 캐시 — 삭제해도 로그인·북마크에는 영향 없음',
      paths: [LA + '\\Google\\Chrome\\User Data\\Default\\Cache', LA + '\\Google\\Chrome\\User Data\\Default\\Code Cache', LA + '\\Google\\Chrome\\User Data\\Default\\Service Worker'] },
    { id: 'edge', name: 'Microsoft Edge', publisher: 'Microsoft Corporation', kind: 'rule', confidence: 'exact', safety: 'safe', ruleId: 'edge-cache',
      note: '브라우저 캐시 — 자동 재생성',
      paths: [LA + '\\Microsoft\\Edge\\User Data\\Default\\Cache\\Cache_Data', LA + '\\Microsoft\\Edge\\User Data\\Default\\Code Cache'] },
    { id: 'discord', name: 'Discord', publisher: 'Discord Inc.', kind: 'rule', confidence: 'exact', safety: 'safe', ruleId: 'discord-cache',
      note: '앱 캐시·GPU 셰이더 캐시 — 삭제해도 설정 유지',
      paths: [LA + '\\Discord\\Cache', LA + '\\Discord\\Code Cache', LA + '\\Discord\\GPUCache'] },
    { id: 'slack', name: 'Slack', publisher: 'Slack Technologies', kind: 'rule', confidence: 'inferred', safety: 'safe', ruleId: 'slack-cache',
      note: '앱 캐시 — 설치 목록과 정확히 일치하지 않아 추정 매칭',
      paths: [LA + '\\Slack\\Cache', LA + '\\Slack\\Code Cache', LA + '\\Slack\\GPUCache', LA + '\\Slack\\Service Worker'] },
    { id: 'vscode', name: 'Visual Studio Code', publisher: 'Microsoft Corporation', kind: 'folder', confidence: 'exact', safety: 'caution', ruleId: 'vscode',
      note: '설치된 프로그램과 사용자 설정 — 삭제 대신 제거 프로그램 사용 권장',
      paths: [LA + '\\Programs\\Microsoft VS Code', RA + '\\Code\\User'] },
    { id: 'jetbrains', name: 'JetBrains IntelliJ IDEA 2026.1', publisher: 'JetBrains s.r.o.', kind: 'rule', confidence: 'exact', safety: 'safe', ruleId: 'jetbrains-caches',
      note: 'IDE 캐시·색인 — 삭제 시 다음 실행에서 재색인',
      paths: [LA + '\\JetBrains\\IntelliJIdea2026.1\\caches', LA + '\\JetBrains\\IntelliJIdea2026.1\\index', LA + '\\JetBrains\\IntelliJIdea2026.1\\tmp'] },
    { id: 'docker', name: 'Docker Desktop', publisher: 'Docker Inc.', kind: 'registry', confidence: 'exact', safety: 'caution', ruleId: 'docker-desktop',
      note: 'WSL 가상 디스크 — 이미지·컨테이너 데이터 포함, 삭제 전 docker system prune 권장',
      paths: [LA + '\\Docker'] },
    { id: 'riot', name: 'Riot Games', publisher: 'Riot Games, Inc.', kind: 'registry', confidence: 'exact', safety: 'caution', ruleId: 'riot-games',
      note: '게임 클라이언트 데이터 — 설치 폴더와 별개로 남는 로그·캐시',
      paths: [LA + '\\Riot Games'] },
    { id: 'steam', name: 'Steam', publisher: 'Valve Corporation', kind: 'registry', confidence: 'exact', safety: 'safe', ruleId: 'steam-cache',
      note: '셰이더·앱 캐시 — 게임 실행 시 재생성',
      paths: [PF86 + '\\Steam\\steamapps\\shadercache', PF86 + '\\Steam\\appcache'] },
    { id: 'nvidia', name: 'NVIDIA 셰이더 캐시', publisher: 'NVIDIA Corporation', kind: 'rule', confidence: 'exact', safety: 'safe', ruleId: 'nvidia-shader-cache',
      note: 'DXCache/GLCache — 자동 재생성',
      paths: [LA + '\\NVIDIA\\DXCache', LA + '\\NVIDIA\\GLCache'] },
    { id: 'npm', name: 'npm 캐시', publisher: 'OpenJS Foundation', kind: 'rule', confidence: 'exact', safety: 'safe', ruleId: 'npm-cache',
      note: 'npm 패키지 캐시 — `npm cache clean --force` 로도 정리',
      paths: [LA + '\\npm-cache', HOME + '\\.npm'] },
    { id: 'pip', name: 'pip 캐시', publisher: 'Python Packaging Authority', kind: 'rule', confidence: 'exact', safety: 'safe', ruleId: 'pip-cache',
      note: 'pip 휠/HTTP 캐시 — 재다운로드됨',
      paths: [LA + '\\pip\\Cache'] },
    { id: 'gradle', name: 'Gradle 캐시', publisher: 'Gradle Inc.', kind: 'rule', confidence: 'exact', safety: 'safe', ruleId: 'gradle-cache',
      note: 'Gradle 의존성 캐시 — 다음 빌드 때 재다운로드',
      paths: [HOME + '\\.gradle\\caches'] },
    { id: 'cargo', name: 'Cargo 레지스트리', publisher: 'Rust Foundation', kind: 'rule', confidence: 'exact', safety: 'safe', ruleId: 'cargo-registry',
      note: 'Rust 크레이트 소스 캐시 — 재다운로드됨',
      paths: [HOME + '\\.cargo\\registry'] },
    { id: 'nuget', name: 'NuGet 패키지', publisher: 'Microsoft Corporation', kind: 'rule', confidence: 'exact', safety: 'safe', ruleId: 'nuget-packages',
      note: 'NuGet 전역 패키지 캐시 — 복원 시 재다운로드',
      paths: [HOME + '\\.nuget\\packages'] },
    { id: 'kakao', name: 'KakaoTalk', publisher: 'Kakao Corp.', kind: 'registry', confidence: 'exact', safety: 'caution', ruleId: 'kakaotalk',
      note: '채팅 캐시(안전)와 설정·대화 DB(주의)가 섞여 있음',
      paths: [LA + '\\KakaoTalk\\Cache', RA + '\\KakaoTalk'],
      pathSafety: { 0: 'safe', 1: 'caution' } },
    { id: 'teams', name: 'Microsoft Teams', publisher: 'Microsoft Corporation', kind: 'rule', confidence: 'inferred', safety: 'safe', ruleId: 'teams-cache',
      note: '클래식 Teams 캐시 — 재생성됨',
      paths: [RA + '\\Microsoft\\Teams\\Cache', RA + '\\Microsoft\\Teams\\Code Cache'] },
    { id: 'temp', name: 'Windows 임시 폴더', publisher: 'Microsoft Windows', kind: 'system', confidence: 'exact', safety: 'safe', ruleId: 'user-temp',
      note: '사용자 Temp — 열려 있는 파일은 건너뛰고 삭제됨',
      paths: [LA + '\\Temp'] },
    { id: 'crashdumps', name: 'CrashDumps (크래시 덤프)', publisher: 'Microsoft Windows', kind: 'system', confidence: 'exact', safety: 'safe', ruleId: 'crashdumps',
      note: '앱 크래시 덤프 — 디버깅용이 아니면 삭제 가능',
      paths: [LA + '\\CrashDumps'] },
    { id: 'uwp', name: 'Microsoft Store 앱 (UWP)', publisher: 'Microsoft Corporation', kind: 'uwp', confidence: 'exact', safety: 'caution', ruleId: 'uwp-packages',
      note: '앱별 데이터·다운로드 캐시 — 앱 설정 화면에서 초기화 권장',
      paths: [LA + '\\Packages'] },
    { id: 'inetcache', name: 'Windows Internet 캐시', publisher: 'Microsoft Windows', kind: 'system', confidence: 'exact', safety: 'safe', ruleId: 'windows-inetcache',
      note: 'INetCache·아이콘 캐시 — 자동 재생성',
      paths: [LA + '\\Microsoft\\Windows\\INetCache', LA + '\\Microsoft\\Windows\\Explorer'] },
    { id: 'spotify', name: 'Spotify', publisher: 'Spotify AB', kind: 'rule', confidence: 'inferred', safety: 'caution', ruleId: 'spotify-data',
      note: '오프라인 곡·로그인 데이터가 섞여 있음',
      paths: [RA + '\\Spotify'] },
    { id: 'adobe', name: 'Adobe 공용 데이터', publisher: 'Adobe Inc.', kind: 'rule', confidence: 'inferred', safety: 'caution', ruleId: 'adobe-common',
      note: 'Adobe 앱 공용 캐시·설정',
      paths: [RA + '\\Adobe\\Common'] },
    { id: 'orphan-nox', name: 'NoxDownloader', publisher: '', kind: 'orphan', confidence: 'unknown', safety: 'caution', orphan: true, ruleId: null,
      note: '설치 목록·알려진 앱과 일치하지 않는 잔여 폴더 — 삭제 전 내용 확인',
      paths: [LA + '\\NoxDownloader'] },
    { id: 'orphan-photo', name: 'OldPhotoSuite', publisher: '', kind: 'orphan', confidence: 'unknown', safety: 'caution', orphan: true, ruleId: null,
      note: '설치 목록·알려진 앱과 일치하지 않는 잔여 폴더 — 삭제 전 내용 확인',
      paths: [LA + '\\OldPhotoSuite'] }
  ];

  // =========================================================================
  // MockBackend — NativeBridge 와 같은 인터페이스(모두 Promise 반환)
  // =========================================================================
  class MockBackend {
    constructor() {
      this.mode = 'demo';
      this.native = false;
      this.trees = {};
      this.volumes = [];
      this.activeVolume = 'C:';
      this.state = 0;  // 0 idle,1 scanning,2 completed
      this.elapsedMs = 0;
      this.progressCb = null;
      this._scan = null;
      this._moveQueue = [];
      this._appdataCache = null;
      this._issues = null;
      this._sampleSnapshots = null;
    }

    _tree(vol) {
      const v = vol || this.activeVolume || 'C:';
      if (!this.trees[v]) this.trees[v] = buildVolume(v);
      return this.trees[v];
    }

    async init() {
      // 볼륨 메타 계산 (트리 크기 기반)
      const c = this._tree('C:');
      const d = this._tree('D:');
      const cTotal = 953.9 * GB, dTotal = 1862.6 * GB;
      const cUsed = c.root.size + 3.8 * GB, dUsed = d.root.size + 14.0 * GB;
      this.volumes = [
        { root: 'C:\\', name: 'C:', label: 'Windows', fs: 'NTFS', total: cTotal, free: Math.max(0, cTotal - cUsed), fixed: true },
        { root: 'D:\\', name: 'D:', label: 'Data', fs: 'NTFS', total: dTotal, free: Math.max(0, dTotal - dUsed), fixed: true }
      ];
      return { mode: 'demo', native: false, platform: 'browser-demo', volumes: this.volumes, rulesLoaded: 41, isAdmin: false };
    }

    async listVolumes() { return this.volumes; }

    onProgress(cb) { this.progressCb = cb; }

    async scanStart(volume) {
      if (this._scan && this._scan.timer) clearInterval(this._scan.timer);
      const v = (volume || 'C:').replace(/\\$/, '');
      this.activeVolume = v;
      const tree = this._tree(v);
      this.state = 1;
      this._appdataCache = null;
      this._issues = {
        total: v === 'C:' ? 3 : 1,
        items: v === 'C:'
          ? [
              { path: 'C:\\System Volume Information', error: 'access_denied', code: 5 },
              { path: 'C:\\$Recycle.Bin\\S-1-5-21-3174862052-1967345317-2846510233-1001', error: 'access_denied', code: 5 },
              { path: 'C:\\Users\\Default\\AppData\\Local\\Microsoft\\Windows\\WebCache', error: 'access_denied', code: 5 }
            ]
          : [{ path: 'D:\\System Volume Information', error: 'access_denied', code: 5 }]
      };
      const totalNodes = tree.nodes.length;
      const totalBytes = tree.root.size;
      const dur = 1500;
      const start = performance.now();
      const paths = v === 'C:'
        ? ['C:\\', 'C:\\Windows\\System32', 'C:\\Program Files\\Riot Games\\VALORANT', 'C:\\Users\\mingyun\\AppData\\Local', 'C:\\Users\\mingyun\\AppData\\Local\\Temp', 'C:\\ProgramData\\Package Cache', 'C:\\Users\\mingyun\\Videos']
        : ['D:\\', 'D:\\Games\\SteamLibrary', 'D:\\Media\\Movies_4K', 'D:\\Backup', 'D:\\VM'];
      const emit = () => {
        const t = Math.min(1, (performance.now() - start) / dur);
        const p = 1 - Math.pow(1 - t, 1.7);
        this.elapsedMs = Math.round((performance.now() - start));
        const prog = {
          state: t < 1 ? 1 : 2,
          errorCode: 0,
          percent: Math.round(p * 100),
          itemsScanned: Math.round(totalNodes * p),
          filesScanned: Math.round(tree.root.files * p),
          dirsScanned: Math.round((totalNodes - tree.root.files) * p),
          bytesSeen: Math.round(totalBytes * p),
          elapsedMs: this.elapsedMs,
          path: paths[Math.min(paths.length - 1, Math.floor(p * paths.length))]
        };
        if (this.progressCb) this.progressCb(prog);
        if (t >= 1) {
          clearInterval(this._scan.timer);
          this._scan.timer = null;
          this.state = 2;
        }
      };
      this._scan = { timer: setInterval(emit, 50), volume: v };
      emit();
      return { started: true, mode: 'demo' };
    }

    async cancelScan() {
      if (this._scan && this._scan.timer) {
        clearInterval(this._scan.timer);
        this._scan.timer = null;
        this.state = 3;
        if (this.progressCb) this.progressCb({ state: 3, errorCode: 0, percent: 0, itemsScanned: 0, bytesSeen: 0, elapsedMs: this.elapsedMs, filesScanned: 0, dirsScanned: 0 });
      }
    }

    async getVolumeStats() {
      const tree = this._tree();
      const vol = this.volumes.find((x) => x.name === this.activeVolume) || this.volumes[0];
      let dirs = 0;
      for (const n of tree.nodes) if (n.dir) dirs++;
      return {
        mode: 'demo', volume: this.activeVolume, label: vol ? vol.label : '', fs: 'NTFS',
        total: vol ? vol.total : 0, free: vol ? vol.free : 0, cluster: 4096,
        elapsedMs: this.elapsedMs || 1480, nodes: tree.nodes.length, files: tree.root.files,
        dirs: Math.max(0, dirs - 1), logical: tree.root.size, alloc: tree.root.alloc,
        issues: this._issues ? this._issues.total : 0,
        finalized: true, state: this.state, error: null
      };
    }

    _item(n, withPath) {
      const o = {
        i: n.i, name: n.name, dir: !!n.dir, size: n.size, alloc: n.alloc, files: n.files,
        childCount: n.dir ? n.children.length : 0,
        cat: n.cat | 0, ext: n.ext || '', mtime: n.mtime || 0, flags: n.flags || 0
      };
      if (withPath) o.path = n.path;
      return o;
    }

    _sortNodes(list, sortMode) {
      const cmp = (a, b) => {
        if (sortMode === 1) return a.name.toLowerCase() < b.name.toLowerCase() ? -1 : a.name.toLowerCase() > b.name.toLowerCase() ? 1 : a.i - b.i;
        if (sortMode === 2) { if (b.alloc !== a.alloc) return b.alloc - a.alloc; }
        else if (sortMode === 3) { if ((b.mtime || 0) !== (a.mtime || 0)) return (b.mtime || 0) - (a.mtime || 0); }
        else if (b.size !== a.size) return b.size - a.size;
        const an = a.name.toLowerCase(), bn = b.name.toLowerCase();
        return an < bn ? -1 : an > bn ? 1 : a.i - b.i;
      };
      return list.slice().sort(cmp);
    }

    async getChildren(parent, offset, limit, sortMode) {
      const tree = this._tree();
      const p = tree.nodes[parent];
      if (!p || !p.dir) return { parent: parent, total: 0, offset: 0, items: [] };
      const kids = this._sortNodes(p.children, sortMode || 0);
      const start = Math.max(0, offset || 0);
      const end = limit > 0 ? Math.min(kids.length, start + limit) : kids.length;
      return { parent: parent, total: kids.length, offset: start, items: kids.slice(start, end).map((n) => this._item(n, false)) };
    }

    async search(q) {
      q = q || {};
      const tree = this._tree();
      const nodes = tree.nodes;
      const sub = (q.substring || '').toLowerCase();
      let extId = null;
      if (q.extension) {
        extId = q.extension.replace(/^\./, '').toLowerCase();
      }
      const flags = q.flags != null ? q.flags : (1 | 2);
      const wantFiles = (flags & 1) !== 0, wantDirs = (flags & 2) !== 0;
      const matchPath = (flags & 4) !== 0, includeScope = (flags & 8) !== 0, includePath = (flags & 16) !== 0;
      const scopeNode = (q.scope != null && q.scope !== 0xFFFFFFFF && nodes[q.scope]) ? nodes[q.scope] : tree.root;
      const scopePrefix = scopeNode.path.toLowerCase() + '\\';
      const catMask = q.categoryMask || 0;
      const minSize = q.minSize || 0, maxSize = q.maxSize || 0;
      const maxMtime = q.maxMtime || 0;
      const hits = [];

      for (const n of nodes) {
        if (n._removed) continue;
        if (n === scopeNode) {
          if (!includeScope) continue;
        } else if (!n.path.toLowerCase().startsWith(scopePrefix)) continue;
        if (n.dir ? !wantDirs : !wantFiles) continue;
        if (extId !== null) { if (n.dir || n.ext !== extId) continue; }
        if (catMask && !(n.cat & catMask)) continue;
        if (n.size < minSize) continue;
        if (maxSize && n.size > maxSize) continue;
        if (maxMtime && (!n.mtime || n.mtime > maxMtime)) continue;
        if (sub) {
          if (matchPath) { if (n.path.toLowerCase().indexOf(sub) < 0) continue; }
          else if (n.name.toLowerCase().indexOf(sub) < 0) continue;
        }
        hits.push(n);
      }
      const sorted = this._sortNodes(hits, q.sortMode || 0);
      const offset = q.offset || 0;
      const maxResults = q.maxResults || 0;
      const sliced = maxResults > 0 ? sorted.slice(offset, offset + maxResults) : sorted.slice(offset);
      return { total: sorted.length, offset: offset, items: sliced.map((n) => this._item(n, includePath)) };
    }

    _slice(n, depthLeft, maxChildren, minChildSize) {
      const out = {
        i: n.i, name: n.name, size: n.size, alloc: n.alloc, cat: n.cat | 0, ext: n.ext || '',
        dir: !!n.dir, files: n.files, childCount: n.dir ? n.children.length : 0
      };
      if (depthLeft > 1 && n.dir && n.children && n.children.length && n.size >= minChildSize) {
        const kids = n.children.slice().sort((a, b) => b.size - a.size);
        const top = kids.slice(0, maxChildren);
        if (top.length) {
          out.children = top.map((k) => this._slice(k, depthLeft - 1, maxChildren, minChildSize));
          const rest = kids.slice(maxChildren);
          if (rest.length) {
            let rs = 0, ra = 0;
            for (const k of rest) { rs += k.size; ra += k.alloc; }
            out.children.push({ other: true, name: '기타 ' + rest.length + '개', size: rs, alloc: ra, cat: 0, ext: '', dir: false, files: 0, childCount: 0, count: rest.length });
          }
        }
      }
      return out;
    }

    async getTreemapSlice(node, depth, maxChildren, minFraction) {
      const tree = this._tree();
      const n = tree.nodes[node != null ? node : 0] || tree.root;
      const mf = Math.max(0, Math.min(1, minFraction == null ? 0.01 : minFraction));
      return this._slice(n, Math.max(1, Math.min(6, depth || 4)), Math.max(4, Math.min(128, maxChildren || 28)), Math.floor(n.size * mf));
    }

    async getExtensionStats(topN) {
      const tree = this._tree();
      const agg = new Map();
      let totalExt = 0;
      for (const n of tree.nodes) {
        if (n.dir || !n.ext) continue;
        let e = agg.get(n.ext);
        if (!e) { e = { ext: n.ext, size: 0, alloc: 0, count: 0, cat: EXT_RULES[n.ext] || 0 }; agg.set(n.ext, e); }
        e.size += n.size; e.alloc += n.alloc; e.count++;
      }
      const items = Array.from(agg.values()).sort((a, b) => b.size - a.size || (a.ext < b.ext ? -1 : 1));
      return { items: topN > 0 ? items.slice(0, topN) : items };
    }

    async getNodeInfo(i) {
      const tree = this._tree();
      const n = tree.nodes[i];
      if (!n) return { found: false };
      return {
        found: true, i: n.i, name: n.name, path: n.path, dir: !!n.dir, size: n.size, alloc: n.alloc,
        files: n.files, childCount: n.dir ? n.children.length : 0, cat: n.cat | 0, ext: n.ext || '',
        mtime: n.mtime || 0, flags: n.flags || 0, parent: n.parent
      };
    }

    async getNodePath(i) {
      const tree = this._tree();
      const n = tree.nodes[i];
      return n ? n.path : '';
    }

    async lookupPathInfo(path) {
      const tree = this._tree();
      const n = tree.pathIndex.get(String(path).toLowerCase());
      if (!n) return { found: false };
      return this.getNodeInfo(n.i);
    }

    _getAppDataMap() {
      if (this._appdataCache) return this._appdataCache;
      const tree = this._tree();
      const groups = [];
      for (const g of APPDATA_GROUPS) {
        const paths = [];
        let size = 0, alloc = 0;
        for (let k = 0; k < g.paths.length; k++) {
          const p = g.paths[k];
          const n = tree.pathIndex.get(p.toLowerCase());
          if (!n) continue;
          const safety = (g.pathSafety && g.pathSafety[k]) || g.safety;
          paths.push({ path: p, size: n.size, alloc: n.alloc, safety: safety, note: g.note, ruleId: g.ruleId, i: n.i });
          size += n.size; alloc += n.alloc;
        }
        if (!paths.length) continue;
        groups.push({
          id: g.id, name: g.name, publisher: g.publisher, kind: g.kind, confidence: g.confidence,
          orphan: !!g.orphan, safety: g.safety, size: size, alloc: alloc, folderCount: paths.length,
          note: g.note, ruleId: g.ruleId, paths: paths
        });
      }
      groups.sort((a, b) => {
        if (!!a.orphan !== !!b.orphan) return a.orphan ? 1 : -1;
        return b.size - a.size;
      });
      this._appdataCache = { groups: groups, generatedAt: Date.now() };
      return this._appdataCache;
    }

    async getAppDataMap() { return this._getAppDataMap(); }

    async openInExplorer(path) { return { ok: true, simulated: true, path: path }; }

    async copyPath(text) {
      try {
        if (navigator.clipboard && navigator.clipboard.writeText) {
          await navigator.clipboard.writeText(text);
          return { ok: true };
        }
      } catch (e) { /* 권한 없음 → execCommand 폴백 */ }
      try {
        const ta = document.createElement('textarea');
        ta.value = text;
        ta.style.position = 'fixed';
        ta.style.left = '-9999px';
        document.body.appendChild(ta);
        ta.select();
        const ok = document.execCommand('copy');
        ta.remove();
        return { ok: !!ok };
      } catch (e) { return { ok: false, error: 'clipboard_unavailable' }; }
    }

    async moveToRecycleBin(paths) {
      const tree = this._tree();
      let moved = 0, freed = 0;
      const failed = [];
      for (const p of paths || []) {
        const n = tree.pathIndex.get(String(p).toLowerCase());
        if (!n) { failed.push(p); continue; }
        let cur = n, attached = true;
        while (cur) {
          if (cur.dir && cur.children.indexOf(n) >= 0) break;
          cur = cur.parent >= 0 ? tree.nodes[cur.parent] : null;
        }
        // 실제 트리에서 제거 (부모 children 배열에서 detach 후 조상 롤업 재계산)
        const parent = n.parent >= 0 ? tree.nodes[n.parent] : null;
        if (!parent) { failed.push(p); continue; }
        const idxInParent = parent.children.indexOf(n);
        if (idxInParent < 0) { failed.push(p); continue; }
        const removedSize = n.size;
        parent.children.splice(idxInParent, 1);
        // pathIndex 무효화
        (function invalidate(node) {
          node._removed = true;
          tree.pathIndex.delete(node.path.toLowerCase());
          if (node.dir) for (const c of node.children) invalidate(c);
        })(n);
        // 조상 롤업 재계산
        let anc = parent;
        while (anc) {
          let size = 0, alloc = 0, files = 0;
          for (const c of anc.children) { size += c.size; alloc += c.alloc; files += c.dir ? c.files : 1; }
          anc.size = size; anc.alloc = alloc; anc.files = files; anc.childCount = anc.children.length;
          anc = anc.parent >= 0 ? tree.nodes[anc.parent] : null;
        }
        moved++; freed += removedSize;
      }
      this._appdataCache = null;
      // 볼륨 free 갱신
      const vol = this.volumes.find((x) => x.name === this.activeVolume);
      if (vol && moved > 0) vol.free += freed;
      return { moved: moved, failed: failed, freed: freed };
    }

    async exportCsv(rows) {
      const header = ['name', 'path', 'type', 'size_bytes', 'alloc_bytes', 'category_bits', 'safety'];
      const lines = [header.join(',')];
      const esc = (v) => '"' + String(v == null ? '' : v).replace(/"/g, '""') + '"';
      for (const r of rows || []) {
        lines.push([esc(r.name), esc(r.path), esc(r.dir ? 'folder' : 'file'), r.size || 0, r.alloc || 0, r.cat || 0, esc(r.safety || '')].join(','));
      }
      const csv = '\ufeff' + lines.join('\r\n');
      try {
        const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' });
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url; a.download = 'diskscope-export.csv';
        document.body.appendChild(a); a.click();
        setTimeout(() => { document.body.removeChild(a); URL.revokeObjectURL(url); }, 500);
      } catch (e) { /* 다운로드 차단 환경 */ }
      return { ok: true, count: (rows || []).length };
    }

    async getScanIssues(offset, limit) {
      const iss = this._issues || { total: 0, items: [] };
      const start = Math.max(0, offset || 0);
      const end = limit > 0 ? Math.min(iss.items.length, start + limit) : iss.items.length;
      return { total: iss.total, offset: start, items: iss.items.slice(start, end) };
    }

    async getAgeHistogram(scope, nowMs) {
      const tree = this._tree();
      const root = (scope != null && tree.nodes[scope]) ? tree.nodes[scope] : tree.root;
      const bounds = [30, 90, 180, 365, 730, 1825];
      const labels = ['1개월 미만', '1~3개월', '3~6개월', '6~12개월', '1~2년', '2~5년', '5년 초과'];
      const now = Number(nowMs) || Date.now();
      const buckets = bounds.map((b, i) => ({ label: labels[i], maxDays: b, count: 0, logical: 0, alloc: 0 }));
      buckets.push({ label: labels[6], maxDays: 0, count: 0, logical: 0, alloc: 0 });
      (function walk(n) {
        if (!n.dir) {
          const ageDays = n.mtime ? Math.max(0, (now - n.mtime) / DAY_MS) : 0;
          let bi = bounds.length;
          for (let i = 0; i < bounds.length; i++) { if (ageDays < bounds[i]) { bi = i; break; } }
          buckets[bi].count += 1;
          buckets[bi].logical += n.size || 0;
          buckets[bi].alloc += n.alloc || 0;
          return;
        }
        for (const c of n.children) walk(c);
      })(root);
      return { scope: root.i, nowMs: now, bounds: bounds, buckets: buckets };
    }

    async findDuplicates(minSize) {
      const tree = this._tree();
      const min = Math.max(0, Number(minSize) || 1024 * 1024);
      const bySize = new Map();
      let scannedFiles = 0;
      for (const n of tree.nodes) {
        if (n.dir || n._removed) continue;
        if ((n.size || 0) < min) continue;
        scannedFiles++;
        let arr = bySize.get(n.size);
        if (!arr) { arr = []; bySize.set(n.size, arr); }
        arr.push(n);
      }
      const groups = [];
      let candidateFiles = 0;
      for (const [size, arr] of bySize) {
        if (arr.length < 2) continue;
        candidateFiles += arr.length;
        // 1단계: 크기 그룹, 2단계: 부분 해시(앞 64KB+뒤 64KB SHA-256 대응) — 데모는 내용 ID/경로 시드의 결정적 해시
        const byHash = new Map();
        for (const n of arr) {
          const sig = n.cid ? ('cid:' + n.cid) : ('path:' + n.path);
          const h = hash64(sig + '|' + size);
          let g = byHash.get(h);
          if (!g) { g = []; byHash.set(h, g); }
          g.push(n);
        }
        for (const [h, files] of byHash) {
          if (files.length < 2) continue;
          files.sort((a, b) => (a.path < b.path ? -1 : 1));
          groups.push({
            size: size,
            hash: h,
            wasted: size * (files.length - 1),
            files: files.map((n) => ({
              path: n.path, name: n.name, size: n.size, alloc: n.alloc || 0,
              mtime: n.mtime || 0, flags: n.flags || 0
            }))
          });
        }
      }
      groups.sort((a, b) => b.wasted - a.wasted || b.size - a.size);
      const totalWasted = groups.reduce((s, g) => s + g.wasted, 0);
      return {
        minSize: min, scannedFiles: scannedFiles, candidateFiles: candidateFiles,
        groupCount: groups.length, totalWasted: totalWasted, groups: groups
      };
    }

    /* ── 스냅샷 (localStorage 기반 + 기본 비교용 샘플) ── */
    _storageGet() {
      try {
        const raw = window.localStorage.getItem('diskscope.snapshots.v1');
        if (!raw) return [];
        const arr = JSON.parse(raw);
        return Array.isArray(arr) ? arr : [];
      } catch (e) { return this._memSnaps || (this._memSnaps = []); }
    }

    _storageSet(arr) {
      try {
        window.localStorage.setItem('diskscope.snapshots.v1', JSON.stringify(arr));
        return;
      } catch (e) { this._memSnaps = arr; }
    }

    _captureEntries() {
      const tree = this._tree();
      const entries = [];
      for (const n of tree.nodes) {
        if (n.i === 0 || n._removed) continue;
        if (n.dir && (n.size || 0) >= 100 * MB) {
          entries.push({ path: n.path, name: n.name, dir: true, size: n.size, alloc: n.alloc || 0, mtime: n.mtime || 0 });
        } else if (!n.dir && (n.size || 0) >= 10 * MB) {
          entries.push({ path: n.path, name: n.name, dir: false, size: n.size, alloc: n.alloc || 0, mtime: n.mtime || 0 });
        }
      }
      entries.sort((a, b) => b.size - a.size);
      return entries.slice(0, 420);
    }

    _buildSampleSnapshot() {
      if (this._sampleSnapshots) return this._sampleSnapshots;
      const tree = this._tree('C:');
      const cur = this._captureEntries();
      // 과거(2026-12-02) 시점을 가정한 변형: 일부는 작았고(→증가), 일부는 컸고(→감소), 일부는 없었음(→신규), 일부는 삭제됨
      const prev = [];
      let dropped = 0;
      cur.forEach((e, idx) => {
        const p = e.path.toLowerCase();
        if (p.includes('downloads\\files') && dropped < 3) { dropped++; return; }  // 이전엔 없었음 → 신규
        let size = e.size, alloc = e.alloc;
        if (p.includes('\\videos\\') || p.includes('\\media\\')) { size = Math.round(e.size * 0.68); alloc = Math.round(e.alloc * 0.68); }
        else if (p.includes('appdata\\local\\temp')) { size = Math.round(e.size * 1.85); alloc = Math.round(e.alloc * 1.85); }
        else if (p.includes('winsxs')) { size = Math.round(e.size * 1.04); alloc = Math.round(e.alloc * 1.04); }
        else if (p.includes('onedrive')) { size = Math.round(e.size * 0.85); alloc = 0; }
        else if (idx % 17 === 0 && e.dir) { size = Math.round(e.size * 0.94); alloc = Math.round(e.alloc * 0.94); }
        prev.push({ path: e.path, name: e.name, dir: e.dir, size: size, alloc: alloc, mtime: e.mtime });
      });
      prev.push(
        { path: 'C:\\Users\\mingyun\\Downloads\\Archives\\archive_old_2024.zip', name: 'archive_old_2024.zip', dir: false, size: Math.round(1.6 * GB), alloc: Math.round(1.6 * GB), mtime: 0 },
        { path: 'C:\\ProgramData\\OldBackup', name: 'OldBackup', dir: true, size: Math.round(2.2 * GB), alloc: Math.round(2.2 * GB), mtime: 0 },
        { path: 'C:\\Users\\mingyun\\Videos\\Old_Recordings', name: 'Old_Recordings', dir: true, size: Math.round(4.7 * GB), alloc: Math.round(4.7 * GB), mtime: 0 }
      );
      const totalLogical = prev.reduce((s, e) => s + e.size, 0);
      const totalAlloc = prev.reduce((s, e) => s + e.alloc, 0);
      const sample = {
        id: 'sample-2026-12-02',
        name: '2026-12-02 기준 (샘플)',
        volume: 'C:',
        takenAt: Date.UTC(2026, 11, 2, 0, 0, 0),
        sample: true,
        version: 1,
        totalLogical: totalLogical,
        totalAlloc: totalAlloc,
        files: tree.root.files || 0,
        dirs: 0,
        entries: prev
      };
      this._sampleSnapshots = [sample];
      return this._sampleSnapshots;
    }

    async listSnapshots() {
      const samples = this._buildSampleSnapshot();
      const saved = this._storageGet();
      const items = samples.concat(saved).map((s) => ({
        id: s.id, name: s.name, volume: s.volume, takenAt: s.takenAt, sample: !!s.sample,
        totalLogical: s.totalLogical || 0, totalAlloc: s.totalAlloc || 0,
        files: s.files || 0, dirs: s.dirs || 0, entryCount: (s.entries || []).length
      }));
      items.sort((a, b) => (b.takenAt || 0) - (a.takenAt || 0));
      return { items: items, storage: 'localStorage' };
    }

    async saveSnapshot(snap) {
      const saved = this._storageGet();
      const id = snap.id || ('snap-' + Date.now());
      const rec = {
        version: 1, id: id, name: snap.name || ('스냅샷 ' + new Date().toISOString().slice(0, 16).replace('T', ' ')),
        volume: snap.volume || this.activeVolume || 'C:', takenAt: snap.takenAt || Date.now(), sample: false,
        totalLogical: snap.totalLogical || 0, totalAlloc: snap.totalAlloc || 0,
        files: snap.files || 0, dirs: snap.dirs || 0, entries: snap.entries || []
      };
      const idx = saved.findIndex((x) => x.id === id);
      if (idx >= 0) saved[idx] = rec; else saved.push(rec);
      this._storageSet(saved);
      return { ok: true, id: id, name: rec.name, takenAt: rec.takenAt, entryCount: rec.entries.length, storage: 'localStorage' };
    }

    async loadSnapshot(id) {
      const all = this._buildSampleSnapshot().concat(this._storageGet());
      const s = all.find((x) => x.id === id);
      return s ? JSON.parse(JSON.stringify(s)) : null;
    }

    async deleteSnapshot(id) {
      const saved = this._storageGet();
      const next = saved.filter((x) => x.id !== id);
      if (next.length === saved.length) return { ok: false, error: 'not_found' };
      this._storageSet(next);
      return { ok: true, id: id, remaining: next.length };
    }

    async saveExport(format, fileName, content) {
      const isJson = String(format).toLowerCase() === 'json';
      try {
        const blob = new Blob([content], { type: isJson ? 'application/json;charset=utf-8' : 'text/csv;charset=utf-8' });
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url; a.download = fileName || ('diskscope-export.' + (isJson ? 'json' : 'csv'));
        document.body.appendChild(a); a.click();
        setTimeout(() => { document.body.removeChild(a); URL.revokeObjectURL(url); }, 500);
        window.__dsLastExport = { format: format, fileName: a.download, size: (content || '').length };
        return { ok: true, format: format, fileName: a.download, size: (content || '').length };
      } catch (e) {
        return { ok: false, error: String(e && e.message || e) };
      }
    }

    async restartAsAdmin() { return { ok: false, error: 'demo_mode' }; }
  }

  window.DiskScopeMock = {
    createBackend: function () { return new MockBackend(); },
    buildVolume: buildVolume,
    APPDATA_GROUPS: APPDATA_GROUPS,
    CAT: CAT
  };
})();
