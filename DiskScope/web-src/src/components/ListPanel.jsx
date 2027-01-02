import React, { useEffect, useMemo, useRef } from 'react';
import { useReactTable, getCoreRowModel, flexRender, createColumnHelper } from '@tanstack/react-table';
import { useVirtualizer } from '@tanstack/react-virtual';
import { formatBytes, formatCount, formatDate, formatPct } from '../format.js';
import { kindLabel } from '../snapshotDiff.js';
import { perfMark } from '../perf.js';

const ROW_H = 28;
const columnHelper = createColumnHelper();

/* ---- 정적인 작은 SVG 아이콘 (테마 CSS 변수 사용) ---- */
function FolderIcon() {
  return (
    <svg className="ico" width="13" height="13" viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <path d="M1.5 3.5h4.2l1.3 1.5h7.5v8h-13v-9.5z" fill="var(--ico-folder-fill)" stroke="var(--ico-folder-stroke)" strokeWidth="1" />
    </svg>
  );
}
function FileIcon() {
  return (
    <svg className="ico" width="12" height="12" viewBox="0 0 16 16" fill="none" aria-hidden="true">
      <path d="M3.5 1.5h6l3 3v10h-9v-13z" fill="var(--ico-file-fill)" stroke="var(--ico-file-stroke)" strokeWidth="1" />
      <path d="M9.5 1.5v3h3" stroke="var(--ico-file-stroke)" strokeWidth="1" />
    </svg>
  );
}

function NameCell({ row, table }) {
  const m = table.options.meta;
  const r = row.original;
  const inBasket = m.basketKeys.has(r.key);
  const isTreeRow = m.tab === 'tree' && r.kind === 'node';
  const hasCaret = !!((r.kind === 'node' && r.dir && r.hasChildren) || r.kind === 'group');
  const caretOpen = r.kind === 'group' ? !!r.expanded : !!(r.kind === 'node' && r.expanded);
  const depth = r.depth != null ? r.depth : ((r.kind === 'path' || r.kind === 'dupfile') ? 1 : 0);
  const dirIcon = !!r.dir || r.kind === 'group' || r.kind === 'dupgroup' || r.kind === 'path';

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

  const showHint = !!(r.hint && (r.kind === 'node' || r.kind === 'dupfile' || r.kind === 'path'));
  const hintInTree = !!(isTreeRow && r.hint && r.hint.level === 'data');
  const appDataBadge = !!(isTreeRow && r.dir && (r.cat & 8) && String(r.name || '').toLowerCase() === 'appdata');

  return (
    <div className={'name-cell' + (r.kind === 'path' ? ' is-path' : '') + (r.kind === 'group' ? ' is-group' : '') + (r.kind === 'dupgroup' ? ' is-group' : '')}>
      {Array.from({ length: depth }).map((_, d) => <span key={d} className="guide" aria-hidden="true" />)}
      <span
        className={'caret' + (hasCaret ? (caretOpen ? ' open' : '') : ' none')}
        onClick={hasCaret ? onCaretClick : undefined}
        role={hasCaret ? 'button' : undefined}
        aria-label={hasCaret ? (caretOpen ? '접기' : '펼치기') : undefined}
        title={hasCaret ? (r.kind === 'group' ? '경로 펼치기/접기' : (caretOpen ? '폴더 접기' : '폴더 펼치기')) : undefined}
      >{hasCaret ? (caretOpen ? '▾' : '▸') : ''}</span>
      <span className="row-ico" aria-hidden="true">{dirIcon ? <FolderIcon /> : <FileIcon />}</span>
      <span className="rname" title={r.title || r.path || r.name}>{r.name}</span>
      {appDataBadge && <span className="hint-badge data tone-info">AppData</span>}
      {r.kind === 'group' && r.orphan && <span className="hint-badge caution">고아</span>}
      {r.kind === 'group' && r.confidence && (
        <span className={'badge-conf ' + r.confidence}>
          {{ exact: '정확', inferred: '추정', unknown: '미상' }[r.confidence] || r.confidence}
        </span>
      )}
      {r.kind === 'node' && !!(r.node.cat & 1024) && <span className="hint-badge caution">고아</span>}
      {r.kind === 'diff' && <span className={'badge-delta ' + r.deltaKind}>{kindLabel(r.deltaKind)}</span>}
      {r.kind === 'dupfile' && r.original && <span className="hint-badge safe">원본</span>}
      {r.kind === 'dupfile' && !r.original && <span className="hint-badge caution">중복</span>}
      {r.cloud && <span className="hint-badge data" title="클라우드 온라인 전용 스텁 — 로컬 할당 0, 열 때 다운로드">☁ 클라우드</span>}
      {r.sparse && <span className="hint-badge data" title="스파스 파일 — 할당 크기가 논리 크기보다 작음">스파스</span>}
      {r.hardlinkDup && <span className="hint-badge caution" title="같은 파일의 추가 하드링크 — 크기 합산 제외">하드링크 중복</span>}
      {showHint && !hintInTree && (
        <span className={'hint-badge ' + (r.hint.tone || r.hint.level)} title={r.hint.text}>{r.hint.label}</span>
      )}
      {r.sub && <span className="rsub" title={r.sub}>{r.sub}</span>}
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
      {r.kind !== 'ext' && r.kind !== 'diff' && r.kind !== 'dupgroup' && (
        <>
          <span className="flex-spacer" />
          <button
            type="button"
            className={'basket-btn' + (inBasket ? ' in' : '')}
            title={inBasket ? '바구니에서 빼기 (Space / D)' : '삭제 바구니에 담기 (Space / D)'}
            onClick={onBasketClick}
            tabIndex={-1}
          >{inBasket ? '✓' : '＋'}</button>
        </>
      )}
    </div>
  );
}

function PctCell({ row }) {
  const r = row.original;
  const w = Math.max(0, Math.min(100, r.pct || 0));
  return (
    <div className="pct-cell">
      <div className="pct-track"><div className="pct-fill" style={{ width: w + '%' }} /></div>
      <span className="pct-txt">{formatPct(r.pct)}</span>
    </div>
  );
}

function LogicalCell({ row }) {
  const r = row.original;
  if (r.kind === 'diff') {
    return (
      <span
        className={'size-txt delta ' + r.deltaKind}
        title={'이전 ' + formatBytes(r.prevSize) + ' → 현재 ' + formatBytes(r.currentSize)}
      >{r.deltaText}</span>
    );
  }
  const v = r.logicalSize != null ? r.logicalSize : (r.size || 0);
  return <span className="size-txt" title={'논리 크기 ' + formatBytes(v)}>{formatBytes(v)}</span>;
}

function AllocCell({ row }) {
  const r = row.original;
  const v = r.allocSize != null ? r.allocSize : (r.size || 0);
  return <span className="size-txt dim" title={'할당 크기(Size on Disk) ' + formatBytes(v)}>{formatBytes(v)}</span>;
}

function MtimeCell({ row }) {
  const r = row.original;
  const txt = formatDate(r.mtime);
  return <span className="date-txt">{txt}</span>;
}

function FilesCell({ row }) {
  const r = row.original;
  if (r.filesText != null) return <span className="count-txt dim">{r.filesText}</span>;
  if (r.kind === 'ext') return <span className="count-txt">{formatCount(r.files)}개</span>;
  if (r.kind === 'group') return <span className="count-txt">{formatCount(r.files)}개 경로</span>;
  if (r.kind === 'dupgroup') return <span className="count-txt">{formatCount(r.files)}개 파일</span>;
  if (r.kind === 'diff') return <span className="count-txt dim">{kindLabel(r.deltaKind)}</span>;
  if (r.kind === 'path') return <span className="count-txt dim">—</span>;
  if (r.node && r.node.dir) return <span className="count-txt">{formatCount(r.files || 0)}</span>;
  return <span className="count-txt dim">—</span>;
}

const COLUMNS = [
  columnHelper.accessor('name', { id: 'name', header: '이름', cell: NameCell, enableSorting: true, sortDescFirst: false }),
  columnHelper.accessor('pct', { id: 'pct', header: '% 점유', cell: PctCell, enableSorting: true, sortDescFirst: true }),
  columnHelper.accessor('logical', { id: 'logical', header: '논리 크기', cell: LogicalCell, enableSorting: true, sortDescFirst: true }),
  columnHelper.accessor('alloc', { id: 'alloc', header: '할당 크기', cell: AllocCell, enableSorting: true, sortDescFirst: true }),
  columnHelper.accessor('mtime', { id: 'mtime', header: '수정일', cell: MtimeCell, enableSorting: true, sortDescFirst: true }),
  columnHelper.accessor('files', { id: 'files', header: '파일 수', cell: FilesCell, enableSorting: true, sortDescFirst: true }),
];

export default function ListPanel({
  rows, tab, loading,
  sorting, onSortingChange,
  focusIndex, selectedKey, hoverKey, basketKeys,
  onRowClick, onRowDblClick, onRowHover, onRowBasket, onCaretClick, onDupGroupBasket,
  extras,
}) {
  const parentRef = useRef(null);
  const markedRef = useRef(false);

  const meta = useMemo(() => ({
    tab, basketKeys, selectedKey, hoverKey, focusIndex,
    onRowBasket, onCaretClick, onDupGroupBasket,
  }), [tab, basketKeys, selectedKey, hoverKey, focusIndex, onRowBasket, onCaretClick, onDupGroupBasket]);

  const table = useReactTable({
    data: rows,
    columns: COLUMNS,
    getRowId: (r) => r.key,
    getCoreRowModel: getCoreRowModel(),
    manualSorting: true,
    enableSortingRemoval: false,
    state: { sorting },
    onSortingChange,
    meta,
  });

  const virtualizer = useVirtualizer({
    count: rows.length,
    getScrollElement: () => parentRef.current,
    estimateSize: () => ROW_H,
    overscan: 14,
  });

  useEffect(() => {
    if (focusIndex >= 0 && focusIndex < rows.length) {
      virtualizer.scrollToIndex(focusIndex, { align: 'auto' });
    }
  }, [focusIndex, rows.length]);

  useEffect(() => {
    if (!markedRef.current && rows.length > 0) {
      markedRef.current = true;
      perfMark('ds:rows-ready');
    }
  }, [rows.length]);

  const tableRows = table.getRowModel().rows;
  const headers = table.getHeaderGroups()[0]?.headers || [];
  const vItems = virtualizer.getVirtualItems();

  return (
    <section className="panel list-panel" aria-label="목록 패널">
      {extras}

      <div className="table-head ds-table" role="row">
        {headers.map((header) => {
          const sorted = header.column.getIsSorted();
          let label = null;
          if (tab === 'diff' && header.column.id === 'logical') label = '증감';
          if (tab === 'diff' && header.column.id === 'alloc') label = '현재 크기';
          const sortTitle = header.column.id === 'name' ? '이름순 정렬'
            : header.column.id === 'pct' ? '점유율(활성 크기)순 정렬'
              : header.column.id === 'logical' ? (tab === 'diff' ? '증감 큰 순 정렬' : '논리 크기순 정렬')
                : header.column.id === 'alloc' ? '할당 크기순 정렬'
                  : header.column.id === 'mtime' ? '수정일순 정렬' : '파일 수순 정렬';
          return (
            <div
              key={header.id}
              className={'th col-' + header.column.id + (header.column.getCanSort() ? ' sortable' : '') + (sorted ? ' sorted' : '')}
              onClick={header.column.getToggleSortingHandler()}
              title={sortTitle}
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
                data-depth={r.depth != null ? r.depth : ''}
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
