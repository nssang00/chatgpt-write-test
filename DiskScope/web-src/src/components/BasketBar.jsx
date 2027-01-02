import React from 'react';
import { combineSafety, formatBytes, SAFETY_INFO } from '../format.js';

/* 하단 고정 액션 바 — 담은 항목의 수·확보 예정 용량을 요약하고 플랫한 휴지통 이동 버튼을 제공 */
export default function BasketBar({ entries, totalSize, onRemove, onClear, onRecycle, busy }) {
  const count = entries.length;
  const has = count > 0;
  const level = has ? combineSafety(entries) : null;
  const info = has ? SAFETY_INFO[level] : null;
  const shown = entries.slice(0, 6);
  return (
    <footer className={'basket-bar' + (has ? '' : ' is-empty')} id="basketBar" aria-label="삭제 바구니" data-count={count}>
      <div className="basket-summary">
        {has ? (
          <>
            <span className="basket-count">선택됨 {count}개 항목</span>
            <span className="dot-sep">·</span>
            <span className="basket-size">{formatBytes(totalSize)} 확보 예정</span>
            <span className={'safety-badge ' + level} title={info.title}>{info.long}</span>
          </>
        ) : (
          <span className="basket-empty">선택된 항목 없음 — 행을 선택하고 Space / D 로 담기</span>
        )}
        {has && (
          <div className="basket-chips">
            {shown.map((e) => (
              <span className="basket-chip" key={e.key} title={e.path || e.name}>
                <span className="chip-name">{e.name}</span>
                <span className="chip-size">{formatBytes(e.size)}</span>
                <button
                  type="button"
                  className="chip-x"
                  title="바구니에서 빼기"
                  onClick={() => onRemove(e.key)}
                >✕</button>
              </span>
            ))}
            {count > shown.length && <span className="basket-more">+{count - shown.length}개</span>}
          </div>
        )}
      </div>
      <div className="basket-actions">
        <button type="button" className="btn ghost small basket-clear" id="basketClearBtn" onClick={onClear} disabled={!has || busy}>비우기</button>
        <button type="button" className="btn danger-flat" id="btnRecycle" onClick={onRecycle} disabled={!has || busy}>
          {busy ? '이동 중…' : '휴지통으로 이동'}
        </button>
      </div>
    </footer>
  );
}
