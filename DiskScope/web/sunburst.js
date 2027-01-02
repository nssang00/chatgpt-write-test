/* sunburst.js — DaisyDisk 스타일 Sunburst(방사형) 캔버스 뷰
 *  - 가운데 원: 현재 루트(확대 노드) 이름/크기. 호버 중에는 호버한 섹터 정보를 중심에 표시.
 *  - 링 1~3: 슬라이스의 자식 → 손자 → 증손자. 각도 = 부모 대비 크기 비율.
 *  - 클릭 = 선택, 더블클릭 = 해당 폴더로 확대, 가운데 원 클릭 = 상위 폴더로.
 */
(function () {
  'use strict';
  const DS = window.DS;

  function ellipsis(ctx, text, maxW) {
    if (ctx.measureText(text).width <= maxW) return text;
    let lo = 0, hi = text.length;
    while (lo < hi) {
      const mid = (lo + hi + 1) >> 1;
      if (ctx.measureText(text.slice(0, mid) + '…').width <= maxW) lo = mid; else hi = mid - 1;
    }
    return lo <= 0 ? '' : text.slice(0, lo) + '…';
  }

  class SunburstView {
    constructor(canvas, callbacks) {
      this.canvas = canvas;
      this.ctx = canvas.getContext('2d');
      this.cb = callbacks || {};
      this.root = null;
      this.sectors = [];
      this.byKey = new Map();
      this.center = { x: 0, y: 0, r0: 60 };
      this.hoverKey = null;
      this.selectedKey = null;
      this.anim = null;
      this._related = null;
      this.w = 0; this.h = 0; this.dpr = 1;
      this._raf = 0;
      this.enabled = true;
      this.highlightExt = null;
      this._bindEvents();
    }

    setEnabled(on) {
      this.enabled = !!on;
      if (this.enabled) this.redraw();
    }

    setHighlightExt(ext) {
      this.highlightExt = ext || null;
      this.redraw();
    }

    _bindEvents() {
      const c = this.canvas;
      c.addEventListener('pointermove', (ev) => {
        if (!this.enabled || !this.root || (this.anim && !this.anim.done)) return;
        const p = this._pos(ev);
        const hit = this._hitTest(p.x, p.y);
        const k = hit && hit.sector ? hit.sector.key : null;
        if (k !== this.hoverKey) {
          this.hoverKey = k;
          this._computeRelated();
          this.redraw();
        }
        if (this.cb.onHover) {
          if (hit && hit.sector) this.cb.onHover(hit.sector.node, hit.sector, ev.clientX, ev.clientY);
          else this.cb.onHover(null, null, ev.clientX, ev.clientY);
        }
        c.style.cursor = hit ? 'pointer' : 'default';
      });
      c.addEventListener('pointerleave', () => {
        if (!this.enabled) return;
        if (this.hoverKey !== null) { this.hoverKey = null; this._related = null; this.redraw(); }
        if (this.cb.onHover) this.cb.onHover(null);
      });
      c.addEventListener('click', (ev) => {
        if (!this.enabled || !this.root) return;
        const p = this._pos(ev);
        const hit = this._hitTest(p.x, p.y);
        if (!hit) { if (this.cb.onClick) this.cb.onClick(null, null); return; }
        if (hit.center) { if (this.cb.onCenterClick) this.cb.onCenterClick(); return; }
        if (this.cb.onClick) this.cb.onClick(hit.sector.node, hit.sector);
      });
      c.addEventListener('dblclick', (ev) => {
        if (!this.enabled || !this.root) return;
        const p = this._pos(ev);
        const hit = this._hitTest(p.x, p.y);
        if (!hit) return;
        if (hit.center) { if (this.cb.onCenterClick) this.cb.onCenterClick(); return; }
        if (this.cb.onDblClick) this.cb.onDblClick(hit.sector.node, hit.sector);
      });
    }

    _pos(ev) {
      const r = this.canvas.getBoundingClientRect();
      return { x: ev.clientX - r.left, y: ev.clientY - r.top };
    }

    resize() {
      const wrap = this.canvas.parentElement;
      const w = Math.max(10, wrap.clientWidth), h = Math.max(10, wrap.clientHeight);
      const dpr = Math.min(window.devicePixelRatio || 1, 2.5);
      if (w === this.w && h === this.h && dpr === this.dpr) return;
      this.w = w; this.h = h; this.dpr = dpr;
      this.canvas.width = Math.round(w * dpr);
      this.canvas.height = Math.round(h * dpr);
      if (this.root) { this._rebuild(); this.anim = null; this.redraw(); }
    }

    setData(root) {
      if (!this.enabled) { this.root = root || null; return; }
      this.root = root || null;
      this.hoverKey = null;
      this._related = null;
      if (!root) { this.sectors = []; this.byKey = new Map(); this.redraw(); return; }
      this._rebuild();
      this.anim = { start: performance.now(), dur: 380, done: false };
      this._loop();
    }

    setSelected(key) {
      this.selectedKey = key || null;
      this.redraw();
    }

    _depthOf(node, cap) {
      if (!node.children || !node.children.length) return 0;
      let mx = 0;
      for (const c of node.children) mx = Math.max(mx, this._depthOf(c, cap));
      return Math.min(cap, mx + 1);
    }

    _rebuild() {
      const W = this.w || 1, H = this.h || 1;
      const cx = W / 2, cy = H / 2;
      const maxR = Math.max(70, Math.min(W, H) / 2 - 30);
      const depthMax = Math.max(1, Math.min(3, this._depthOf(this.root, 3)));
      const r0 = Math.min(maxR - 26, Math.max(58, maxR * 0.27));
      const ringT = (maxR - r0) / depthMax;
      this.center = { x: cx, y: cy, r0: r0 };
      const sectors = [];
      const byKey = new Map();
      let seq = 0;

      const addChildren = (parent, a0, a1, depth, parentKey) => {
        if (depth > depthMax) return;
        const kids = (parent.children || []).filter(function (k) { return k.size > 0; });
        if (!kids.length) return;
        let total = 0;
        for (const k of kids) total += k.size;
        if (total <= 0) return;
        let a = a0;
        for (const k of kids) {
          const span = (a1 - a0) * (k.size / total);
          const b = a + span;
          if (span > 0.0004) {
            const key = k.other ? ('o:' + parentKey + ':' + seq++) : ('n' + k.i);
            const sec = {
              key: key, node: k, depth: depth, a0: a, a1: b,
              r0: r0 + (depth - 1) * ringT, r1: r0 + depth * ringT, parentKey: parentKey
            };
            sectors.push(sec);
            byKey.set(key, sec);
            if (!k.other && k.dir && k.children && k.children.length) {
              addChildren(k, a, b, depth + 1, key);
            }
          }
          a = b;
        }
      };
      const rootKey = 'n' + this.root.i;
      addChildren(this.root, -Math.PI / 2, Math.PI * 1.5, 1, rootKey);
      this.sectors = sectors;
      this.byKey = byKey;
      if (this.selectedKey && !byKey.has(this.selectedKey)) this.selectedKey = null;
    }

    _hitTest(x, y) {
      const c = this.center;
      const dx = x - c.x, dy = y - c.y;
      const r = Math.sqrt(dx * dx + dy * dy);
      if (r <= c.r0) return { center: true };
      if (!this.sectors.length) return null;
      let ang = Math.atan2(dy, dx);
      if (ang < -Math.PI / 2) ang += Math.PI * 2;
      for (let i = this.sectors.length - 1; i >= 0; i--) {
        const s = this.sectors[i];
        if (r >= s.r0 + 1 && r <= s.r1 - 1 && ang >= s.a0 && ang <= s.a1) return { sector: s };
      }
      return null;
    }

    _isAncestor(key, childKey) {
      let s = this.byKey.get(childKey);
      let guard = 0;
      while (s && guard++ < 8) {
        if (s.parentKey === key) return true;
        s = this.byKey.get(s.parentKey);
      }
      return false;
    }

    _computeRelated() {
      const k = this.hoverKey;
      if (!k) { this._related = null; return; }
      const rel = new Set([k]);
      let s = this.byKey.get(k);
      while (s) { rel.add(s.parentKey); s = this.byKey.get(s.parentKey); }
      for (const sec of this.sectors) {
        if (rel.has(sec.key)) continue;
        if (this._isAncestor(k, sec.key)) rel.add(sec.key);
      }
      this._related = rel;
    }

    redraw() {
      this._lastTs = 0;
      this._loop();
    }

    _loop() {
      if (this._raf) return;
      const tick = (ts) => {
        this._raf = 0;
        this._render(ts || performance.now());
        if (this.anim && !this.anim.done) this._raf = requestAnimationFrame(tick);
      };
      this._raf = requestAnimationFrame(tick);
    }

    _render(ts) {
      const ctx = this.ctx, W = this.w, H = this.h;
      if (!this.enabled || !W || !H) return;
      ctx.setTransform(this.dpr, 0, 0, this.dpr, 0, 0);
      ctx.clearRect(0, 0, W, H);
      if (!this.root) return;

      let ease = 1, rot = 0;
      const a = this.anim;
      if (a) {
        const t = Math.max(0, Math.min(1, (ts - a.start) / a.dur));
        ease = 1 - Math.pow(1 - t, 3);
        rot = (1 - ease) * -0.42;
        if (t >= 1) a.done = true;
      }
      const animating = a && !a.done;

      const c = this.center;
      const scale = 0.9 + 0.1 * ease;

      // ---- 섹터 ----
      ctx.save();
      ctx.translate(c.x, c.y);
      ctx.rotate(rot);
      ctx.scale(scale, scale);
      ctx.translate(-c.x, -c.y);

      const hover = animating ? null : this.hoverKey;
      const rel = this._related;

      for (const s of this.sectors) {
        const span = s.a1 - s.a0;
        const aPad = Math.min(span * 0.12, 0.006);
        const aa0 = s.a0 + aPad, aa1 = s.a1 - aPad;
        const rr0 = s.r0 + 1, rr1 = s.r1 - 1;
        if (aa1 <= aa0 || rr1 <= rr0) continue;
        const base = DS.colorForNode(s.node);
        const shade = s.depth === 1 ? 0.04 : s.depth === 2 ? -0.06 : -0.16;
        let fill = DS.shade(base, shade);
        let alpha = 1;
        const hlExt = this.highlightExt;
        if (hlExt) {
          const match = !s.node.dir && s.node.ext === hlExt;
          if (match) { fill = DS.shade(fill, 0.16); alpha = 1; } else alpha = 0.22;
        }
        if (rel && !rel.has(s.key)) alpha *= 0.26;
        if (s.key === hover) { fill = DS.shade(fill, 0.18); alpha = 1; }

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

        if (s.key === this.selectedKey) {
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

      // ---- 섹터 라벨 (넓은 1링 섹터만, 가로쓰기로 또렷하게) ----
      if (!animating) {
        for (const s of this.sectors) {
          if (s.depth !== 1) continue;
          const span = s.a1 - s.a0;
          const rm = (s.r0 + s.r1) / 2;
          const arcLen = span * rm;
          const thick = s.r1 - s.r0;
          if (span < 0.22 || arcLen < 64) continue;
          if (rel && !rel.has(s.key)) continue;
          const mid = (s.a0 + s.a1) / 2;
          const px = c.x + Math.cos(mid) * rm, py = c.y + Math.sin(mid) * rm;
          const maxW = Math.min(arcLen - 10, 132);
          if (maxW < 30) continue;
          ctx.save();
          ctx.textAlign = 'center';
          ctx.textBaseline = 'middle';
          ctx.font = '700 12px "Segoe UI", "Malgun Gothic", "Noto Sans KR", sans-serif';
          const nm = ellipsis(ctx, s.node.name, maxW);
          ctx.fillStyle = 'rgba(0,0,0,0.5)';
          ctx.fillText(nm, px + 0.5, py + 0.5);
          ctx.fillStyle = 'rgba(255,255,255,0.95)';
          ctx.fillText(nm, px, py);
          if (thick >= 30 && span >= 0.34) {
            ctx.font = '600 10.5px "Segoe UI", "Malgun Gothic", "Noto Sans KR", sans-serif';
            ctx.fillStyle = 'rgba(0,0,0,0.42)';
            ctx.fillText(DS.formatBytes(s.node.size), px + 0.5, py + 14.5);
            ctx.fillStyle = 'rgba(255,255,255,0.70)';
            ctx.fillText(DS.formatBytes(s.node.size), px, py + 14);
          }
          ctx.restore();
        }
      }
      ctx.restore();

      // ---- 중심 원 ----
      let title = this.root.name, sizeTxt = DS.formatBytes(this.root.size);
      let sub = this.root.files != null ? ('파일 ' + DS.formatCount(this.root.files) + '개') : '';
      if (hover && this.byKey.get(hover)) {
        const hs = this.byKey.get(hover);
        title = hs.node.name;
        sizeTxt = DS.formatBytes(hs.node.size);
        const pct = this.root.size > 0 ? (hs.node.size / this.root.size * 100) : 0;
        sub = '전체의 ' + (pct >= 10 ? pct.toFixed(0) : pct.toFixed(1)) + '%';
      }
      ctx.save();
      ctx.globalAlpha = Math.min(1, ease * 1.4);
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
      ctx.font = '700 14px "Segoe UI", "Malgun Gothic", "Noto Sans KR", sans-serif';
      ctx.fillStyle = 'rgba(232,238,245,0.95)';
      ctx.fillText(ellipsis(ctx, title, maxW), c.x, c.y - c.r0 * 0.36);
      ctx.font = '800 ' + Math.max(16, Math.min(24, c.r0 * 0.28)) + 'px "Segoe UI", "Malgun Gothic", "Noto Sans KR", sans-serif';
      ctx.fillStyle = hover ? '#c9eedd' : '#4cc2ff';
      ctx.fillText(ellipsis(ctx, sizeTxt, maxW), c.x, c.y + c.r0 * 0.02);
      ctx.font = '600 11px "Segoe UI", "Malgun Gothic", "Noto Sans KR", sans-serif';
      ctx.fillStyle = 'rgba(138,151,166,0.95)';
      ctx.fillText(ellipsis(ctx, sub, maxW), c.x, c.y + c.r0 * 0.40);
      ctx.restore();
    }
  }

  window.SunburstView = SunburstView;
})();
