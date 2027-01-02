import React from 'react';
import { formatCount } from '../format.js';

const ERROR_LABEL = {
  access_denied: '액세스 거부',
  path_not_found: '경로 없음',
  sharing_violation: '사용 중(공유 위반)',
  io_error: '읽기 오류',
};

export default function IssuesModal({ open, issues, isAdmin, mode, onClose, onAdmin }) {
  if (!open) return null;
  const items = (issues && issues.items) || [];
  const total = (issues && issues.total) || items.length;
  return (
    <div className="modal-backdrop" id="issuesModal" role="dialog" aria-modal="true" aria-label="읽기 실패 항목">
      <div className="modal-card">
        <div className="modal-head">
          <div>
            <div className="modal-title">읽기 실패 {formatCount(total)}개 폴더</div>
            <div className="modal-sub">권한 부족 등으로 건너뛴 경로입니다. 건너뛴 폴더의 용량은 합계에 포함되지 않습니다.</div>
          </div>
          <button type="button" className="modal-x" id="issuesCloseBtn" onClick={onClose} aria-label="닫기">✕</button>
        </div>
        <div className="modal-body">
          {items.length === 0 && <div className="modal-empty">기록된 읽기 실패 항목이 없습니다.</div>}
          <ul className="issue-list">
            {items.map((it, i) => (
              <li key={i} className="issue-row" data-issue-path={it.path}>
                <span className="issue-code">{ERROR_LABEL[it.error] || it.error || '오류'}{it.code ? ' (' + it.code + ')' : ''}</span>
                <span className="issue-path">{it.path}</span>
              </li>
            ))}
          </ul>
          {total > items.length && <div className="modal-more">… 외 {formatCount(total - items.length)}개</div>}
        </div>
        <div className="modal-foot">
          {!isAdmin && (
            <button type="button" className="btn accent" id="adminRescanBtn" onClick={onAdmin}>
              ⟳ 관리자로 다시 스캔
            </button>
          )}
          {!isAdmin && mode === 'demo' && <span className="modal-note">데모 모드에서는 관리자 재실행이 비활성화됩니다.</span>}
          {isAdmin && <span className="modal-note">관리자 권한으로 실행 중입니다.</span>}
          <button type="button" className="btn ghost" onClick={onClose}>닫기</button>
        </div>
      </div>
    </div>
  );
}
