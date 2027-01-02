/* treemap.js — d3-hierarchy treemap()(Squarified) 레이아웃 계산 + Canvas 2D 고속 드로잉 */
import { hierarchy, treemap, treemapSquarify } from 'd3-hierarchy';
import { colorForNode, shade, rgba, formatBytes } from './format.js';

const FONT = '"Segoe UI", "Malgun Gothic", "Noto Sans KR", sans-serif';
export const HEADER_H = 17;

function ellipsis(ctx, text, maxW) {
  text = String(text == null ? '' : text);
  if (ctx.measureText(text).width <= maxW) return text;
  let lo = 0, hi = text.length;
  while (lo < hi) {
    const mid = (lo + hi + 1) >> 1;
    if (ctx.measureText(text.slice(0, mid) + '…').width <= maxW) lo = mid; else hi = mid - 1;
  }
  return lo <= 0 ? '' : text.slice(0, lo) + '…';
}

function roundRectPath(ctx, x, y, w, h, r) {
  if (w <= 0 || h <= 0) return;
  r = Math.max(0, Math.min(r, w / 2, h / 2));
  ctx.beginPath();
  if (r <= 0.5) { ctx.rect(x, y, w, h); return; }
  ctx.moveTo(x + r, y);
  ctx.lineTo(x + w - r, y); ctx.arcTo(x + w, y, x + w, y + r, r);
  ctx.lineTo(x + w, y + h - r); ctx.arcTo(x + w, y + h, x + w - r, y + h, r);
  ctx.lineTo(x + r, y + h); ctx.arcTo(x, y + h, x, y + h - r, r);
  ctx.lineTo(x, y + r); ctx.arcTo(x, y, x + r, y, r);
  ctx.closePath();
}

export function buildTreemapLayout(slice, width, height) {
  if (!slice || !slice.children || !slice.children.length || !(slice.size > 0)) return null;
  const W = Math.max(10, width), H = Math.max(10, height);
  const root = hierarchy(slice, (d) => (d.children && d.children.length ? d.children : null));
  root.sum((d) => (d.children && d.children.length ? 0 : Math.max(0, d.size || 0)));

  const keyOf = new Map();
  const assignKeys = (n, parentKey) => {
    let k;
    if (n.data && n.data.other) {
      const idx = n.parent ? n.parent.children.indexOf(n) : 0;
      k = 'o:' + parentKey + ':' + idx;
    } else if (n.data && n.data.i != null) {
      k = 'n' + n.data.i;
    } else {
      k = 'u:' + parentKey + ':' + (n.parent ? n.parent.children.indexOf(n) : 0);
    }
    keyOf.set(n, k);
    if (n.children) for (const c of n.children) assignKeys(c, k);
  };
  assignKeys(root, 'root');

  const layout = treemap()
    .size([W, H])
    .tile(treemapSquarify)
    .round(false)
    .paddingOuter(2)
    .paddingInner(2)
    .paddingTop((n) => (n.depth >= 1 && n.children && n.children.length ? HEADER_H : 0))
    .paddingLeft((n) => (n.depth >= 1 && n.children && n.children.length ? 2 : 0))
    .paddingRight((n) => (n.depth >= 1 && n.children && n.children.length ? 2 : 0))
    .paddingBottom((n) => (n.depth >= 1 && n.children && n.children.length ? 2 : 0));
  layout(root);

  const entries = [];
  const byKey = new Map();
  root.each((n) => {
    if (n === root) return;
    const x = n.x0, y = n.y0, w = n.x1 - n.x0, h = n.y1 - n.y0;
    if (w < 1.5 || h < 1.5) return;
    const hasChildren = !!(n.children && n.children.length);
    const key = keyOf.get(n);
    const e = {
      key,
      node: n.data,
      depth: n.depth,
      x, y, w, h,
      hasChildren,
      header: hasChildren ? HEADER_H : 0,
      parentKey: keyOf.get(n.parent),
      isOther: !!n.data.other,
    };
    entries.push(e);
    byKey.set(key, e);
  });

  return { root, slice, entries, byKey, width: W, height: H };
}

export function hitTestTreemap(layout, x, y) {
  if (!layout) return null;
  const list = layout.entries;
  for (let i = list.length - 1; i >= 0; i--) {
    const e = list[i];
    if (x >= e.x && x <= e.x + e.w && y >= e.y && y <= e.y + e.h) return { entry: e };
  }
  return null;
}

export function drawTreemap(ctx, layout, opts) {
  const W = opts.width || 0, H = opts.height || 0, dpr = opts.dpr || 1;
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.clearRect(0, 0, W, H);
  if (!layout) return;

  const hover = opts.hoverKey || null;
  const selected = opts.selectedKey || null;
  const hlExt = opts.highlightExt || null;

  for (const e of layout.entries) {
    const { x, y, w, h } = e;
    if (w <= 0.5 || h <= 0.5) continue;
    const node = e.node;
    const base = colorForNode(node);
    const isDir = !!node.dir && !e.isOther;
    const glow = hlExt && node.ext === hlExt && !isDir;
    const dimmed = hlExt && !glow;

    ctx.save();
    ctx.globalAlpha = dimmed ? 0.22 : 1;

    if (e.hasChildren) {
      ctx.fillStyle = rgba(shade(base, -0.62), 0.94);
      roundRectPath(ctx, x, y, w, h, 4);
      ctx.fill();
      ctx.strokeStyle = 'rgba(255,255,255,0.10)';
      ctx.lineWidth = 1;
      ctx.stroke();
      if (e.header > 0) {
        ctx.fillStyle = rgba(shade(base, -0.35), 0.85);
        roundRectPath(ctx, x, y, w, e.header, 4);
        ctx.fill();
      }
      if (w >= 58 && e.header >= 14) {
        ctx.save();
        roundRectPath(ctx, x, y, w, h, 4);
        ctx.clip();
        ctx.font = '700 11px ' + FONT;
        ctx.textBaseline = 'middle';
        ctx.fillStyle = 'rgba(255,255,255,0.92)';
        let nameMax = w - 12;
        const sizeTxt = formatBytes(node.size);
        let showSize = false;
        if (w >= 150) { showSize = true; nameMax = w - 18 - ctx.measureText(sizeTxt).width; }
        ctx.fillText(ellipsis(ctx, node.name, Math.max(10, nameMax)), x + 6, y + e.header / 2 + 0.5);
        if (showSize) {
          ctx.font = '600 10.5px ' + FONT;
          ctx.fillStyle = 'rgba(255,255,255,0.62)';
          ctx.textAlign = 'right';
          ctx.fillText(sizeTxt, x + w - 6, y + e.header / 2 + 0.5);
        }
        ctx.restore();
      }
    } else {
      let fill = base;
      if (e.isOther) fill = '#2a3746';
      else if (isDir) fill = shade(base, -0.18);
      if (isDir || e.isOther) {
        ctx.fillStyle = fill;
      } else {
        const g = ctx.createLinearGradient(0, y, 0, y + Math.max(h, 6));
        g.addColorStop(0, shade(fill, 0.10));
        g.addColorStop(1, shade(fill, -0.10));
        ctx.fillStyle = g;
      }
      roundRectPath(ctx, x, y, w, h, Math.min(3, w / 4, h / 4));
      ctx.fill();
      if (!isDir && !e.isOther) {
        ctx.strokeStyle = 'rgba(0,0,0,0.25)';
        ctx.lineWidth = 0.6;
        ctx.stroke();
      }
      if (glow) {
        ctx.strokeStyle = 'rgba(255,255,255,0.85)';
        ctx.lineWidth = 1.5;
        ctx.stroke();
      }
      if (!e.isOther) {
        if (w >= 44 && h >= 17) {
          ctx.save();
          roundRectPath(ctx, x, y, w, h, 3);
          ctx.clip();
          const padX = 5;
          const cx = x + padX, cy = y + 11.5;
          const showSize = h >= 32 && w >= 56;
          ctx.textBaseline = 'middle';
          ctx.font = '600 11px ' + FONT;
          const nm = ellipsis(ctx, node.name, w - padX * 2);
          ctx.fillStyle = 'rgba(0,0,0,0.45)';
          ctx.fillText(nm, cx + 0.5, cy + 0.5);
          ctx.fillStyle = 'rgba(255,255,255,0.94)';
          ctx.fillText(nm, cx, cy);
          if (showSize) {
            ctx.font = '600 10.5px ' + FONT;
            ctx.fillStyle = 'rgba(0,0,0,0.4)';
            ctx.fillText(formatBytes(node.size), cx + 0.5, cy + 14.5);
            ctx.fillStyle = 'rgba(255,255,255,0.70)';
            ctx.fillText(formatBytes(node.size), cx, cy + 14);
          }
          ctx.restore();
        }
      } else if (w >= 52 && h >= 20) {
        ctx.save();
        roundRectPath(ctx, x, y, w, h, 3);
        ctx.clip();
        ctx.font = '600 11px ' + FONT;
        ctx.textBaseline = 'middle';
        ctx.fillStyle = 'rgba(255,255,255,0.62)';
        ctx.fillText(ellipsis(ctx, node.name, w - 10), x + 5, y + 12);
        if (h >= 32) {
          ctx.fillStyle = 'rgba(255,255,255,0.42)';
          ctx.font = '600 10.5px ' + FONT;
          ctx.fillText(formatBytes(node.size), x + 5, y + 25);
        }
        ctx.restore();
      }
    }
    ctx.restore();
  }

  // 선택/호버 테두리
  const drawFocus = (key, color, lw) => {
    const e = layout.byKey.get(key);
    if (!e) return;
    ctx.save();
    ctx.strokeStyle = color;
    ctx.lineWidth = lw;
    roundRectPath(ctx, e.x + 0.75, e.y + 0.75, e.w - 1.5, e.h - 1.5, 3);
    ctx.stroke();
    ctx.restore();
  };
  if (hover && hover !== selected) drawFocus(hover, 'rgba(255,255,255,0.9)', 1.6);
  if (selected) drawFocus(selected, '#4cc2ff', 2.5);
}
