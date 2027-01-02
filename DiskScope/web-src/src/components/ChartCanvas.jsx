import React, { useEffect, useRef, useState } from 'react';
import { buildSunburstLayout, drawSunburst, hitTestSunburst } from '../sunburst.js';
import { buildTreemapLayout, drawTreemap, hitTestTreemap } from '../treemap.js';
import { perfMark, perfMeasure } from '../perf.js';

/* ChartCanvas — d3-hierarchy 레이아웃을 계산하고 Canvas 2D 로 그린다.
 * layout 계산은 slice/view/크기 변경 시에만, 다시 그리기는 hover/선택/강조/테마 변경 시에만 수행. */
export default function ChartCanvas({
  view, slice, theme, selectedKey, hoverKey, highlightExt,
  onHover, onChartClick, onChartDblClick, onCenterClick,
}) {
  const wrapRef = useRef(null);
  const canvasRef = useRef(null);
  const layoutRef = useRef(null);
  const geomRef = useRef({ w: 0, h: 0, dpr: 1 });
  const viewRef = useRef(view);
  const sliceRef = useRef(slice);
  const hoverKeyRef = useRef(hoverKey);
  const cbRef = useRef({ onHover, onChartClick, onChartDblClick, onCenterClick });
  const [size, setSize] = useState({ w: 0, h: 0 });
  const [layoutVersion, setLayoutVersion] = useState(0);
  const firstMarkedRef = useRef({ sunburst: false, treemap: false });

  viewRef.current = view;
  sliceRef.current = slice;
  hoverKeyRef.current = hoverKey;
  cbRef.current = { onHover, onChartClick, onChartDblClick, onCenterClick };

  // 컨테이너 크기 추적
  useEffect(() => {
    const el = wrapRef.current;
    if (!el) return undefined;
    const apply = () => {
      const r = el.getBoundingClientRect();
      const w = Math.max(10, Math.round(r.width));
      const h = Math.max(10, Math.round(r.height));
      setSize((prev) => (prev.w === w && prev.h === h ? prev : { w, h }));
    };
    apply();
    const ro = new ResizeObserver(apply);
    ro.observe(el);
    return () => ro.disconnect();
  }, []);

  // 레이아웃 계산 (d3-hierarchy partition / treemap)
  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas || size.w < 5 || size.h < 5) return;
    const dpr = Math.min(window.devicePixelRatio || 1, 2.5);
    canvas.width = Math.round(size.w * dpr);
    canvas.height = Math.round(size.h * dpr);
    canvas.style.width = size.w + 'px';
    canvas.style.height = size.h + 'px';
    geomRef.current = { w: size.w, h: size.h, dpr };
    const layout = view === 'sunburst'
      ? buildSunburstLayout(slice, size.w, size.h)
      : buildTreemapLayout(slice, size.w, size.h);
    layoutRef.current = layout;
    setLayoutVersion((v) => v + 1);
  }, [slice, view, size.w, size.h]);

  // 그리기 (레이아웃/선택/호버/확대강조/테마 변경 시)
  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    const { w, h, dpr } = geomRef.current;
    if (w < 5 || h < 5) return;
    const layout = layoutRef.current;
    if (view === 'sunburst') {
      drawSunburst(ctx, layout, { width: w, height: h, dpr, theme, selectedKey, hoverKey, highlightExt, slice });
      if (layout) {
        if (!firstMarkedRef.current.sunburst) {
          firstMarkedRef.current.sunburst = true;
          perfMark('ds:sunburst-first');
        }
        perfMark('ds:sunburst-rendered');
        perfMeasure('sunburst-switch', 'ds:sunburst-click', 'ds:sunburst-rendered');
      }
    } else {
      drawTreemap(ctx, layout, { width: w, height: h, dpr, theme, selectedKey, hoverKey, highlightExt });
      if (layout) {
        if (!firstMarkedRef.current.treemap) {
          firstMarkedRef.current.treemap = true;
          perfMark('ds:treemap-first');
        }
        perfMark('ds:treemap-rendered');
        perfMeasure('treemap-switch', 'ds:treemap-click', 'ds:treemap-rendered');
      }
    }
  }, [layoutVersion, selectedKey, hoverKey, highlightExt, view, slice, theme]);

  const getPos = (ev) => {
    const r = canvasRef.current.getBoundingClientRect();
    return { x: ev.clientX - r.left, y: ev.clientY - r.top };
  };
  const hitAt = (ev) => {
    const layout = layoutRef.current;
    if (!layout) return null;
    const p = getPos(ev);
    return viewRef.current === 'sunburst'
      ? hitTestSunburst(layout, p.x, p.y)
      : hitTestTreemap(layout, p.x, p.y);
  };

  const onPointerMove = (ev) => {
    const hit = hitAt(ev);
    const canvas = canvasRef.current;
    if (!hit) {
      canvas.style.cursor = 'default';
      if (hoverKeyRef.current !== null) cbRef.current.onHover({ key: null, node: null, cx: 0, cy: 0, leave: true });
      return;
    }
    if (hit.center) {
      canvas.style.cursor = 'pointer';
      if (hoverKeyRef.current !== null) cbRef.current.onHover({ key: null, node: null, cx: 0, cy: 0, leave: true });
      return;
    }
    const sec = hit.sector || hit.entry;
    canvas.style.cursor = sec.node.dir && !sec.node.other ? 'pointer' : 'default';
    cbRef.current.onHover({ key: sec.key, node: sec.node, cx: ev.clientX, cy: ev.clientY, leave: false });
  };

  const onPointerLeave = () => {
    if (hoverKeyRef.current !== null) cbRef.current.onHover({ key: null, node: null, cx: 0, cy: 0, leave: true });
  };

  const onClick = (ev) => {
    const hit = hitAt(ev);
    if (!hit) { cbRef.current.onChartClick(null, null); return; }
    if (hit.center) { cbRef.current.onCenterClick(); return; }
    const sec = hit.sector || hit.entry;
    cbRef.current.onChartClick(sec.node, sec.key);
  };

  const onDblClick = (ev) => {
    const hit = hitAt(ev);
    if (!hit) return;
    if (hit.center) { cbRef.current.onCenterClick(); return; }
    const sec = hit.sector || hit.entry;
    cbRef.current.onChartDblClick(sec.node, sec.key);
  };

  return (
    <div className="canvas-wrap" ref={wrapRef}>
      <canvas
        ref={canvasRef}
        className="chart-canvas"
        onPointerMove={onPointerMove}
        onPointerLeave={onPointerLeave}
        onClick={onClick}
        onDoubleClick={onDblClick}
      />
    </div>
  );
}
