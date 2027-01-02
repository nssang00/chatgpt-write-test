import React from 'react';

export const DISKSCOPE_TABS = [
  { id: 'tree', label: '폴더 트리' },
  { id: 'big', label: '큰 파일' },
  { id: 'old', label: '오래된 파일' },
  { id: 'dup', label: '중복' },
  { id: 'diff', label: '스냅샷' },
  { id: 'appdata', label: '앱 (AppData)' },
  { id: 'ext', label: '확장자' },
];

/* 밑줄형 깔끔한 탭 바 — 전체 폭 상단(상단 바 바로 아래)에 놓인다 */
export default function TabBar({ tab, onTab, appdataCount, dupCount, listInfo }) {
  return (
    <div className="tabs-bar" id="tabsBar">
      <div className="tabs" role="tablist" aria-label="보기 탭">
        {DISKSCOPE_TABS.map((t) => (
          <button
            key={t.id}
            type="button"
            role="tab"
            aria-selected={tab === t.id}
            className={'tab' + (tab === t.id ? ' active' : '')}
            data-tab={t.id}
            onClick={() => onTab(t.id)}
          >
            {t.label}
            {t.id === 'dup' && dupCount > 0 && <span className="tab-count warn">({dupCount})</span>}
            {t.id === 'appdata' && appdataCount > 0 && <span className="tab-count">{appdataCount}</span>}
          </button>
        ))}
      </div>
      <div className="list-info" id="listInfo">{listInfo}</div>
    </div>
  );
}
