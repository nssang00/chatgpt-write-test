import React from 'react';
import { combineSafety, formatBytes, SAFETY_INFO } from '../format.js';

/* DaisyDisk 스타일 수집 바구니 — 지울 항목을 모아 총 확보 용량을 확인하고 한 번에 휴지통으로 */
export default function BasketBar({ entries, totalSize, onRemove, onClear, onRecycle, busy }) {
  if (!entries.length) return null;
  const level = combineSafety(entries);
  const info = SAFETY_INFO[level];
  const shown = entries.slice(0, 8);
  return (
    <footer className="basket-bar" id="basketBar" aria-label="삭제 바구니">
      <div className="basket-ico" aria-hidden="true">🗑</div>
      <div className="basket-summary">
        <div className="basket-main">
          <span className="basket-count">{entries.length}개 항목</span>
          <span className="dot-sep">·</span>
          <span className="basket-size">{formatBytes(totalSize)} 확보 예정</span>
          <span className={'safety-badge ' + level} title={info.title}>{info.long}</span>
        </div>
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
          {entries.length > shown.length && <span className="basket-more">+{entries.length - shown.length}개</span>}
        </div>
      </div>
      <div className="basket-actions">
        <button type="button" className="btn ghost" onClick={onClear} disabled={busy}>비우기</button>
        <button type="button" className="btn danger" id="btnRecycle" onClick={onRecycle} disabled={busy}>
          {busy ? '이동 중…' : '🗑 휴지통으로 이동'}
        </button>
      </div>
    </footer>
  );
}
