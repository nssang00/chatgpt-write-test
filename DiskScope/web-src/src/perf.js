/* perf.js — 로딩/렌더 단계별 Performance mark (Playwright 측정·DevTools 타임라인용) */
export function perfMark(name) {
  try {
    performance.mark(name);
    if (typeof window !== 'undefined') {
      window.__dsPerf = window.__dsPerf || {};
      if (!(name in window.__dsPerf)) {
        window.__dsPerf[name] = Math.round(performance.now() * 100) / 100;
      }
    }
  } catch (e) { /* noop */ }
}

export function perfMeasure(name, startMark, endMark) {
  try {
    performance.measure(name, startMark, endMark);
  } catch (e) { /* noop */ }
}
