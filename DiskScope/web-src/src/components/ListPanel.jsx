import React, { useEffect, useMemo, useRef } from 'react';
import { useReactTable, getCoreRowModel, flexRender, createColumnHelper } from '@tanstack/react-table';
import { useVirtualizer } from '@tanstack/react-virtual';
import {
  colorForNode, extColor, formatBytes, formatCount, formatPct, PAL, SAFETY_INFO,
} from '../format.js';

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
  else if (r.node) color = colorForNode(r.node);

  const onCaretClick = (ev) => {
    ev.stopPropagation();
    m.onCaretClick(row.index);
  };
  const onBasketClick = (ev) => {
    ev.stopPropagation();
    if (r.kind === 'ext') return;
    m.onRowBasket(row.index);
  };

  return (
    <div className={'name-cell' + (r.kind === 'path' ? ' is-path' : '') + (r.kind === 'group' ? ' is-group' : '')}>
      <span
        className={'caret' + (hasCaret ? (caretOpen ? ' open' : '') : ' none')}
        onClick={hasCaret ? onCaretClick : undefined}
        role={hasCaret ? 'button' : undefined}
        title={hasCaret ? (r.kind === 'group' ? '경로 펼치기/접기' : '이 폴더로 들어가기') : undefined}
      >{hasCaret ? '▸' : ''}</span>
      <Dot color={color} />
      <span className="rname" title={r.title || r.name}>{r.name}</span>
      {r.kind === 'group' && r.orphan && <span className="badge-orphan">고아</span>}
      {r.kind === 'group' && r.confidence && (
        <span className={'badge-conf ' + r.confidence}>
          {{ exact: '정확', inferred: '추정', unknown: '미상' }[r.confidence] || r.confidence}
        </span>
      )}
      {r.kind === 'node' && !!(r.node.cat & 1024) && <span className="badge-orphan">고아</span>}
      {r.sub && <span className="rsub" title={r.sub}>{r.sub}</span>}
      <span className="flex-spacer" />
      {r.kind !== 'ext' && (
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
  const w = Math.max(0, Math.min(100, r.pct || 0));
  return (
    <div className="pct-cell">
      <div className="pct-track"><div className="pct-fill" style={{ width: w + '%', background: color }} /></div>
      <span className="pct-txt">{formatPct(r.pct)}</span>
    </div>
  );
}

function SizeCell({ row }) {
  return <span className="size-txt">{formatBytes(row.original.size)}</span>;
}

function FilesCell({ row }) {
  const r = row.original;
  if (r.kind === 'ext') return <span className="count-txt">{formatCount(r.files)}개</span>;
  if (r.kind === 'group') return <span className="count-txt">{formatCount(r.files)}개 경로</span>;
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
  { id: 'appdata', label: '앱(AppData)' },
  { id: 'ext', label: '확장자' },
];

export default function ListPanel({
  rows, tab, onTab, appdataCount, listInfo, loading,
  sorting, onSortingChange,
  focusIndex, selectedKey, hoverKey, basketKeys,
  onRowClick, onRowDblClick, onRowHover, onRowBasket, onCaretClick,
}) {
  const parentRef = useRef(null);

  const meta = useMemo(() => ({
    basketKeys, selectedKey, hoverKey, focusIndex,
    onRowBasket, onCaretClick,
  }), [basketKeys, selectedKey, hoverKey, focusIndex, onRowBasket, onCaretClick]);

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
            </button>
          ))}
        </div>
        <div className="list-info" id="listInfo">{listInfo}</div>
      </div>

      <div className="table-head ds-table" role="row">
        {headers.map((header) => {
          const sorted = header.column.getIsSorted();
          return (
            <div
              key={header.id}
              className={'th col-' + header.column.id + (header.column.getCanSort() ? ' sortable' : '') + (sorted ? ' sorted' : '')}
              onClick={header.column.getToggleSortingHandler()}
              title={header.column.id === 'name' ? '이름순 정렬' : header.column.id === 'pct' ? '비율순 정렬' : header.column.id === 'size' ? '크기순 정렬' : '파일 수순 정렬'}
            >
              <span>{flexRender(header.column.columnDef.header, header.getContext())}</span>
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
