import React from 'react';
import { formatBytes, formatCount, formatSeconds, modeLabel } from '../format.js';

export default function TopBar({
  mode, isAdmin, volumes, volume, onVolumeChange, scanning, stats,
  search, onSearchChange, onSearchKeyDown, searchPath, onToggleSearchPath, onClearSearch, searchInputRef,
  onAdmin, onRescan,
}) {
  const showAdmin = mode === 'native' && !isAdmin;
  return (
    <header className="topbar" id="topbar">
      <div className="brand">
        <div className="brand-mark" aria-hidden="true">
          <svg viewBox="0 0 24 24" width="24" height="24">
            <defs>
              <linearGradient id="lg" x1="0" y1="0" x2="1" y2="1">
                <stop offset="0" stopColor="#4cc2ff" />
                <stop offset="1" stopColor="#7c5cff" />
              </linearGradient>
            </defs>
            <rect x="2" y="3" width="9" height="8" rx="1.6" fill="url(#lg)" />
            <rect x="13" y="3" width="9" height="4.5" rx="1.4" fill="#4cc2ff" opacity=".7" />
            <rect x="13" y="9.5" width="5" height="11.5" rx="1.4" fill="#7c5cff" opacity=".8" />
            <rect x="2" y="13" width="9" height="8" rx="1.6" fill="#2dd4bf" opacity=".75" />
            <rect x="20" y="9.5" width="2" height="11.5" rx="1" fill="#2dd4bf" opacity=".45" />
          </svg>
        </div>
        <div className="brand-text">
          <div className="brand-name">DiskScope</div>
          <div className="brand-sub">초고속 디스크 분석기</div>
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
              <option key={v.name} value={v.name}>
                {v.name} · {v.label || '로컬 디스크'} ({v.fs || ''}) — {formatBytes(used)} 사용 / {formatBytes(v.total)}
              </option>
            );
          })}
        </select>
      </div>

      <div className="search-wrap">
        <span className="search-ico" aria-hidden="true">⌕</span>
        <input
          id="searchInput"
          ref={searchInputRef}
          type="text"
          placeholder="파일·폴더 즉시 검색  (Ctrl+F)"
          autoComplete="off"
          spellCheck="false"
          aria-label="즉시 검색"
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

      <div className="top-badges">
        <span className="badge" id="badgeTime" title={stats ? `${formatSeconds(stats.elapsedMs)} 동안 ${formatCount(stats.nodes)}개 노드 (${modeLabel(stats.mode)})` : '스캔 방식 · 소요 시간'}>
          {stats ? `⏱ ${formatSeconds(stats.elapsedMs)} · ${modeLabel(stats.mode)}` : '—'}
        </span>
        <span className="badge" id="badgeFiles" title={stats ? `폴더 ${formatCount(stats.dirs)}개 · 노드 ${formatCount(stats.nodes)}개` : '트리에 포함된 파일 수'}>
          {stats ? `파일 ${formatCount(stats.files)}` : '—'}
        </span>
        <span className="badge badge-strong" id="badgeSize" title={stats ? `디스크 할당 ${formatBytes(stats.alloc)}` : '트리에 포함된 총 용량'}>
          {stats ? `총 ${formatBytes(stats.logical)}` : '—'}
        </span>
        {showAdmin && (
          <button type="button" className="btn ghost" id="adminBtn" title="관리자 권한으로 다시 실행 ($MFT 직접 스캔)" onClick={onAdmin}>
            관리자 재실행
          </button>
        )}
        <button type="button" className="btn accent" id="rescanBtn" title="현재 드라이브를 다시 스캔 (F5)" onClick={onRescan} disabled={scanning}>
          ⟳ 다시 스캔
        </button>
      </div>
    </header>
  );
}
