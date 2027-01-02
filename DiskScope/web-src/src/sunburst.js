/* sunburst.js — DaisyDisk 스타일 Sunburst: d3-hierarchy partition() 으로 각도/링 배치, Canvas 2D 로 고속 드로잉 */
import { hierarchy, partition } from 'd3-hierarchy';
import { colorForNode, shade, formatBytes, formatCount } from './format.js';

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
  // 잎 크기 합으로 내부 노드 value 산출 → 자식 섹터가 부모 각도를 정확히 채운다
  root.sum((d) => (d.children && d.children.length ? 0 : Math.max(0, d.size || 0)));

  // 노드별 안정 키 (목록/바구니의 key 와 동일한 'n<id>' — 기타 묶음은 'o:...')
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
  // 후손 섹터 포함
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
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.clearRect(0, 0, W, H);
  if (!layout) return;

  const { center: c, sectors } = layout;
  const hover = opts.hoverKey || null;
  const selected = opts.selectedKey || null;
  const hlExt = opts.highlightExt || null;
  const rel = hover ? relatedSunburstKeys(layout, hover) : null;

  // ---- 섹터 ----
  for (const s of sectors) {
    const span = s.a1 - s.a0;
    const aPad = Math.min(span * 0.12, 0.006);
    const aa0 = s.a0 + aPad, aa1 = s.a1 - aPad;
    const rr0 = s.r0 + 1, rr1 = s.r1 - 1;
    if (aa1 <= aa0 || rr1 <= rr0) continue;
    const base = colorForNode(s.node);
    const sh = s.depth === 1 ? 0.04 : s.depth === 2 ? -0.06 : -0.16;
    let fill = shade(base, sh);
    let alpha = 1;
    if (hlExt) {
      const match = !s.node.dir && s.node.ext === hlExt;
      if (match) { fill = shade(fill, 0.16); alpha = 1; } else alpha = 0.22;
    }
    if (rel && !rel.has(s.key)) alpha *= 0.26;
    if (s.key === hover) { fill = shade(fill, 0.18); alpha = 1; }

    ctx.globalAlpha = alpha;
    ctx.beginPath();
    ctx.arc(c.x, c.y, rr1, aa0, aa1, false);
    ctx.arc(c.x, c.y, rr0, aa1, aa0, true);
    ctx.closePath();
    ctx.fillStyle = fill;
    ctx.fill();
    ctx.strokeStyle = 'rgba(8,12,17,0.75)';
    ctx.lineWidth = 1;
    ctx.stroke();

    if (s.key === selected) {
      ctx.globalAlpha = 1;
      ctx.strokeStyle = '#4cc2ff';
      ctx.lineWidth = 2.4;
      ctx.stroke();
    } else if (s.key === hover) {
      ctx.globalAlpha = 1;
      ctx.strokeStyle = 'rgba(255,255,255,0.9)';
      ctx.lineWidth = 1.6;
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
    ctx.font = '700 12.5px ' + FONT;
    const nm = ellipsis(ctx, s.node.name, maxW);
    ctx.fillStyle = 'rgba(0,0,0,0.5)';
    ctx.fillText(nm, px + 0.5, py + 0.5);
    ctx.fillStyle = 'rgba(255,255,255,0.96)';
    ctx.fillText(nm, px, py);
    if (thick >= 30 && span >= 0.34) {
      ctx.font = '600 11px ' + FONT;
      ctx.fillStyle = 'rgba(0,0,0,0.42)';
      ctx.fillText(formatBytes(s.node.size), px + 0.5, py + 15);
      ctx.fillStyle = 'rgba(255,255,255,0.72)';
      ctx.fillText(formatBytes(s.node.size), px, py + 14.5);
    }
    ctx.restore();
  }

  // ---- 중심 원 ----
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
  const g = ctx.createRadialGradient(c.x, c.y - c.r0 * 0.25, c.r0 * 0.1, c.x, c.y, c.r0);
  g.addColorStop(0, '#1d2a3a');
  g.addColorStop(1, '#0d141d');
  ctx.beginPath();
  ctx.arc(c.x, c.y, c.r0 - 2, 0, Math.PI * 2);
  ctx.fillStyle = g;
  ctx.fill();
  ctx.strokeStyle = 'rgba(255,255,255,0.16)';
  ctx.lineWidth = 1.5;
  ctx.stroke();
  ctx.beginPath();
  ctx.arc(c.x, c.y, c.r0 - 2, 0, Math.PI * 2);
  ctx.clip();
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  const maxW = c.r0 * 1.62;
  ctx.font = '700 14px ' + FONT;
  ctx.fillStyle = 'rgba(232,238,245,0.95)';
  ctx.fillText(ellipsis(ctx, title, maxW), c.x, c.y - c.r0 * 0.36);
  ctx.font = '800 ' + Math.max(16, Math.min(24, c.r0 * 0.28)) + 'px ' + FONT;
  ctx.fillStyle = hs ? '#c9eedd' : '#4cc2ff';
  ctx.fillText(ellipsis(ctx, sizeTxt, maxW), c.x, c.y + c.r0 * 0.02);
  ctx.font = '600 11px ' + FONT;
  ctx.fillStyle = 'rgba(138,151,166,0.95)';
  ctx.fillText(ellipsis(ctx, sub, maxW), c.x, c.y + c.r0 * 0.40);
  ctx.restore();
}
