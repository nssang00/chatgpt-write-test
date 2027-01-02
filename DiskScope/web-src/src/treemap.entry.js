/* treemap.entry.js — web/treemap.js (독립 모듈) 빌드 엔트리.
 * app.js 번들과 같은 구현을 window.DiskScopeTreemap 으로도 노출한다. */
import { buildTreemapLayout, hitTestTreemap, drawTreemap, HEADER_H } from './treemap.js';

window.DiskScopeTreemap = { buildTreemapLayout, hitTestTreemap, drawTreemap, HEADER_H };
