import React from 'react';
import { formatBytes, formatCount } from '../format.js';
import { formatDelta, formatSnapshotTime } from '../snapshotDiff.js';
import { SAFETY_LEVELS } from '../safetyHints.js';

const AGE_FILTERS = [
  { days: 30, label: '30일+' },
  { days: 90, label: '90일+' },
  { days: 180, label: '180일+' },
  { days: 365, label: '1년+' },
];

/* ── 오래된 파일 탭: 연령 필터 + 연령대 분포 막대 + 삭제 안전도 설명 카드 ── */
export function OldExtras({ days, onDaysChange, hist, hint, focusName, focusPath, sizeMode }) {
  const buckets = (hist && hist.buckets) || [];
  const values = buckets.map((b) => (sizeMode === 'alloc' ? (b.alloc || 0) : (b.logical || 0)));
  const maxVal = Math.max(1, ...values);
  const levelMeta = hint ? (SAFETY_LEVELS[hint.level] || SAFETY_LEVELS.data) : null;
  return (
    <div className="tab-extras old-extras" id="oldExtras">
      <div className="extras-row">
        <div className="chip-group" role="group" aria-label="오래된 파일 기준">
          <span className="extras-label">미수정 기간</span>
          {AGE_FILTERS.map((f) => (
            <button
              key={f.days}
              type="button"
              data-old-days={f.days}
              className={'fchip' + (days === f.days ? ' active' : '')}
              onClick={() => onDaysChange(f.days)}
            >{f.label}</button>
          ))}
        </div>
        <div className="age-hist" id="ageHistogram" aria-label="연령대 분포">
          <span className="extras-label">연령대 분포</span>
          <div className="hist-bars">
            {buckets.map((b, i) => {
              const v = values[i] || 0;
              const pct = Math.max(2, Math.round((v / maxVal) * 100));
              return (
                <div
                  key={b.label}
                  className={'hist-col' + (i >= 4 ? ' old' : '')}
                  data-age-bucket={b.label}
                  title={b.label + ' · ' + formatCount(b.count) + '개 · ' + formatBytes(v)}
                >
                  <div className="hist-bar-wrap"><div className="hist-bar" style={{ height: pct + '%' }} /></div>
                  <div className="hist-label">{b.label}</div>
                  <div className="hist-val">{formatBytes(v)}</div>
                  <div className="hist-cnt">{formatCount(b.count)}개</div>
                </div>
              );
            })}
          </div>
        </div>
      </div>

      {hint && (
        <div className={'safety-card level-' + hint.level} id="safetyCard" data-level={hint.level}>
          <div className="safety-card-head">
            <span className={'hint-badge big ' + (hint.tone || hint.level)}>{hint.label || (levelMeta && levelMeta.label)}</span>
            <span className="safety-card-name" title={focusPath || focusName}>{focusName || '항목을 선택하세요'}</span>
            <span className="safety-card-regen">{hint.regen ? '↻ 삭제 후 재생성됨' : '✕ 재생성 안 됨'}</span>
          </div>
          <div className="safety-card-text">{hint.text}</div>
          <div className="safety-card-sub">{hint.title || (levelMeta && levelMeta.title)}</div>
        </div>
      )}
    </div>
  );
}

/* ── 스냅샷(Diff) 탭: 기준 선택 + 저장/삭제 + 요약 ── */
export function DiffExtras({ snapshots, baseId, onBaseChange, onSave, onDelete, saving, diff, currentInfo, loading }) {
  const totals = diff && diff.totals;
  const counts = (totals && totals.counts) || { increase: 0, decrease: 0, new: 0, removed: 0 };
  const base = (snapshots || []).find((s) => s.id === baseId);
  return (
    <div className="tab-extras diff-extras" id="diffExtras">
      <div className="extras-row">
        <div className="diff-controls">
          <span className="extras-label">기준 스냅샷</span>
          <select
            id="diffBaseSelect"
            className="diff-select"
            value={baseId || ''}
            onChange={(e) => onBaseChange(e.target.value)}
            aria-label="기준 스냅샷 선택"
          >
            {(snapshots || []).map((s) => (
              <option key={s.id} value={s.id}>
                {s.name || s.id} · {formatSnapshotTime(s.takenAt)} · {formatBytes(s.totalLogical)}
                {s.sample ? ' (샘플)' : ''}
              </option>
            ))}
          </select>
          <button type="button" id="snapshotSaveBtn" className="btn accent small" onClick={onSave} disabled={saving}>
            {saving ? '저장 중…' : '＋ 현재 스냅샷 저장'}
          </button>
          <button
            type="button"
            id="snapshotDeleteBtn"
            className="btn ghost small"
            onClick={onDelete}
            disabled={!base || !!base.sample}
            title={base && base.sample ? '샘플 스냅샷은 삭제할 수 없습니다' : '선택한 기준 스냅샷 삭제'}
          >삭제</button>
        </div>
        <div className="diff-summary" id="diffSummary">
          {loading && <span className="dim">비교 중…</span>}
          {!loading && totals && (
            <>
              <span className={'delta-chip total ' + (totals.net >= 0 ? 'up' : 'down')} title="순변화 (증가+신규−감소−삭제)">
                순변화 {formatDelta(totals.net)}
              </span>
              <span className="delta-chip up">증가 {counts.increase}</span>
              <span className="delta-chip down">감소 {counts.decrease}</span>
              <span className="delta-chip new">신규 {counts.new}</span>
              <span className="delta-chip removed">삭제됨 {counts.removed}</span>
              <span className="diff-updown">
                <b className="up-txt">+{formatBytes(totals.increased + totals.added).replace(/^\+/, '')}</b>
                <span className="dot-sep">/</span>
                <b className="down-txt">-{formatBytes(totals.decreased + totals.removed)}</b>
              </span>
            </>
          )}
          {currentInfo && (
            <span className="diff-cur-info" title="현재 스캔에서 추린 스냅샷 항목">
              현재 {formatCount(currentInfo.entryCount)}개 항목 · {formatBytes(currentInfo.totalLogical)}
            </span>
          )}
        </div>
      </div>
    </div>
  );
}

/* ── 중복 탭: 최소 크기 필터 + 회수 가능 용량 요약 ── */
const DUP_SIZES = [
  { bytes: 1024 * 1024, label: '1 MB+' },
  { bytes: 10 * 1024 * 1024, label: '10 MB+' },
  { bytes: 100 * 1024 * 1024, label: '100 MB+' },
];

export function DupExtras({ minSize, onMinSizeChange, data, loading, sizeMode }) {
  const wasted = data ? (sizeMode === 'alloc'
    ? (data.groups || []).reduce((s, g) => s + g.files.slice(1).reduce((a, f) => a + (f.alloc || 0), 0), 0)
    : data.totalWasted) : 0;
  return (
    <div className="tab-extras dup-extras" id="dupExtras">
      <div className="extras-row">
        <div className="chip-group" role="group" aria-label="중복 최소 크기">
          <span className="extras-label">최소 크기</span>
          {DUP_SIZES.map((s) => (
            <button
              key={s.bytes}
              type="button"
              data-dup-min={s.bytes}
              className={'fchip' + (minSize === s.bytes ? ' active' : '')}
              onClick={() => onMinSizeChange(s.bytes)}
            >{s.label}</button>
          ))}
        </div>
        <div className="dup-summary" id="dupSummary">
          {loading && <span className="dim">동일 크기 → 부분 해시(앞·뒤 64KB SHA-256) 비교 중…</span>}
          {!loading && data && (
            <>
              <span className="dup-stat strong">중복 그룹 <b>{formatCount(data.groupCount || 0)}</b>개</span>
              <span className="dup-stat recover">회수 가능 <b>{formatBytes(wasted)}</b></span>
              <span className="dup-stat dim">후보 파일 {formatCount(data.candidateFiles || 0)}개 / 검사 {formatCount(data.scannedFiles || 0)}개</span>
            </>
          )}
        </div>
      </div>
    </div>
  );
}
