import React, { useEffect, useMemo, useRef } from 'react';
import { useReactTable, getCoreRowModel, flexRender, createColumnHelper } from '@tanstack/react-table';
import { useVirtualizer } from '@tanstack/react-virtual';
import {
  colorForNode, extColor, formatBytes, formatCount, formatPct, PAL,
} from '../format.js';
import { kindLabel } from '../snapshotDiff.js';

const ROW_H = 36;
const columnHelper = createColumnHelper();

/* ---- 셀 렌더러 (table.options.meta 를 통해 상태/콜백 접근) ---- */
function Dot({ color }) {
  return <span className="cd" style={{ background: color }} />;
}

function NameCell({ row, table }) {
  const m = table.options.meta;
  const r = row.original;
  const inBasket = m.basketKeys.has(r.key);
  const hasCaret = (r.kind === 'node' && r.node && r.node.dir && r.node.childCount > 0) || r.kind === 'group';
  const caretOpen = r.kind === 'group' ? r.expanded : r.kind === 'node' && r.node && r.node.dir;

  let color = r.color || PAL.OTHER;
  if (r.kind === 'group') color = r.orphan ? PAL.ORPHAN : PAL.APPDATA;
  else if (r.kind === 'path') color = r.safety === 'safe' ? '#3ddc97' : r.safety === 'data' ? '#4cc2ff' : '#f5b34a';
  else if (r.kind === 'ext') color = extColor(r.ext, r.cat | 0);
  else if (r.kind === 'dupgroup') color = '#f5b34a';
  else if (r.kind === 'dupfile') color = r.original ? '#3ddc97' : '#f5b34a';
  else if (r.kind === 'diff') color = r.deltaKind === 'decrease' || r.deltaKind === 'removed' ? '#4cc2ff' : '#3ddc97';
  else if (r.node) color = colorForNode(r.node);

  const onCaretClick = (ev) => {
    ev.stopPropagation();
    m.onCaretClick(row.index);
  };
  const onBasketClick = (ev) => {
    ev.stopPropagation();
    if (r.kind === 'ext' || r.kind === 'diff') return;
    m.onRowBasket(row.index);
  };
  const onDupGroupBasket = (ev) => {
    ev.stopPropagation();
    m.onDupGroupBasket(row.index);
  };

  return (
    <div className={'name-cell' + (r.kind === 'path' ? ' is-path' : '') + (r.kind === 'group' ? ' is-group' : '') + (r.kind === 'dupgroup' ? ' is-group' : '')}>
      <span
        className={'caret' + (hasCaret ? (caretOpen ? ' open' : '') : ' none')}
        onClick={hasCaret ? onCaretClick : undefined}
        role={hasCaret ? 'button' : undefined}
        title={hasCaret ? (r.kind === 'group' ? '경로 펼치기/접기' : '이 폴더로 들어가기') : undefined}
      >{hasCaret ? '▸' : ''}</span>
      <Dot color={color} />
      <span className="rname" title={r.title || r.path || r.name}>{r.name}</span>
      {r.kind === 'group' && r.orphan && <span className="badge-orphan">고아</span>}
      {r.kind === 'group' && r.confidence && (
        <span className={'badge-conf ' + r.confidence}>
          {{ exact: '정확', inferred: '추정', unknown: '미상' }[r.confidence] || r.confidence}
        </span>
      )}
      {r.kind === 'node' && !!(r.node.cat & 1024) && <span className="badge-orphan">고아</span>}
      {r.kind === 'diff' && <span className={'badge-delta ' + r.deltaKind}>{kindLabel(r.deltaKind)}</span>}
      {r.kind === 'dupfile' && r.original && <span className="badge-orig">원본</span>}
      {r.kind === 'dupfile' && !r.original && <span className="badge-copy">중복</span>}
      {r.cloud && <span className="badge-cloud" title="클라우드 온라인 전용 스텁 — 로컬 할당 0, 열 때 다운로드">☁ 클라우드</span>}
      {r.sparse && <span className="badge-sparse" title="스파스 파일 — 할당 크기가 논리 크기보다 작음">스파스</span>}
      {r.hardlinkDup && <span className="badge-hardlink" title="같은 파일의 추가 하드링크 — 크기 합산 제외">하드링크 중복</span>}
      {r.hint && (r.kind === 'node' || r.kind === 'dupfile') && (
        <span className={'hint-badge ' + (r.hint.tone || r.hint.level)} title={r.hint.text}>{r.hint.label}</span>
      )}
      {r.sub && <span className="rsub" title={r.sub}>{r.sub}</span>}
      {r.kind !== 'diff' && r.kind !== 'dupgroup' && r.kind !== 'dupfile' && <span className="flex-spacer" />}
      {r.kind === 'dupgroup' && (
        <>
          <span className="flex-spacer" />
          <span className="dup-group-recover" title="중복 사본을 모두 정리하면 확보되는 용량">회수 {formatBytes(r.wasted)}</span>
          <button
            type="button"
            className="btn tiny dup-basket-all"
            title="원본 1개를 남기고 나머지 중복 사본을 모두 바구니에 담기"
            onClick={onDupGroupBasket}
            tabIndex={-1}
          >원본 남기고 담기</button>
        </>
      )}
      {r.kind === 'dupfile' && <span className="flex-spacer" />}
      {r.kind !== 'ext' && r.kind !== 'diff' && r.kind !== 'dupgroup' && (
        <button
          type="button"
          className={'basket-btn' + (inBasket ? ' in' : '')}
          title={inBasket ? '바구니에서 빼기 (Space / D)' : '삭제 바구니에 담기 (Space / D)'}
          onClick={onBasketClick}
          tabIndex={-1}
        >{inBasket ? '✓' : '＋'}</button>
      )}
    </div>
  );
}

function PctCell({ row }) {
  const r = row.original;
  let color = r.color || PAL.OTHER;
  if (r.kind === 'group') color = r.orphan ? PAL.ORPHAN : PAL.APPDATA;
  if (r.kind === 'ext') color = extColor(r.ext, r.cat | 0);
  else if (r.kind === 'path') color = r.safety === 'safe' ? '#3ddc97' : r.safety === 'data' ? '#4cc2ff' : '#f5b34a';
  else if (r.kind === 'node' && r.node) color = colorForNode(r.node);
  else if (r.kind === 'dupgroup') color = '#f5b34a';
  else if (r.kind === 'diff') color = r.deltaKind === 'decrease' || r.deltaKind === 'removed' ? '#4cc2ff' : '#3ddc97';
  const w = Math.max(0, Math.min(100, r.pct || 0));
  return (
    <div className="pct-cell">
      <div className="pct-track"><div className="pct-fill" style={{ width: w + '%', background: color }} /></div>
      <span className="pct-txt">{formatPct(r.pct)}</span>
    </div>
  );
}

function SizeCell({ row }) {
  const r = row.original;
  if (r.kind === 'diff') {
    return (
      <span
        className={'size-txt delta ' + r.deltaKind}
        title={formatBytes(r.prevSize) + ' → ' + formatBytes(r.currentSize)}
      >{r.deltaText}</span>
    );
  }
  return <span className="size-txt">{formatBytes(r.size)}</span>;
}

function FilesCell({ row }) {
  const r = row.original;
  if (r.filesText != null) return <span className="count-txt dim">{r.filesText}</span>;
  if (r.kind === 'ext') return <span className="count-txt">{formatCount(r.files)}개</span>;
  if (r.kind === 'group') return <span className="count-txt">{formatCount(r.files)}개 경로</span>;
  if (r.kind === 'dupgroup') return <span className="count-txt">{formatCount(r.files)}개 파일</span>;
  if (r.kind === 'diff') return <span className="count-txt dim">{kindLabel(r.deltaKind)}</span>;
  if (r.kind === 'path') return <span className="count-txt">—</span>;
  if (r.node && r.node.dir) return <span className="count-txt">{formatCount(r.files || 0)}개</span>;
  return <span className="count-txt dim">—</span>;
}

const COLUMNS = [
  columnHelper.accessor('name', { id: 'name', header: '폴더 / 이름', cell: NameCell, enableSorting: true }),
  columnHelper.accessor('pct', { id: 'pct', header: '%', cell: PctCell, enableSorting: true }),
  columnHelper.accessor('size', { id: 'size', header: '크기', cell: SizeCell, enableSorting: true }),
  columnHelper.accessor('files', { id: 'files', header: '파일 수', cell: FilesCell, enableSorting: true }),
];

const TABS = [
  { id: 'tree', label: '폴더 트리' },
  { id: 'big', label: '큰 파일' },
  { id: 'old', label: '오래된 파일' },
  { id: 'dup', label: '중복' },
  { id: 'diff', label: '스냅샷' },
  { id: 'appdata', label: '앱(AppData)' },
  { id: 'ext', label: '확장자' },
];

export default function ListPanel({
  rows, tab, onTab, appdataCount, dupCount, listInfo, loading,
  sorting, onSortingChange,
  focusIndex, selectedKey, hoverKey, basketKeys,
  onRowClick, onRowDblClick, onRowHover, onRowBasket, onCaretClick, onDupGroupBasket,
  extras,
}) {
  const parentRef = useRef(null);

  const meta = useMemo(() => ({
    basketKeys, selectedKey, hoverKey, focusIndex,
    onRowBasket, onCaretClick, onDupGroupBasket,
  }), [basketKeys, selectedKey, hoverKey, focusIndex, onRowBasket, onCaretClick, onDupGroupBasket]);

  const table = useReactTable({
    data: rows,
    columns: COLUMNS,
    getRowId: (r) => r.key,
    getCoreRowModel: getCoreRowModel(),
    manualSorting: true,
    state: { sorting },
    onSortingChange,
    meta,
  });

  const virtualizer = useVirtualizer({
    count: rows.length,
    getScrollElement: () => parentRef.current,
    estimateSize: () => ROW_H,
    overscan: 12,
  });

  useEffect(() => {
    if (focusIndex >= 0 && focusIndex < rows.length) {
      virtualizer.scrollToIndex(focusIndex, { align: 'auto' });
    }
  }, [focusIndex, rows.length]);

  const tableRows = table.getRowModel().rows;
  const headers = table.getHeaderGroups()[0]?.headers || [];
  const vItems = virtualizer.getVirtualItems();

  return (
    <section className="panel list-panel" aria-label="목록 패널">
      <div className="tabs-bar">
        <div className="tabs" role="tablist" aria-label="보기 탭">
          {TABS.map((t) => (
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
              {t.id === 'appdata' && appdataCount > 0 && <span className="tab-count">{appdataCount}</span>}
              {t.id === 'dup' && dupCount > 0 && <span className="tab-count warn">{dupCount}</span>}
            </button>
          ))}
        </div>
        <div className="list-info" id="listInfo">{listInfo}</div>
      </div>

      {extras}

      <div className="table-head ds-table" role="row">
        {headers.map((header) => {
          const sorted = header.column.getIsSorted();
          const label = header.column.id === 'size' && tab === 'diff' ? '증감' : null;
          return (
            <div
              key={header.id}
              className={'th col-' + header.column.id + (header.column.getCanSort() ? ' sortable' : '') + (sorted ? ' sorted' : '')}
              onClick={header.column.getToggleSortingHandler()}
              title={header.column.id === 'name' ? '이름순 정렬' : header.column.id === 'pct' ? '비율순 정렬' : header.column.id === 'size' ? (tab === 'diff' ? '증감 큰 순 정렬' : '크기순 정렬') : '파일 수순 정렬'}
            >
              <span>{label || flexRender(header.column.columnDef.header, header.getContext())}</span>
              <span className="sort-ind">{sorted === 'asc' ? '▲' : sorted === 'desc' ? '▼' : ''}</span>
            </div>
          );
        })}
      </div>

      <div className="list-scroll" ref={parentRef} tabIndex={0} aria-label="항목 목록">
        <div className="list-total" style={{ height: virtualizer.getTotalSize() + 'px' }}>
          {vItems.map((vi) => {
            const tr = tableRows[vi.index];
            if (!tr) return null;
            const r = tr.original;
            const cls = [
              'ds-row', 'ds-table',
              'kind-' + r.kind,
              vi.index === focusIndex ? 'is-focus' : '',
              r.key === selectedKey ? 'is-selected' : '',
              r.key === hoverKey ? 'is-hover' : '',
              basketKeys.has(r.key) ? 'in-basket' : '',
            ].filter(Boolean).join(' ');
            return (
              <div
                key={tr.id}
                data-index={vi.index}
                data-key={r.key}
                className={cls}
                style={{ transform: 'translateY(' + vi.start + 'px)', height: ROW_H + 'px' }}
                onClick={() => onRowClick(vi.index)}
                onDoubleClick={() => onRowDblClick(vi.index)}
                onMouseEnter={() => onRowHover(vi.index)}
                onMouseLeave={() => onRowHover(null)}
              >
                {tr.getVisibleCells().map((cell) => (
                  <div key={cell.id} className={'td col-' + cell.column.id}>
                    {flexRender(cell.column.columnDef.cell, cell.getContext())}
                  </div>
                ))}
              </div>
            );
          })}
        </div>
        {loading && <div className="list-loading">불러오는 중…</div>}
        {!loading && rows.length === 0 && <div className="list-empty">표시할 항목이 없습니다</div>}
      </div>
    </section>
  );
}
