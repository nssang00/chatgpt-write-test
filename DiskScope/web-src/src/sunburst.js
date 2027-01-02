/* sunburst.js — DaisyDisk 스타일 Sunburst: d3-hierarchy partition() 각도/링 배치 + 차분한 Canvas 2D 드로잉 */
import { hierarchy, partition } from 'd3-hierarchy';
import { colorForNode, formatBytes, formatCount, getPalette, shade } from './format.js';

const TAU = Math.PI * 2;
const START = -Math.PI / 2;
const FONT = '"Segoe UI", "Malgun Gothic", "Noto Sans KR", sans-serif';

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

/** 슬라이스 트리 → d3-hierarchy partition 레이아웃 (각도 x0/x1, 링 depth) */
export function buildSunburstLayout(slice, width, height) {
  if (!slice || !slice.children || !slice.children.length || !(slice.size > 0)) return null;
  const W = Math.max(10, width), H = Math.max(10, height);
  const cx = W / 2, cy = H / 2;
  const maxR = Math.max(70, Math.min(W, H) / 2 - 26);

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

  const depthMax = Math.max(1, Math.min(3, root.height));
  partition().size([TAU, 1])(root);

  const r0 = Math.min(maxR - 26, Math.max(58, maxR * 0.27));
  const ringT = (maxR - r0) / depthMax;
  const sectors = [];
  const byDepth = new Map();
  const byKey = new Map();

  root.each((n) => {
    if (n === root) return;
    const depth = n.depth;
    if (depth > depthMax) return;
    const span = n.x1 - n.x0;
    if (!(span > 0.0004)) return;
    const key = keyOf.get(n);
    const parentKey = keyOf.get(n.parent);
    const sec = {
      key,
      node: n.data,
      depth,
      a0: START + n.x0,
      a1: START + n.x1,
      r0: r0 + (depth - 1) * ringT,
      r1: r0 + depth * ringT,
      parentKey,
    };
    sectors.push(sec);
    byKey.set(key, sec);
    if (!byDepth.has(depth)) byDepth.set(depth, []);
    byDepth.get(depth).push(sec);
  });

  return {
    root,
    slice,
    center: { x: cx, y: cy, r0 },
    maxR,
    ringT,
    depthMax,
    sectors,
    byDepth,
    byKey,
    rootKey: keyOf.get(root),
  };
}

export function hitTestSunburst(layout, x, y) {
  if (!layout) return null;
  const c = layout.center;
  const dx = x - c.x, dy = y - c.y;
  const r = Math.sqrt(dx * dx + dy * dy);
  if (r <= c.r0) return { center: true };
  const depth = Math.floor((r - c.r0) / layout.ringT) + 1;
  if (depth < 1 || depth > layout.depthMax) return null;
  let ang = Math.atan2(dy, dx);
  if (ang < START) ang += TAU;
  const list = layout.byDepth.get(depth) || [];
  for (let i = 0; i < list.length; i++) {
    const s = list[i];
    if (ang >= s.a0 && ang <= s.a1) return { sector: s };
  }
  return null;
}

export function relatedSunburstKeys(layout, key) {
  if (!layout || !key || !layout.byKey.has(key)) return null;
  const rel = new Set([key]);
  let s = layout.byKey.get(key);
  while (s && s.parentKey && layout.byKey.has(s.parentKey)) {
    rel.add(s.parentKey);
    s = layout.byKey.get(s.parentKey);
  }
  for (const sec of layout.sectors) {
    let p = sec.parentKey, guard = 0;
    while (p && guard++ < 6) {
      if (p === key) { rel.add(sec.key); break; }
      if (p === layout.rootKey) break;
      const ps = layout.byKey.get(p);
      p = ps ? ps.parentKey : null;
    }
  }
  return rel;
}

export function drawSunburst(ctx, layout, opts) {
  const W = opts.width || 0, H = opts.height || 0, dpr = opts.dpr || 1;
  const theme = opts.theme === 'dark' ? 'dark' : 'light';
  const p = getPalette(theme);
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.clearRect(0, 0, W, H);
  if (!layout) return;

  const { center: c, sectors } = layout;
  const hover = opts.hoverKey || null;
  const selected = opts.selectedKey || null;
  const hlExt = opts.highlightExt || null;
  const rel = hover ? relatedSunburstKeys(layout, hover) : null;
  const depthAdj = theme === 'dark' ? [0, 0.03, -0.05, -0.13] : [0, 0.04, -0.02, -0.07];

  // ---- 섹터 (플랫 저채도) ----
  for (const s of sectors) {
    const span = s.a1 - s.a0;
    const aPad = Math.min(span * 0.08, 0.005);
    const aa0 = s.a0 + aPad, aa1 = s.a1 - aPad;
    const rr0 = s.r0 + 1, rr1 = s.r1 - 1;
    if (aa1 <= aa0 || rr1 <= rr0) continue;
    const base = colorForNode(s.node, theme);
    let fill = shade(base, depthAdj[Math.min(3, s.depth)] || 0);
    let alpha = 1;
    if (hlExt) {
      const match = !s.node.dir && s.node.ext === hlExt;
      if (match) { fill = shade(fill, theme === 'dark' ? 0.14 : -0.10); alpha = 1; } else alpha = 0.25;
    }
    if (rel && !rel.has(s.key)) alpha *= 0.30;
    if (s.key === hover) { fill = shade(fill, theme === 'dark' ? 0.14 : -0.10); alpha = 1; }

    ctx.globalAlpha = alpha;
    ctx.beginPath();
    ctx.arc(c.x, c.y, rr1, aa0, aa1, false);
    ctx.arc(c.x, c.y, rr0, aa1, aa0, true);
    ctx.closePath();
    ctx.fillStyle = fill;
    ctx.fill();
    ctx.strokeStyle = p.sectorStroke;
    ctx.lineWidth = 1;
    ctx.stroke();

    if (s.key === selected) {
      ctx.globalAlpha = 1;
      ctx.strokeStyle = p.accent;
      ctx.lineWidth = 2;
      ctx.stroke();
    } else if (s.key === hover) {
      ctx.globalAlpha = 1;
      ctx.strokeStyle = p.hoverStroke;
      ctx.lineWidth = 1.3;
      ctx.stroke();
    }
  }
  ctx.globalAlpha = 1;

  // ---- 1링 섹터 라벨 ----
  for (const s of sectors) {
    if (s.depth !== 1) continue;
    const span = s.a1 - s.a0;
    const rm = (s.r0 + s.r1) / 2;
    const arcLen = span * rm;
    const thick = s.r1 - s.r0;
    if (span < 0.22 || arcLen < 64) continue;
    if (rel && !rel.has(s.key)) continue;
    const mid = (s.a0 + s.a1) / 2;
    const px = c.x + Math.cos(mid) * rm, py = c.y + Math.sin(mid) * rm;
    const maxW = Math.min(arcLen - 10, 138);
    if (maxW < 30) continue;
    ctx.save();
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    ctx.font = '600 12px ' + FONT;
    ctx.fillStyle = p.text;
    ctx.fillText(ellipsis(ctx, s.node.name, maxW), px, py);
    if (thick >= 30 && span >= 0.34) {
      ctx.font = '400 10.5px ' + FONT;
      ctx.fillStyle = p.textSub;
      ctx.fillText(formatBytes(s.node.size), px, py + 14.5);
    }
    ctx.restore();
  }

  // ---- 중심 원 (플랫 서피스) ----
  const root = opts.slice || layout.slice;
  const hs = hover ? layout.byKey.get(hover) : null;
  let title = root.name || '';
  let sizeTxt = formatBytes(root.size);
  let sub = root.files != null ? '파일 ' + formatCount(root.files) + '개' : '';
  if (hs) {
    title = hs.node.name;
    sizeTxt = formatBytes(hs.node.size);
    const pct = root.size > 0 ? (hs.node.size / root.size * 100) : 0;
    sub = '전체의 ' + (pct >= 10 ? pct.toFixed(0) : pct.toFixed(1)) + '%';
  }
  ctx.save();
  ctx.beginPath();
  ctx.arc(c.x, c.y, c.r0 - 2, 0, Math.PI * 2);
  ctx.fillStyle = p.centerBg;
  ctx.fill();
  ctx.strokeStyle = p.centerBorder;
  ctx.lineWidth = 1.5;
  ctx.stroke();
  ctx.beginPath();
  ctx.arc(c.x, c.y, c.r0 - 2, 0, Math.PI * 2);
  ctx.clip();
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  const maxW = c.r0 * 1.62;
  ctx.font = '600 14px ' + FONT;
  ctx.fillStyle = p.centerTitle;
  ctx.fillText(ellipsis(ctx, title, maxW), c.x, c.y - c.r0 * 0.36);
  ctx.font = '700 ' + Math.max(16, Math.min(24, c.r0 * 0.28)) + 'px ' + FONT;
  ctx.fillStyle = p.centerValue;
  ctx.fillText(ellipsis(ctx, sizeTxt, maxW), c.x, c.y + c.r0 * 0.02);
  ctx.font = '400 11px ' + FONT;
  ctx.fillStyle = p.centerSub;
  ctx.fillText(ellipsis(ctx, sub, maxW), c.x, c.y + c.r0 * 0.40);
  ctx.restore();
}
