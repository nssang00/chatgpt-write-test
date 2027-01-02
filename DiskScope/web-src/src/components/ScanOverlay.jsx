import React from 'react';
import { formatBytes, formatCount, formatSeconds } from '../format.js';

export default function ScanOverlay({ scanning, title, sub, progress, onCancel }) {
  if (!scanning) return null;
  const pct = Math.max(0, Math.min(100, progress.percent || 0));
  return (
    <div className="overlay" id="scanOverlay" role="dialog" aria-label="드라이브 스캔 진행">
      <div className="scan-card">
        <div className="scan-head">
          <div className="scan-spinner" aria-hidden="true" />
          <div>
            <div className="scan-title">{title}</div>
            <div className="scan-sub">{sub}</div>
          </div>
        </div>
        <div className="scan-bar"><div className="scan-bar-fill" style={{ width: pct + '%' }} /></div>
        <div className="scan-stats">
          <div className="scan-percent">{pct}%</div>
          <div><b>{formatCount(progress.itemsScanned || 0)}</b> 항목</div>
          <div><b>{formatBytes(progress.bytesSeen || 0)}</b> 처리</div>
          <div><b>{formatSeconds(progress.elapsedMs || 0)}</b></div>
        </div>
        <div className="scan-path">{progress.path || ''}</div>
        <div className="scan-foot">
          <button type="button" className="btn ghost" onClick={onCancel}>스캔 취소</button>
        </div>
      </div>
    </div>
  );
}
