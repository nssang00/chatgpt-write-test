import React, { useEffect, useRef, useState } from 'react';
import { formatBytes, formatCount, formatSeconds, modeLabel } from '../format.js';
import { SEARCH_HELP } from '../searchQuery.js';

function SunIcon() {
  return (
    <svg width="15" height="15" viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <circle cx="8" cy="8" r="3.1" stroke="currentColor" strokeWidth="1.3" />
      <path d="M8 1.3v1.6M8 13.1v1.6M1.3 8h1.6M13.1 8h1.6M3.3 3.3l1.1 1.1M11.6 11.6l1.1 1.1M12.7 3.3l-1.1 1.1M4.4 11.6l-1.1 1.1" stroke="currentColor" strokeWidth="1.3" strokeLinecap="round" />
    </svg>
  );
}
function MoonIcon() {
  return (
    <svg width="15" height="15" viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <path d="M13.2 9.6A5.6 5.6 0 0 1 6.4 2.8a5.7 5.7 0 1 0 6.8 6.8z" stroke="currentColor" strokeWidth="1.3" strokeLinejoin="round" />
    </svg>
  );
}

export default function TopBar({
  mode, isAdmin, volumes, volume, onVolumeChange, scanning, stats,
  search, onSearchChange, onSearchKeyDown, searchPath, onToggleSearchPath, onClearSearch, searchInputRef,
  onAdmin, onRescan,
  sizeMode, onSizeMode, activeTotal,
  issuesTotal, onShowIssues,
  onExport, exportBusy,
  theme, onToggleTheme,
}) {
  const showAdmin = mode === 'native' && !isAdmin;
  const [exportOpen, setExportOpen] = useState(false);
  const menuRef = useRef(null);

  useEffect(() => {
    if (!exportOpen) return undefined;
    const onDoc = (ev) => {
      if (menuRef.current && !menuRef.current.contains(ev.target)) setExportOpen(false);
    };
    const onKey = (ev) => { if (ev.key === 'Escape') setExportOpen(false); };
    document.addEventListener('mousedown', onDoc);
    document.addEventListener('keydown', onKey);
    return () => { document.removeEventListener('mousedown', onDoc); document.removeEventListener('keydown', onKey); };
  }, [exportOpen]);

  const pickExport = (format) => {
    setExportOpen(false);
    if (onExport) onExport(format);
  };

  return (
    <header className="topbar" id="topbar">
      <div className="brand">
        <span className="brand-mark" aria-hidden="true">
          <svg viewBox="0 0 20 20" width="18" height="18" fill="none">
            <rect x="1.5" y="2.5" width="7" height="6.5" rx="1" fill="currentColor" opacity=".85" />
            <rect x="10.5" y="2.5" width="8" height="3.5" rx="1" fill="currentColor" opacity=".5" />
            <rect x="10.5" y="8" width="4" height="9.5" rx="1" fill="currentColor" opacity=".65" />
            <rect x="1.5" y="11" width="7" height="6.5" rx="1" fill="currentColor" opacity=".35" />
            <rect x="16.5" y="8" width="2" height="9.5" rx="1" fill="currentColor" opacity=".4" />
          </svg>
        </span>
        <div className="brand-text">
          <div className="brand-name">DiskScope</div>
        </div>
      </div>

      <div className="drive-picker" title="분석할 드라이브">
        <span className="drive-ico" aria-hidden="true">⛁</span>
        <select
          id="driveSelect"
          aria-label="드라이브 선택"
          value={volume}
          onChange={(e) => onVolumeChange(e.target.value)}
          disabled={scanning}
        >
          {volumes.map((v) => {
            const used = Math.max(0, (v.total || 0) - (v.free || 0));
            return (
              <option key={v.name} value={v.name} title={`${v.label || '로컬 디스크'} (${v.fs || ''}) — ${formatBytes(used)} 사용 / ${formatBytes(v.total)}`}>
                {v.name} · {formatBytes(used)}
              </option>
            );
          })}
        </select>
      </div>

      <div className="search-wrap" title={SEARCH_HELP}>
        <span className="search-ico" aria-hidden="true">⌕</span>
        <input
          id="searchInput"
          ref={searchInputRef}
          type="text"
          placeholder="검색: 이름 또는 &gt;500MB  *.iso  ext:zip  age:180d  -Windows  (Ctrl+F)"
          autoComplete="off"
          spellCheck="false"
          aria-label="즉시 검색 (고급 문법 지원)"
          value={search}
          onChange={(e) => onSearchChange(e.target.value)}
          onKeyDown={onSearchKeyDown}
        />
        <button
          type="button"
          id="searchModeBtn"
          className={'mode-btn' + (searchPath ? ' path' : '')}
          title="검색 대상 전환: 이름 ↔ 전체 경로"
          onClick={onToggleSearchPath}
        >{searchPath ? '경로' : '이름'}</button>
        {search && (
          <button type="button" className="clear-btn" title="검색 지우기" onClick={onClearSearch}>✕</button>
        )}
      </div>

      <div className="seg size-mode" role="group" aria-label="크기 기준 전환">
        <button
          type="button"
          className={'seg-btn' + (sizeMode === 'logical' ? ' active' : '')}
          data-size-mode="logical"
          title="논리 크기 — 파일이 차지하는 이론상 크기"
          onClick={() => onSizeMode('logical')}
        >논리</button>
        <span className="seg-sep" aria-hidden="true">|</span>
        <button
          type="button"
          className={'seg-btn' + (sizeMode === 'alloc' ? ' active' : '')}
          data-size-mode="alloc"
          title="할당 크기(Size on Disk) — 실제 디스크 클러스터 점유 (스파스·클라우드 스텁 반영)"
          onClick={() => onSizeMode('alloc')}
        >할당</button>
      </div>

      <div className="top-badges">
        <span className="badge badge-hide-md" id="badgeTime" title={stats ? `${formatSeconds(stats.elapsedMs)} 동안 ${formatCount(stats.nodes)}개 노드 (${modeLabel(stats.mode)})` : '스캔 방식 · 소요 시간'}>
          {stats ? `⏱ ${formatSeconds(stats.elapsedMs)}` : '—'}
        </span>
        <span className="badge badge-hide-sm" id="badgeFiles" title={stats ? `파일 ${formatCount(stats.files)}개 · 폴더 ${formatCount(stats.dirs)}개 · 노드 ${formatCount(stats.nodes)}개` : '트리에 포함된 파일 수'}>
          {stats ? `${formatCount(stats.files)} 파일` : '—'}
        </span>
        <span
          className="badge badge-strong"
          id="badgeSize"
          title={stats ? `논리 ${formatBytes(stats.logical)} · 할당 ${formatBytes(stats.alloc)}` : '트리에 포함된 총 용량'}
        >
          {stats ? `${sizeMode === 'alloc' ? '할당' : '총'} ${formatBytes(activeTotal)}` : '—'}
        </span>
        {issuesTotal > 0 && (
          <button
            type="button"
            className="badge badge-warn"
            id="issuesBadge"
            title="권한 오류 등으로 건너뛴 폴더 목록 보기"
            onClick={onShowIssues}
          >⚠ 읽기 실패 {formatCount(issuesTotal)}개</button>
        )}
      </div>

      <button
        type="button"
        className="btn icon theme-toggle"
        id="themeToggle"
        data-theme-current={theme}
        title={theme === 'dark' ? '라이트 테마로 전환' : '다크 테마로 전환'}
        aria-label={theme === 'dark' ? '라이트 테마로 전환' : '다크 테마로 전환'}
        onClick={onToggleTheme}
      >{theme === 'dark' ? <SunIcon /> : <MoonIcon />}</button>

      <div className="menu-wrap" ref={menuRef}>
        <button
          type="button"
          className="btn accent"
          id="exportBtn"
          title="현재 보이는 목록을 파일로 저장"
          onClick={() => setExportOpen((v) => !v)}
          disabled={exportBusy}
        >{exportBusy ? '내보내는 중…' : '내보내기 ▾'}</button>
        {exportOpen && (
          <div className="menu-pop" id="exportMenu" role="menu">
            <button type="button" role="menuitem" data-export="csv" onClick={() => pickExport('csv')}>CSV로 저장 (UTF-8 BOM)</button>
            <button type="button" role="menuitem" data-export="json" onClick={() => pickExport('json')}>JSON으로 저장</button>
          </div>
        )}
      </div>
      {showAdmin && (
        <button type="button" className="btn ghost" id="adminBtn" title="관리자 권한으로 다시 실행 ($MFT 직접 스캔)" onClick={onAdmin}>
          관리자 재실행
        </button>
      )}
      <button type="button" className="btn ghost" id="rescanBtn" title="현재 드라이브를 다시 스캔 (F5)" onClick={onRescan} disabled={scanning}>
        ⟳ 다시 스캔
      </button>
    </header>
  );
}
