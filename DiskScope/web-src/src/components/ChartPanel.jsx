import React from 'react';
import ChartCanvas from './ChartCanvas.jsx';
import { formatBytes, formatCount, formatPct, extColor } from '../format.js';

export default function ChartPanel({
  view, onView, slice, stats, totalSize, sizeMode, theme, extStats, highlightExt, onToggleExt,
  selectedKey, hoverKey, onHover, onChartClick, onChartDblClick, onCenterClick,
  path, onCrumb, zoomUp, visible,
}) {
  const hasKids = !!(slice && slice.children && slice.children.length && slice.size > 0);
  const emptyMsg = !slice ? '데이터가 없습니다' : (slice.size > 0 ? '이 폴더는 비어 있습니다' : '표시할 항목이 없습니다');

  let title = null;
  if (slice) {
    const total = totalSize != null ? totalSize : (stats && stats.logical > 0 ? stats.logical : 0);
    const share = total > 0 ? (slice.size / total) * 100 : 0;
    title = (
      <>
        <nav className="chart-crumbs" aria-label="차트 범위 경로">
          {(path || []).map((seg, idx) => (
            <React.Fragment key={idx + ':' + seg.i}>
              {idx > 0 && <span className="crumb-sep">›</span>}
              <button
                type="button"
                className={'crumb' + (idx === path.length - 1 ? ' current' : '')}
                data-crumb={idx}
                title={seg.name}
                onClick={() => onCrumb && onCrumb(idx)}
              >{idx === 0 ? (seg.name || '') : seg.name}</button>
            </React.Fragment>
          ))}
        </nav>
        <span className="dot-sep">·</span>
        <span className="vt-size">{formatBytes(slice.size)}</span>
        <span className="vt-mode" title={sizeMode === 'alloc' ? '할당 크기(Size on Disk)' : '논리 크기'}>{sizeMode === 'alloc' ? '할당' : '논리'}</span>
        {share < 99.5 && <span className="vt-share"> · 전체의 {formatPct(share)}</span>}
        {slice.dir && <span className="vt-files"> · {formatCount(slice.files)}개 파일</span>}
      </>
    );
  }

  return (
    <section className="panel chart-panel" aria-label="시각화 패널" style={visible === false ? { display: 'none' } : undefined}>
      <div className="chart-head">
        <div className="seg" role="group" aria-label="시각화 전환">
          <button
            type="button"
            className={'seg-btn' + (view === 'treemap' ? ' active' : '')}
            data-view="treemap"
            onClick={() => onView('treemap')}
          >Treemap</button>
          <button
            type="button"
            className={'seg-btn' + (view === 'sunburst' ? ' active' : '')}
            data-view="sunburst"
            onClick={() => onView('sunburst')}
          >Sunburst</button>
        </div>
        <div className="view-title" id="viewTitle">{title}</div>
        <button
          type="button"
          className={'btn ghost small chart-up' + (path && path.length > 1 ? '' : ' hidden')}
          id="zoomUpBtn"
          title="차트 범위를 상위 폴더로 (← / Backspace)"
          onClick={zoomUp}
        >↑ 상위로</button>
      </div>

      <div className="canvas-host">
        <ChartCanvas
          view={view}
          slice={hasKids ? slice : null}
          theme={theme}
          selectedKey={selectedKey}
          hoverKey={hoverKey}
          highlightExt={highlightExt}
          onHover={onHover}
          onChartClick={onChartClick}
          onChartDblClick={onChartDblClick}
          onCenterClick={onCenterClick}
        />
        {!hasKids && <div className="canvas-empty">{emptyMsg}</div>}
      </div>

      <div className="legend" aria-label="확장자 범례">
        <span className="legend-label">확장자</span>
        {extStats.slice(0, 9).map((it) => (
          <button
            key={it.ext}
            type="button"
            className={'legend-item' + (highlightExt === it.ext ? ' active' : '')}
            data-ext={it.ext}
            title={'.' + it.ext + ' · ' + formatCount(it.count) + '개 · ' + formatBytes(it.size) + (sizeMode === 'alloc' ? ' (할당)' : '') + ' — 클릭하면 강조'}
            onClick={() => onToggleExt(it.ext)}
          >
            <span className="dot" style={{ background: extColor(it.ext, it.cat | 0, theme) }} />
            <span className="lname">.{it.ext}</span>
            <span className="lsize">{formatBytes(it.size)}</span>
          </button>
        ))}
        {extStats.length > 0 && <span className="legend-note">클릭 → 강조</span>}
      </div>
    </section>
  );
}
