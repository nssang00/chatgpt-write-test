/* sunburst.entry.js — web/sunburst.js (독립 모듈) 빌드 엔트리.
 * app.js 번들과 같은 구현을 window.DiskScopeSunburst 로도 노출한다. */
import { buildSunburstLayout, hitTestSunburst, relatedSunburstKeys, drawSunburst } from './sunburst.js';

window.DiskScopeSunburst = { buildSunburstLayout, hitTestSunburst, relatedSunburstKeys, drawSunburst };
