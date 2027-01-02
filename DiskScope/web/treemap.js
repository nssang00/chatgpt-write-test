/* treemap.js — 공용 팔레트/포맷 유틸(DS 네임스페이스) + Squarified Treemap 캔버스 뷰
 *
 * window.DS      : 카테고리 상수, 크기/숫자 포맷, 색상 팔레트, squarify 레이아웃 (sunburst.js/app.js 공용)
 * window.TreemapView : High-DPI 캔버스 트리맵. layout→draw 완전 분리, 줌인 시 이전 타일→새 타일로
 *                      사각형을 모프(보간)하는 애니메이션, 호버/선택/확장자 하이라이트 지원.
 */
(function () {
  'use strict';
  const DS = (window.DS = window.DS || {});

  // ---- 카테고리 비트 (core/flat_tree.hpp NodeCategory 와 동일) ----
  DS.CAT = {
    INSTALLER: 1, TEMP: 2, DEV: 4, APPDATA: 8, SYSTEM: 16, MEDIA: 32, ARCHIVE: 64,
    DISKIMAGE: 128, DOCUMENT: 256, DEVB: 512, ORPHAN: 1024
  };
  DS.GB = 1024 * 1024 * 1024;
  DS.MB = 1024 * 1024;
  DS.KB = 1024;

  DS.formatBytes = function (n) {
    n = Number(n) || 0;
    if (n < 1024) return Math.round(n) + ' B';
    const units = ['KB', 'MB', 'GB', 'TB', 'PB'];
    let v = n / 1024, i = 0;
    while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
    const digits = v >= 100 ? 0 : v >= 10 ? 1 : 2;
    return v.toFixed(digits) + ' ' + units[i];
  };
  DS.formatCount = function (n) { return (Number(n) || 0).toLocaleString('en-US'); };
  DS.formatSeconds = function (ms) {
    const s = (Number(ms) || 0) / 1000;
    return (s >= 100 ? s.toFixed(0) : s.toFixed(2)) + '초';
  };
  DS.escapeHtml = function (s) {
    return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  };

  // ---- 색상 ----
  const PAL = {
    INSTALLER: '#3fa9f5',
    DISKIMAGE: '#6c7ff2',
    MEDIA: '#e0609f',
    ARCHIVE: '#e8a43a',
    DOCUMENT: '#4fc47a',
    TEMP: '#f08046',
    DEV: '#22bfae',
    DEVB: '#8e9cb0',
    SYSTEM: '#6b7c92',
    APPDATA: '#8b7cf6',
    ORPHAN: '#ef5b6e',
    OTHER: '#5a7da6',
    DIR: '#3f5a7c'
  };
  DS.PAL = PAL;
  // 분류 비트가 없는 일반 폴더는 이름 해시로 은은하게 다른 슬레이트 톤을 준다
  const DIR_NEUTRALS = ['#3d5878', '#44628a', '#3c5f76', '#4f5d86', '#3f6070', '#49597e', '#44607c'];

  function hexToRgb(hex) {
    hex = hex.replace('#', '');
    if (hex.length === 3) hex = hex[0] + hex[0] + hex[1] + hex[1] + hex[2] + hex[2];
    const v = parseInt(hex, 16);
    return [(v >> 16) & 255, (v >> 8) & 255, v & 255];
  }
  DS.hexToRgb = hexToRgb;
  DS.rgbToHex = function (r, g, b) {
    const c = (x) => Math.max(0, Math.min(255, Math.round(x))).toString(16).padStart(2, '0');
    return '#' + c(r) + c(g) + c(b);
  };
  DS.rgba = function (hex, a) {
    const [r, g, b] = hexToRgb(hex);
    return 'rgba(' + r + ',' + g + ',' + b + ',' + a + ')';
  };
  // amt > 0: 흰색 쪽으로, amt < 0: 검은색 쪽으로 (-1..1)
  DS.shade = function (hex, amt) {
    const [r, g, b] = hexToRgb(hex);
    const t = amt > 0 ? 255 : 0, p = Math.abs(amt);
    return DS.rgbToHex(r + (t - r) * p, g + (t - g) * p, b + (t - b) * p);
  };
  DS.mix = function (a, b, t) {
    const A = hexToRgb(a), B = hexToRgb(b);
    return DS.rgbToHex(A[0] + (B[0] - A[0]) * t, A[1] + (B[1] - A[1]) * t, A[2] + (B[2] - A[2]) * t);
  };
  function hashStr(s) {
    let h = 2166136261;
    for (let i = 0; i < s.length; i++) { h ^= s.charCodeAt(i); h = Math.imul(h, 16777619); }
    return h >>> 0;
  }
  DS.hashStr = hashStr;

  // 파일: 타입 성격이 강한 비트를 우선. 폴더: 대표 카테고리 또는 중립.
  DS.fileBaseColor = function (cat) {
    if (cat & DS.CAT.ORPHAN) return PAL.ORPHAN;
    if (cat & DS.CAT.DEV) return PAL.DEV;
    if (cat & DS.CAT.MEDIA) return PAL.MEDIA;
    if (cat & DS.CAT.ARCHIVE) return PAL.ARCHIVE;
    if (cat & DS.CAT.DOCUMENT) return PAL.DOCUMENT;
    if (cat & DS.CAT.INSTALLER) return PAL.INSTALLER;
    if (cat & DS.CAT.DISKIMAGE) return PAL.DISKIMAGE;
    if (cat & DS.CAT.DEVB) return PAL.DEVB;
    if (cat & DS.CAT.TEMP) return PAL.TEMP;
    if (cat & DS.CAT.SYSTEM) return PAL.SYSTEM;
    if (cat & DS.CAT.APPDATA) return PAL.APPDATA;
    return PAL.OTHER;
  };
  DS.extColor = function (ext, cat) {
    const base = DS.fileBaseColor(cat | 0);
    if (!ext) return base;
    const h = hashStr(ext);
    const amt = ((h % 1000) / 1000 - 0.5) * 0.26;  // ±13% 밝기 변화로 확장자별 구분
    return DS.shade(base, amt);
  };
  DS.colorForNode = function (node) {
    if (!node) return PAL.OTHER;
    if (node.other) return '#33414f';
    const cat = node.cat | 0;
    if (node.dir) {
      if (cat & DS.CAT.ORPHAN) return PAL.ORPHAN;
      if (cat & DS.CAT.DEV) return PAL.DEV;
      if (cat & DS.CAT.TEMP) return PAL.TEMP;
      if (cat & DS.CAT.SYSTEM) return PAL.SYSTEM;
      if (cat & DS.CAT.APPDATA) return PAL.APPDATA;
      return DIR_NEUTRALS[hashStr(node.name || '') % DIR_NEUTRALS.length];
    }
    return DS.extColor(node.ext, cat);
  };

  // ---- Squarified treemap 레이아웃 ----
  // items: [{size}] → [{item, rect:{x,y,w,h}}] (items 는 size 내림차순으로 소비)
  DS.squarify = function (items, x, y, w, h) {
    const result = [];
    if (!items || !items.length || w <= 0 || h <= 0) return result;
    const sorted = items.slice().sort(function (a, b) { return b.size - a.size; });
    let total = 0;
    for (const it of sorted) total += it.size;
    if (total <= 0) return result;
    const scale = (w * h) / total;

    let rx = x, ry = y, rw = w, rh = h;
    let i = 0;
    while (i < sorted.length && rw > 0.01 && rh > 0.01) {
      const side = Math.min(rw, rh);
      const row = [];  // 영역(area) 배열
      let rowSum = 0, best = Infinity;
      while (i < sorted.length) {
        const area = sorted[i].size * scale;
        let mx = -Infinity, mn = Infinity;
        for (const a of row) { if (a > mx) mx = a; if (a < mn) mn = a; }
        if (area > mx) mx = area;
        if (area < mn) mn = area;
        const s2 = (rowSum + area) * (rowSum + area);
        const worst = Math.max((side * side * mx) / s2, s2 / (side * side * mn));
        if (row.length === 0 || worst <= best) {
          row.push(area); rowSum += area; best = worst; i++;
        } else break;
      }
      const rowStart = i - row.length;
      if (rw >= rh) {
        // 세로 기둥
        const stripW = Math.min(rw, rh > 0 ? rowSum / rh : 0);
        let cy = ry;
        for (let k = 0; k < row.length; k++) {
          const hh = k === row.length - 1 ? ry + rh - cy : row[k] / (stripW || 1);
          result.push({ item: sorted[rowStart + k], rect: { x: rx, y: cy, w: stripW, h: hh } });
          cy += hh;
        }
        rx += stripW; rw -= stripW;
      } else {
        // 가로 띠
        const stripH = Math.min(rh, rw > 0 ? rowSum / rw : 0);
        let cx = rx;
        for (let k = 0; k < row.length; k++) {
          const ww = k === row.length - 1 ? rx + rw - cx : row[k] / (stripH || 1);
          result.push({ item: sorted[rowStart + k], rect: { x: cx, y: ry, w: ww, h: stripH } });
          cx += ww;
        }
        ry += stripH; rh -= stripH;
      }
    }
    return result;
  };

  // ---- 둥근 사각형 경로 도우미 ----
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
  function ellipsis(ctx, text, maxW) {
    if (ctx.measureText(text).width <= maxW) return text;
    let lo = 0, hi = text.length;
    while (lo < hi) {
      const mid = (lo + hi + 1) >> 1;
      if (ctx.measureText(text.slice(0, mid) + '…').width <= maxW) lo = mid; else hi = mid - 1;
    }
    return lo <= 0 ? '' : text.slice(0, lo) + '…';
  }

  // =====================================================================
  // TreemapView
  // =====================================================================
  class TreemapView {
    constructor(canvas, callbacks) {
      this.canvas = canvas;
      this.ctx = canvas.getContext('2d');
      this.cb = callbacks || {};
      this.root = null;
      this.target = [];          // [{key,node,x,y,w,h,depth,parentKey,isRoot,hasNested,header}]
      this.byKey = new Map();
      this.prevByKey = new Map();
      this.hoverKey = null;
      this.selectedKey = null;
      this.highlightExt = null;
      this.anim = null;
      this.w = 0; this.h = 0; this.dpr = 1;
      this._raf = 0;
      this._lastTs = 0;
      this.enabled = true;
      this._bindEvents();
    }

    setEnabled(on) {
      this.enabled = !!on;
      if (this.enabled) this.redraw();
    }

    _bindEvents() {
      const c = this.canvas;
      c.addEventListener('pointermove', (ev) => {
        if (!this.enabled || !this.root) return;
        const p = this._pos(ev);
        const hit = this._hitTest(p.x, p.y);
        const k = hit ? hit.key : null;
        if (k !== this.hoverKey) {
          this.hoverKey = k;
          this.redraw();
        }
        if (this.cb.onHover) {
          if (hit) this.cb.onHover(hit.node, hit, ev.clientX, ev.clientY);
          else this.cb.onHover(null, null, ev.clientX, ev.clientY);
        }
        c.style.cursor = hit && hit.node.dir && !hit.node.other ? 'pointer' : 'default';
      });
      c.addEventListener('pointerleave', () => {
        if (!this.enabled) return;
        if (this.hoverKey !== null) { this.hoverKey = null; this.redraw(); }
        if (this.cb.onHover) this.cb.onHover(null);
      });
      c.addEventListener('click', (ev) => {
        if (!this.enabled || !this.root) return;
        const p = this._pos(ev);
        const hit = this._hitTest(p.x, p.y);
        if (this.cb.onClick) this.cb.onClick(hit ? hit.node : null, hit);
      });
      c.addEventListener('dblclick', (ev) => {
        if (!this.enabled || !this.root) return;
        const p = this._pos(ev);
        const hit = this._hitTest(p.x, p.y);
        if (this.cb.onDblClick) this.cb.onDblClick(hit ? hit.node : null, hit);
      });
    }

    _pos(ev) {
      const r = this.canvas.getBoundingClientRect();
      return { x: ev.clientX - r.left, y: ev.clientY - r.top };
    }

    _hitTest(x, y) {
      for (let i = this.target.length - 1; i >= 0; i--) {
        const e = this.target[i];
        if (e.isRoot) continue;
        if (x >= e.x && x <= e.x + e.w && y >= e.y && y <= e.y + e.h) return e;
      }
      return null;
    }

    resize() {
      const wrap = this.canvas.parentElement;
      const w = Math.max(10, wrap.clientWidth), h = Math.max(10, wrap.clientHeight);
      const dpr = Math.min(window.devicePixelRatio || 1, 2.5);
      if (w === this.w && h === this.h && dpr === this.dpr) return;
      this.w = w; this.h = h; this.dpr = dpr;
      this.canvas.width = Math.round(w * dpr);
      this.canvas.height = Math.round(h * dpr);
      if (this.root) {
        this._rebuildLayout();
        this.anim = null;
        this.redraw();
      }
    }

    /** 새 슬라이스 루트 설정. 이전 타일 위치에서 새 위치로 모프 애니메이션. */
    setData(root) {
      if (!this.enabled) { this.root = root || null; return; }
      const oldTarget = this.target;
      const oldMap = new Map();
      for (const e of oldTarget) oldMap.set(e.key, e);
      this.prevByKey = oldMap;
      this.root = root || null;
      this.hoverKey = null;
      if (!root) { this.target = []; this.byKey = new Map(); this.redraw(); return; }
      this._rebuildLayout();
      const from = new Map();
      for (const e of oldTarget) {
        if (e.isRoot) continue;
        from.set(e.key, { x: e.x, y: e.y, w: e.w, h: e.h });
      }
      const hasPrev = from.size > 0;
      this.anim = { start: performance.now(), dur: hasPrev ? 360 : 1, from: from, withPrev: hasPrev };
      // 줌아웃(부모로) 후 새 루트가 이전 맵에 없을 때: 이전 루트의 부모 타일이 없으므로 전체 캔버스에서 시작
      this._loop();
    }

    setSelected(key) {
      if (this.selectedKey === key) return;
      this.selectedKey = key || null;
      this.redraw();
    }

    setHighlightExt(ext) {
      this.highlightExt = ext || null;
      this.redraw();
    }

    _rebuildLayout() {
      const W = this.w || 1, H = this.h || 1;
      const out = [];
      const byKey = new Map();
      const root = this.root;
      const rootKey = 'n' + root.i;
      const rootEntry = { key: rootKey, node: root, x: 0, y: 0, w: W, h: H, depth: 0, parentKey: null, isRoot: true };
      out.push(rootEntry);
      byKey.set(rootKey, rootEntry);

      const gap = 1.5;
      const place = (parent, parentKey, inner, depth) => {
        const kids = (parent.children || []).filter(function (k) { return k.size > 0; });
        if (!kids.length || depth > 5) return;
        const items = kids.map(function (k, idx) {
          return {
            node: k,
            key: k.other ? ('o:' + parentKey + ':' + idx) : ('n' + k.i),
            size: k.size
          };
        });
        const placed = DS.squarify(items, inner.x, inner.y, inner.w, inner.h);
        for (const p of placed) {
          const it = p.item;
          const x = p.rect.x + gap, y = p.rect.y + gap;
          const w = p.rect.w - gap * 2, h = p.rect.h - gap * 2;
          if (w < 2 || h < 2) continue;
          const entry = {
            key: it.key, node: it.node, x: x, y: y, w: w, h: h,
            depth: depth + 1, parentKey: parentKey, hasNested: false, header: 0
          };
          out.push(entry);
          byKey.set(entry.key, entry);
          const n = it.node;
          const hasKids = !n.other && n.dir && n.children && n.children.length > 0;
          if (hasKids) {
            const header = (w > 110 && h > 62) ? 17 : 0;
            const pad = 2;
            const ix = x + pad, iy = y + header + pad;
            const iw = w - pad * 2, ih = h - header - pad * 2;
            if (iw > 10 && ih > 10) {
              entry.hasNested = true;
              entry.header = header;
              place(n, entry.key, { x: ix, y: iy, w: iw, h: ih }, depth + 1);
            }
          }
        }
      };
      place(root, rootKey, { x: 0, y: 0, w: W, h: H }, 0);
      this.target = out;
      this.byKey = byKey;
      if (this.selectedKey && !byKey.has(this.selectedKey)) this.selectedKey = null;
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
        if (this.anim && !this.anim.done) {
          this._raf = requestAnimationFrame(tick);
        }
      };
      this._raf = requestAnimationFrame(tick);
    }

    _render(ts) {
      const ctx = this.ctx, W = this.w, H = this.h;
      if (!this.enabled || !W || !H) return;
      ctx.setTransform(this.dpr, 0, 0, this.dpr, 0, 0);
      ctx.clearRect(0, 0, W, H);
      if (!this.root) return;

      let ease = 1;
      const a = this.anim;
      if (a) {
        const t = Math.max(0, Math.min(1, (ts - a.start) / a.dur));
        ease = 1 - Math.pow(1 - t, 3);
        if (t >= 1) a.done = true;
      }
      const from = a ? a.from : null;

      for (const e of this.target) {
        if (e.isRoot) continue;
        let r = { x: e.x, y: e.y, w: e.w, h: e.h };
        let alpha = 1;
        if (a && ease < 1) {
          let f = from.get(e.key);
          if (!f) {
            // 가장 가까운 조상의 이전 타일에서 시작
            let anc = this.prevByKey.get(e.parentKey);
            while (anc && !f) {
              f = from.get(anc.key);
              anc = anc.parentKey ? this.prevByKey.get(anc.parentKey) : null;
            }
          }
          if (f) {
            r = {
              x: f.x + (e.x - f.x) * ease,
              y: f.y + (e.y - f.y) * ease,
              w: f.w + (e.w - f.w) * ease,
              h: f.h + (e.h - f.h) * ease
            };
            if (!from.has(e.key)) alpha = Math.min(1, ease * 1.6);
          } else {
            alpha = Math.min(1, ease * 1.6);
          }
        }
        this._drawTile(ctx, e, r, alpha);
      }

      // 선택/호버 테두리 (텍스트 위에)
      if (this.anim && ease < 1) return;
      const drawFocus = (key, color, lw) => {
        const e = this.byKey.get(key);
        if (!e || e.isRoot) return;
        ctx.save();
        ctx.strokeStyle = color; ctx.lineWidth = lw;
        roundRectPath(ctx, e.x + 0.75, e.y + 0.75, e.w - 1.5, e.h - 1.5, 3);
        ctx.stroke();
        ctx.restore();
      };
      if (this.selectedKey) drawFocus(this.selectedKey, '#4cc2ff', 2.5);
      if (this.hoverKey && this.hoverKey !== this.selectedKey) drawFocus(this.hoverKey, 'rgba(255,255,255,0.9)', 1.6);
    }

    _drawTile(ctx, e, r, alpha) {
      if (r.w <= 0.5 || r.h <= 0.5) return;
      const node = e.node;
      const cat = node.cat | 0;
      const base = DS.colorForNode(node);
      const isDir = !!node.dir && !node.other;
      const hl = this.highlightExt;
      const glow = hl && node.ext === hl && !isDir;
      const dimmed = hl && !glow;

      ctx.save();
      ctx.globalAlpha = alpha * (dimmed ? 0.22 : 1);

      // 채우기
      if (e.hasNested) {
        // 자식이 있는 폴더 컨테이너: 어둡게 물들인 배경 + 헤더 영역
        ctx.fillStyle = DS.rgba(DS.shade(base, -0.62), 0.94);
        roundRectPath(ctx, r.x, r.y, r.w, r.h, 4);
        ctx.fill();
        ctx.strokeStyle = 'rgba(255,255,255,0.10)';
        ctx.lineWidth = 1;
        ctx.stroke();
        if (e.header > 0) {
          ctx.fillStyle = DS.rgba(DS.shade(base, -0.35), 0.85);
          roundRectPath(ctx, r.x, r.y, r.w, e.header, 4);
          ctx.fill();
        }
      } else {
        let fill = base;
        if (node.other) fill = '#2a3746';
        else if (isDir) fill = DS.shade(base, -0.18);
        if (isDir || node.other) {
          ctx.fillStyle = fill;
        } else {
          const g = ctx.createLinearGradient(0, r.y, 0, r.y + Math.max(r.h, 6));
          g.addColorStop(0, DS.shade(fill, 0.10));
          g.addColorStop(1, DS.shade(fill, -0.10));
          ctx.fillStyle = g;
        }
        roundRectPath(ctx, r.x, r.y, r.w, r.h, Math.min(3, r.w / 4, r.h / 4));
        ctx.fill();
        if (!isDir && !node.other) {
          ctx.strokeStyle = 'rgba(0,0,0,0.25)';
          ctx.lineWidth = 0.6;
          ctx.stroke();
        }
        if (glow) {
          ctx.strokeStyle = 'rgba(255,255,255,0.85)';
          ctx.lineWidth = 1.5;
          ctx.stroke();
        }
      }

      // 텍스트
      const labelColor = 'rgba(255,255,255,0.94)';
      const subColor = 'rgba(255,255,255,0.70)';
      if (e.hasNested) {
        if (r.w >= 58 && e.header >= 14) {
          ctx.save();
          roundRectPath(ctx, r.x, r.y, r.w, r.h, 4);
          ctx.clip();
          ctx.font = '700 11px "Segoe UI", "Malgun Gothic", "Noto Sans KR", sans-serif';
          ctx.textBaseline = 'middle';
          ctx.fillStyle = 'rgba(255,255,255,0.92)';
          let nameMax = r.w - 12;
          const sizeTxt = DS.formatBytes(node.size);
          let showSize = false;
          if (r.w >= 150) { showSize = true; nameMax = r.w - 18 - ctx.measureText(sizeTxt).width; }
          const nm = ellipsis(ctx, node.name, Math.max(10, nameMax));
          ctx.fillText(nm, r.x + 6, r.y + e.header / 2 + 0.5);
          if (showSize) {
            ctx.font = '600 10.5px "Segoe UI", "Malgun Gothic", "Noto Sans KR", sans-serif';
            ctx.fillStyle = 'rgba(255,255,255,0.62)';
            ctx.textAlign = 'right';
            ctx.fillText(sizeTxt, r.x + r.w - 6, r.y + e.header / 2 + 0.5);
          }
          ctx.restore();
        }
      } else if (!node.other) {
        const canName = r.w >= 44 && r.h >= 17;
        if (canName) {
          ctx.save();
          roundRectPath(ctx, r.x, r.y, r.w, r.h, 3);
          ctx.clip();
          const padX = 5;
          const cx = r.x + padX, cy = r.y + 11.5;
          const showSize = r.h >= 32 && r.w >= 56;
          ctx.textBaseline = 'middle';
          ctx.font = '600 11px "Segoe UI", "Malgun Gothic", "Noto Sans KR", sans-serif';
          const nm = ellipsis(ctx, node.name, r.w - padX * 2);
          ctx.fillStyle = 'rgba(0,0,0,0.45)';
          ctx.fillText(nm, cx + 0.5, cy + 0.5);
          ctx.fillStyle = labelColor;
          ctx.fillText(nm, cx, cy);
          if (showSize) {
            ctx.font = '600 10.5px "Segoe UI", "Malgun Gothic", "Noto Sans KR", sans-serif';
            ctx.fillStyle = 'rgba(0,0,0,0.4)';
            ctx.fillText(DS.formatBytes(node.size), cx + 0.5, cy + 14.5);
            ctx.fillStyle = subColor;
            ctx.fillText(DS.formatBytes(node.size), cx, cy + 14);
          }
          ctx.restore();
        }
      } else if (node.other && r.w >= 52 && r.h >= 20) {
        ctx.save();
        roundRectPath(ctx, r.x, r.y, r.w, r.h, 3);
        ctx.clip();
        ctx.font = '600 11px "Segoe UI", "Malgun Gothic", "Noto Sans KR", sans-serif';
        ctx.textBaseline = 'middle';
        ctx.fillStyle = 'rgba(255,255,255,0.62)';
        ctx.fillText(ellipsis(ctx, node.name, r.w - 10), r.x + 5, r.y + 12);
        if (r.h >= 32) {
          ctx.fillStyle = 'rgba(255,255,255,0.42)';
          ctx.font = '600 10.5px "Segoe UI", "Malgun Gothic", "Noto Sans KR", sans-serif';
          ctx.fillText(DS.formatBytes(node.size), r.x + 5, r.y + 25);
        }
        ctx.restore();
      }
      ctx.restore();
    }
  }

  window.TreemapView = TreemapView;
})();
