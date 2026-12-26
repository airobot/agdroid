(() => {
  const page = document.getElementById('agterm-page');
  const gutter = document.getElementById('agterm-gutter');
  const pre = document.getElementById('agterm-pre');
  const code = document.getElementById('agterm-code');
  const scroller = document.scrollingElement || document.documentElement;
  if (!page || !gutter || !pre || !code) return;

  const CHUNK_THRESHOLD = 4000;
  const CHUNK_SIZE = 500;
  const paintLimit = 5000;

  const nativeHighlights = typeof CSS !== 'undefined' && CSS.highlights && typeof Highlight === 'function';
  const marks = nativeHighlights ? new Highlight() : null;
  const mark = nativeHighlights ? new Highlight() : null;
  if (nativeHighlights) {
    mark.priority = 1;
    CSS.highlights.set('agterm-match', marks);
    CSS.highlights.set('agterm-current', mark);
  }
  const useHighlights = () => nativeHighlights && !window.__agForceFallback;

  let plain = '';
  let chunked = false;
  let lineEls = [];
  let chunkEls = [];
  let chunkLineCounts = [];
  let chunkRowCache = new Map();
  let totalLines = 0;
  let lineHeight = 20;
  let prePadTop = 10;

  let isLog = document.body.dataset.log === 'true';
  let follow = document.body.dataset.follow === 'true';
  let wrapped = document.body.dataset.wrap === 'true';
  document.body.classList.toggle('agterm-log', isLog);
  document.body.classList.toggle('agterm-wrapped', wrapped);

  let records = null;
  let targetRange = null;

  let diffState = null;
  let diffBands = [];
  let changeBand = null;
  let targetBand = null;
  let headerTrack = null;
  let headerEl = null;

  let curChange = -1;
  let enteredTop = null;
  let curFile = 0;
  let filePin = null;
  let renderedLogKey = '';
  let renderedLogMeta = null;

  function computeLogShift(prevMeta, nextMeta) {
    if (!prevMeta || !nextMeta) return { dropped: 0, cut: false, replaced: true };
    if (prevMeta.device !== nextMeta.device || prevMeta.inode !== nextMeta.inode ||
        nextMeta.size < prevMeta.size || nextMeta.startOffset < prevMeta.startOffset) {
      return { dropped: 0, cut: false, replaced: true };
    }
    const delta = nextMeta.startOffset - prevMeta.startOffset;
    if (delta === 0) return { dropped: 0, cut: false, replaced: false };
    const lens = prevMeta.lineBytes;
    if (!Array.isArray(lens)) return { dropped: 0, cut: false, replaced: true };
    let rem = delta;
    let dropped = 0;
    for (let i = 0; i < lens.length && rem > 0; i += 1) {
      if (rem >= lens[i]) {
        rem -= lens[i];
        dropped += 1;
      } else {
        return { dropped, cut: true, replaced: false };
      }
    }
    return { dropped, cut: false, replaced: false };
  }

  let query = '';
  let offsets = new Int32Array(0);
  let lengths = new Int32Array(0);
  let current = -1;
  let windowStart = -1;
  let nodes = [];
  let starts = new Int32Array(0);
  let nodesDirty = true;
  let fallbackMarks = [];

  let lastTop = scroller.scrollTop;
  let intent = 0;
  let held = false;

  const esc = (s) => s.replace(/[&<>]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' }[c]));

  const scrollToY = (top) => {
    scroller.scrollTop = Math.max(0, top);
    lastTop = scroller.scrollTop;
    updateHeaderVisibility();
  };

  const notify = (fn, arg) => {
    try { if (window.Agdroid && typeof window.Agdroid[fn] === 'function') window.Agdroid[fn](arg); } catch (_) {}
  };

  function splitHtmlLines(html) {
    const out = [];
    const open = [];
    let row = '';
    const re = /<span (?:class|style)="[^"]*">|<\/span>|\n|[^<\n]+/g;
    for (let m = re.exec(html); m; m = re.exec(html)) {
      const tok = m[0];
      if (tok === '\n') {
        out.push(row + '</span>'.repeat(open.length));
        row = open.join('');
        continue;
      }
      if (tok === '</span>') open.pop();
      else if (tok.startsWith('<span ')) open.push(tok);
      row += tok;
    }
    out.push(row + '</span>'.repeat(open.length));
    return out;
  }

  function highlightDiff(lines, kinds, filesMap) {
    const marker = (row) => (row ? `<span class="agterm-marker">${esc(row.charAt(0))}</span>` : '');
    const html = lines.map((row, i) => {
      const k = kinds.charAt(i);
      if (k === 'h' || k === '') return row ? `<span class="hljs-meta">${esc(row)}</span>` : '';
      return k === '\\' ? esc(row) : marker(row) + esc(row.slice(1));
    });
    if (!filesMap || typeof hljs === 'undefined') return html;
    const files = new Map(Object.entries(filesMap));
    if (!files.size) return html;

    let hunk = 0;
    let from = '';
    let lang = null;
    const sides = new Map();
    for (let i = 0; i < lines.length; i += 1) {
      const k = kinds.charAt(i);
      const row = lines[i];
      if (k === 'h' || k === '') {
        if (row.startsWith('--- ')) {
          from = row.slice(4).split('\t')[0];
          lang = null;
        } else if (row.startsWith('+++ ')) {
          const to = row.slice(4).split('\t')[0];
          lang = files.get(to) || files.get(from) || null;
        } else if (/^@@ -\d+(?:,\d+)? \+\d+(?:,\d+)? @@/.test(row)) {
          hunk += 1;
        }
        continue;
      }
      if (k === '\\' || !lang || !hljs.getLanguage(lang)) continue;
      if (!sides.has(hunk)) sides.set(hunk, { lang, old: [], next: [] });
      const side = sides.get(hunk);
      if (k !== '+') side.old.push(i);
      if (k !== '-') side.next.push(i);
    }
    const run = (indexes, grammar) => {
      const raw = indexes.map((i) => lines[i].slice(1)).join('\n');
      try { return splitHtmlLines(hljs.highlight(raw, { language: grammar, ignoreIllegals: true }).value); }
      catch (_) { return indexes.map((i) => esc(lines[i].slice(1))); }
    };
    for (const side of sides.values()) {
      if (side.old.length) {
        const old = run(side.old, side.lang);
        side.old.forEach((i, n) => { if (kinds.charAt(i) === '-') html[i] = marker(lines[i]) + (old[n] ?? ''); });
      }
      if (side.next.length) {
        const updated = run(side.next, side.lang);
        side.next.forEach((i, n) => { html[i] = marker(lines[i]) + (updated[n] ?? ''); });
      }
    }
    return html;
  }

  function refreshMetrics() {
    const s = getComputedStyle(pre);
    lineHeight = parseFloat(s.lineHeight) || 20;
    prePadTop = parseFloat(s.paddingTop) || 0;
  }

  function slotCount() { return records ? Math.max(0, records.length - 1) : totalLines; }

  // Lazily computes wrapped row offsets inside one chunk; skips DOM range queries when the chunk did not wrap.
  function chunkRowStarts(c) {
    if (chunkRowCache.has(c)) return chunkRowCache.get(c);
    const cnt = chunkLineCounts[c];
    const out = new Int32Array(cnt + 1);
    const el = chunkEls[c];
    if (!wrapped || !el || Math.round(el.offsetHeight / lineHeight) <= cnt) {
      for (let i = 0; i <= cnt; i += 1) out[i] = i;
      chunkRowCache.set(c, out);
      return out;
    }
    const range = document.createRange();
    const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
    const cNodes = [];
    const cStarts = [];
    let totalLen = 0;
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      cNodes.push(node);
      cStarts.push(totalLen);
      totalLen += node.data.length;
    }
    const locate = (pos) => {
      let lo = 0, hi = cStarts.length - 1;
      while (lo < hi) {
        const mid = (lo + hi + 1) >> 1;
        if (cStarts[mid] <= pos) lo = mid; else hi = mid - 1;
      }
      return [cNodes[lo], Math.max(0, Math.min(pos - cStarts[lo], cNodes[lo].data.length))];
    };
    const chunkText = el.textContent || '';
    let row = 0;
    let lineStart = 0;
    for (let i = 0; i < cnt; i += 1) {
      out[i] = row;
      const nl = chunkText.indexOf('\n', lineStart);
      const lineEnd = nl < 0 ? chunkText.length : nl;
      let span = 1;
      if (lineEnd > lineStart && cNodes.length) {
        const [sn, so] = locate(lineStart);
        const [en, eo] = locate(lineEnd);
        range.setStart(sn, so);
        range.setEnd(en, eo);
        const rects = range.getClientRects();
        if (rects.length > 1) {
          span = Math.max(1, Math.round((rects[rects.length - 1].bottom - rects[0].top) / lineHeight));
        }
      }
      row += span;
      lineStart = lineEnd + 1;
    }
    out[cnt] = row;
    chunkRowCache.set(c, out);
    return out;
  }

  function lineTop(shown) {
    if (!totalLines) return 0;
    const idx = Math.max(0, Math.min(shown, totalLines - 1));
    if (!chunked) return pre.offsetTop + lineEls[idx].offsetTop;
    if (!wrapped) return pre.offsetTop + prePadTop + idx * lineHeight;
    const c = Math.floor(idx / CHUNK_SIZE);
    const local = idx - c * CHUNK_SIZE;
    return pre.offsetTop + chunkEls[c].offsetTop + chunkRowStarts(c)[local] * lineHeight;
  }

  function lineBottom(shown) {
    if (!totalLines) return 0;
    const idx = Math.max(0, Math.min(shown, totalLines - 1));
    if (!chunked) return pre.offsetTop + lineEls[idx].offsetTop + lineEls[idx].offsetHeight;
    if (!wrapped) return pre.offsetTop + prePadTop + (idx + 1) * lineHeight;
    const c = Math.floor(idx / CHUNK_SIZE);
    const local = idx - c * CHUNK_SIZE;
    return pre.offsetTop + chunkEls[c].offsetTop + chunkRowStarts(c)[local + 1] * lineHeight;
  }

  function headerHeight() { return headerEl && headerEl.style.visibility === 'visible' ? headerEl.offsetHeight : 0; }
  function fullHeaderHeight() { return headerEl ? headerEl.offsetHeight : 0; }

  function updateHeaderVisibility() {
    if (!headerEl) return;
    headerEl.style.visibility = scroller.scrollTop > 6 ? 'visible' : 'hidden';
  }

  function measureRowStarts() {
    const out = new Int32Array(totalLines + 1);
    if (!wrapped) {
      for (let i = 0; i <= totalLines; i += 1) out[i] = i;
      return out;
    }
    let row = 0;
    if (!chunked) {
      for (let i = 0; i < totalLines; i += 1) {
        out[i] = row;
        row += Math.max(1, Math.round(lineEls[i].offsetHeight / lineHeight));
      }
      out[totalLines] = row;
      return out;
    }
    let idx = 0;
    for (let c = 0; c < chunkEls.length; c += 1) {
      const localRows = chunkRowStarts(c);
      const cnt = chunkLineCounts[c];
      for (let k = 0; k < cnt; k += 1) {
        out[idx] = row + localRows[k];
        idx += 1;
      }
      row += localRows[cnt];
    }
    out[totalLines] = row;
    return out;
  }

  function drawGutter() {
    if (isLog) return;
    const count = slotCount();
    if (!count) { gutter.textContent = ''; gutter.style.width = ''; return; }
    // Reserve the final digit width BEFORE measuring wrapped line heights so pre never narrows and rewraps afterwards
    gutter.style.width = '';
    gutter.textContent = String(count);
    const w = `${Math.ceil(gutter.getBoundingClientRect().width)}px`;
    gutter.style.width = w;
    if (headerEl) headerEl.firstChild.style.width = w;

    chunkRowCache = new Map();
    if (!wrapped && !records) {
      const numbers = new Array(count);
      for (let i = 0; i < count; i += 1) numbers[i] = String(i + 1);
      gutter.textContent = numbers.join('\n');
      return;
    }
    const rowStarts = measureRowStarts();
    const slotRow = (slot) => {
      const s = records ? records[slot] : slot;
      return rowStarts[Math.max(0, Math.min(s, totalLines))];
    };
    const numbers = [];
    for (let i = 0, next; i < count; i = next) {
      for (next = i + 1; next < count && slotRow(next) === slotRow(i); next += 1);
      const span = Math.max(1, slotRow(next) - slotRow(i));
      numbers.push(span === 1 ? `${i + 1}` : `${i + 1}${'\n'.repeat(span - 1)}`);
    }
    gutter.textContent = numbers.join('\n');
  }

  function placeBand(band, firstShown, lastShown) {
    if (!band || !totalLines) return;
    const f = Math.max(0, Math.min(firstShown, totalLines - 1));
    const l = Math.max(f, Math.min(lastShown, totalLines - 1));
    const top = lineTop(f);
    band.style.top = `${top}px`;
    band.style.height = `${Math.max(1, lineBottom(l) - top)}px`;
  }

  function placeAllBands() {
    for (const item of diffBands) placeBand(item.el, item.first, item.last);
    if (changeBand && diffState && curChange >= 0 && curChange < diffState.blocks.length) {
      changeBand.hidden = false;
      const b = diffState.blocks[curChange];
      placeBand(changeBand, b[0], b[1]);
    } else if (changeBand) {
      changeBand.hidden = true;
    }
    if (targetBand && targetRange) {
      targetBand.hidden = false;
      placeBand(targetBand, targetRange[0], targetRange[1]);
    } else if (targetBand) {
      targetBand.hidden = true;
    }
  }

  function layoutAll() {
    refreshMetrics();
    drawGutter();
    placeAllBands();
    updateHeaderVisibility();
  }

  function topShownLine() {
    if (!totalLines) return 0;
    const view = scroller.scrollTop + headerHeight();
    let low = 0, high = totalLines - 1;
    while (low < high) {
      const mid = (low + high + 1) >> 1;
      if (lineTop(mid) <= view) low = mid; else high = mid - 1;
    }
    return low;
  }

  function trackFile() {
    if (!diffState || !diffState.sections.length) return;
    if (filePin !== null && Math.abs(scroller.scrollTop - filePin) < 1) return;
    filePin = null;
    const sections = diffState.sections;
    const view = scroller.scrollTop + 1;
    let low = 0, high = sections.length - 1;
    while (low < high) {
      const mid = (low + high + 1) >> 1;
      if (lineTop(sections[mid]) <= view) low = mid; else high = mid - 1;
    }
    if (low === curFile) return;
    curFile = low;
    notify('fileChanged', curFile + 1);
  }

  function fileIndexForLine(shown) {
    if (!diffState || !diffState.sections.length) return 0;
    const sections = diffState.sections;
    let at = 0;
    while (at + 1 < sections.length && sections[at + 1] <= shown) at += 1;
    return at;
  }

  // --- Search (lazy DOM indexing; works across highlight.js and ANSI <span> boundaries in both native & fallback modes) ---

  function clearFallbackMarks() {
    if (!fallbackMarks.length) return;
    const touched = new Set();
    for (const m of fallbackMarks) {
      const parent = m.parentNode;
      if (!parent) continue;
      touched.add(parent);
      while (m.firstChild) parent.insertBefore(m.firstChild, m);
      parent.removeChild(m);
    }
    for (const parent of touched) parent.normalize();
    fallbackMarks = [];
    nodesDirty = true;
  }

  function mapNodes() {
    nodes = [];
    const found = [];
    const containers = chunked ? chunkEls : lineEls;
    let at = 0;
    for (let i = 0; i < containers.length; i += 1) {
      if (i > 0) at += 1;
      const walker = document.createTreeWalker(containers[i], NodeFilter.SHOW_TEXT);
      for (let node = walker.nextNode(); node; node = walker.nextNode()) {
        if (!node.data.length) continue;
        nodes.push(node);
        found.push(at);
        at += node.data.length;
      }
    }
    starts = Int32Array.from(found);
    nodesDirty = false;
  }

  function ensureNodes() {
    if (nodesDirty) mapNodes();
  }

  function nodeAt(offset) {
    let low = 0, high = starts.length - 1;
    while (low < high) {
      const mid = (low + high + 1) >> 1;
      if (starts[mid] <= offset) low = mid; else high = mid - 1;
    }
    return low;
  }

  function boundsOf(index) {
    const begin = offsets[index];
    const end = begin + lengths[index];
    const first = nodeAt(begin);
    const last = nodeAt(end - 1);
    return {
      startContainer: nodes[first],
      startOffset: Math.max(0, Math.min(begin - starts[first], nodes[first].data.length)),
      endContainer: nodes[last],
      endOffset: Math.max(0, Math.min(end - starts[last], nodes[last].data.length)),
    };
  }

  function rangeOf(index) {
    ensureNodes();
    const b = boundsOf(index);
    const r = document.createRange();
    r.setStart(b.startContainer, b.startOffset);
    r.setEnd(b.endContainer, b.endOffset);
    return r;
  }

  function firstFrom(offset) {
    let low = 0, high = offsets.length;
    while (low < high) {
      const mid = (low + high) >> 1;
      if (offsets[mid] < offset) low = mid + 1; else high = mid;
    }
    return low;
  }

  function findMatches() {
    const found = [];
    const sizes = [];
    if (query) {
      ensureNodes();
      if (nodes.length) {
        const pattern = new RegExp(query.replace(/[\\^$.*+?()[\]{}|/]/g, '\\$&'), 'giu');
        for (let hit = pattern.exec(plain); hit; hit = pattern.exec(plain)) {
          if (!hit[0].length) { pattern.lastIndex += 1; continue; }
          found.push(hit.index);
          sizes.push(hit[0].length);
        }
      }
    }
    offsets = Int32Array.from(found);
    lengths = Int32Array.from(sizes);
  }

  function paintFallback() {
    if (marks) marks.clear();
    if (mark) mark.clear();
    clearFallbackMarks();
    if (!offsets.length) return;
    ensureNodes();
    if (!nodes.length) return;
    const limit = Math.min(paintLimit, offsets.length);
    const focus = Math.max(current, 0);
    const startIdx = Math.max(0, Math.min(focus - (limit >> 1), offsets.length - limit));
    for (let i = startIdx + limit - 1; i >= startIdx; i -= 1) {
      const begin = offsets[i];
      const end = begin + lengths[i];
      const first = nodeAt(begin);
      const last = nodeAt(end - 1);
      const cls = i === current ? 'agterm-m agterm-cur' : 'agterm-m';
      for (let nIdx = last; nIdx >= first; nIdx -= 1) {
        const textNode = nodes[nIdx];
        const nodeStart = starts[nIdx];
        const sOff = nIdx === first ? Math.max(0, begin - nodeStart) : 0;
        const eOff = nIdx === last ? Math.min(textNode.data.length, end - nodeStart) : textNode.data.length;
        if (eOff <= sOff) continue;
        const mid = sOff > 0 ? textNode.splitText(sOff) : textNode;
        if (eOff - sOff < mid.data.length) mid.splitText(eOff - sOff);
        const m = document.createElement('mark');
        m.className = cls;
        m.textContent = mid.data;
        mid.parentNode.replaceChild(m, mid);
        fallbackMarks.push(m);
      }
    }
    nodesDirty = true;
    ensureNodes();
  }

  function paintMatches(force) {
    if (!useHighlights()) {
      paintFallback();
      return;
    }
    clearFallbackMarks();
    if (!offsets.length) {
      marks.clear();
      mark.clear();
      windowStart = -1;
      return;
    }
    ensureNodes();
    if (!nodes.length) {
      marks.clear();
      mark.clear();
      windowStart = -1;
      return;
    }
    const span = Math.min(paintLimit, offsets.length);
    const focus = Math.max(current, 0);
    if (force || windowStart < 0 || focus < windowStart || focus >= windowStart + span) {
      windowStart = Math.max(0, Math.min(focus - (span >> 1), offsets.length - span));
      marks.clear();
      for (let i = windowStart; i < windowStart + span; i += 1) marks.add(new StaticRange(boundsOf(i)));
    }
    mark.clear();
    if (current >= 0) mark.add(new StaticRange(boundsOf(current)));
  }

  function revealMatch() {
    if (current < 0 || !offsets.length) return;
    ensureNodes();
    if (!nodes.length) return;
    const rect = rangeOf(current).getBoundingClientRect();
    const top = fullHeaderHeight();
    const bottom = scroller.clientHeight;
    if (rect.top < top || rect.bottom > bottom) {
      scrollToY(scroller.scrollTop + rect.top - top - (bottom - top) / 3);
    }
    if (rect.left < 0 || rect.right > scroller.clientWidth) {
      scroller.scrollLeft = Math.max(0, scroller.scrollLeft + rect.left - scroller.clientWidth / 3);
    }
  }

  function pickMatch() {
    if (!offsets.length) { current = -1; return; }
    if (isLog && follow) { current = offsets.length - 1; return; }
    ensureNodes();
    if (!nodes.length) { current = -1; return; }
    const top = headerHeight();
    let low = 0, high = offsets.length;
    while (low < high) {
      const mid = (low + high) >> 1;
      if (rangeOf(mid).getBoundingClientRect().top < top) low = mid + 1; else high = mid;
    }
    current = low < offsets.length ? low : 0;
  }

  function anchorOf() {
    if (current < 0 || current >= offsets.length) return null;
    const offset = offsets[current];
    const lineStart = plain.lastIndexOf('\n', offset - 1) + 1;
    let line = 0;
    for (let at = plain.indexOf('\n'); at >= 0 && at < lineStart; at = plain.indexOf('\n', at + 1)) line += 1;
    return { line, occurrence: current - firstFrom(lineStart) };
  }

  function restoreAnchor(anchor, shift) {
    if (!anchor || !shift || shift.replaced) return false;
    const line = anchor.line - (shift.dropped || 0);
    if (line < 0 || (shift.cut && line === 0)) return false;
    let lineStart = 0;
    for (let i = 0; i < line; i += 1) {
      const at = plain.indexOf('\n', lineStart);
      if (at < 0) return false;
      lineStart = at + 1;
    }
    const lineEnd = plain.indexOf('\n', lineStart);
    const index = firstFrom(lineStart) + anchor.occurrence;
    if (index >= offsets.length || (lineEnd >= 0 && offsets[index] >= lineEnd)) return false;
    current = index;
    return true;
  }

  // --- Public bridge API called from Kotlin TextController ---

  window.agConfig = (logMode) => {
    isLog = !!logMode;
    document.body.classList.toggle('agterm-log', isLog);
  };

  window.agTheme = (css) => {
    const el = document.getElementById('agterm-theme');
    if (el) el.textContent = css;
  };

  window.agRender = (opts) => {
    const anchor = isLog && query ? anchorOf() : null;
    const prevY = scroller.scrollTop;
    const prevX = scroller.scrollLeft;

    clearFallbackMarks();
    for (const item of diffBands) item.el.remove();
    diffBands = [];
    if (changeBand) { changeBand.remove(); changeBand = null; }
    if (targetBand) { targetBand.remove(); targetBand = null; }
    if (headerTrack) { headerTrack.remove(); headerTrack = null; headerEl = null; }

    plain = opts.text || '';
    records = Array.isArray(opts.records) ? opts.records : null;
    diffState = opts.diff || null;
    targetRange = Array.isArray(opts.targetRange) && opts.targetRange.length === 2 ? opts.targetRange : targetRange;
    if (opts.clearTarget) targetRange = null;
    curChange = -1;
    enteredTop = null;
    curFile = 0;
    filePin = null;

    document.body.classList.toggle('agterm-table', !!opts.tableHeader);

    const lines = plain.split('\n');
    if (lines.length > 1 && plain.endsWith('\n')) lines.pop();
    totalLines = lines.length;
    chunked = totalLines > CHUNK_THRESHOLD;
    chunkRowCache = new Map();

    const isPlainText = !(diffState && diffState.hasHunk) && !opts.ansiHtml &&
      !(opts.lang && typeof hljs !== 'undefined' && hljs.getLanguage(opts.lang));

    if (chunked && isPlainText) {
      const frag = document.createDocumentFragment();
      chunkEls = [];
      chunkLineCounts = [];
      lineEls = [];
      for (let i = 0; i < totalLines; i += CHUNK_SIZE) {
        const end = Math.min(i + CHUNK_SIZE, totalLines);
        const div = document.createElement('div');
        div.className = lines[end - 1] === '' ? 'agterm-chunk agterm-end-empty' : 'agterm-chunk';
        div.textContent = lines.slice(i, end).join('\n');
        chunkEls.push(div);
        chunkLineCounts.push(end - i);
        frag.append(div);
      }
      code.replaceChildren(frag);
    } else {
      let htmlLines;
      if (diffState && diffState.hasHunk) {
        htmlLines = highlightDiff(lines, diffState.kinds || '', diffState.files || null);
      } else if (opts.ansiHtml) {
        htmlLines = splitHtmlLines(opts.ansiHtml);
        while (htmlLines.length > totalLines) htmlLines.pop();
        while (htmlLines.length < totalLines) htmlLines.push('');
      } else if (opts.lang && typeof hljs !== 'undefined' && hljs.getLanguage(opts.lang)) {
        try {
          htmlLines = splitHtmlLines(hljs.highlight(plain, { language: opts.lang, ignoreIllegals: true }).value);
          while (htmlLines.length > totalLines) htmlLines.pop();
          while (htmlLines.length < totalLines) htmlLines.push('');
        } catch (_) {
          htmlLines = lines.map(esc);
        }
      } else {
        htmlLines = lines.map(esc);
      }

      if (chunked) {
        const parts = [];
        chunkLineCounts = [];
        for (let i = 0; i < totalLines; i += CHUNK_SIZE) {
          const end = Math.min(i + CHUNK_SIZE, totalLines);
          const cls = lines[end - 1] === '' ? 'agterm-chunk agterm-end-empty' : 'agterm-chunk';
          parts.push(`<div class="${cls}">${htmlLines.slice(i, end).join('\n')}</div>`);
          chunkLineCounts.push(end - i);
        }
        code.innerHTML = parts.join('');
        chunkEls = Array.from(code.children);
        lineEls = [];
      } else {
        code.innerHTML = htmlLines.map((h) => `<div class="agterm-line">${h}</div>`).join('');
        lineEls = Array.from(code.children);
        chunkEls = [];
        chunkLineCounts = [];
      }
    }

    if (diffState && diffState.hasHunk) {
      const kinds = diffState.kinds || '';
      const frag = document.createDocumentFragment();
      for (let first = 0; first < totalLines; first += 1) {
        const k = kinds.charAt(first);
        if (k !== '+' && k !== '-') continue;
        let last = first;
        while (last + 1 < totalLines && kinds.charAt(last + 1) === k) last += 1;
        const el = document.createElement('div');
        el.className = k === '+' ? 'agterm-added' : 'agterm-removed';
        diffBands.push({ el, first, last });
        frag.append(el);
        first = last;
      }
      changeBand = document.createElement('div');
      changeBand.className = 'agterm-change';
      changeBand.hidden = true;
      frag.append(changeBand);
      page.prepend(frag);
    }

    if (targetRange && !isLog) {
      targetBand = document.createElement('div');
      targetBand.className = 'agterm-band';
      targetBand.hidden = true;
      page.prepend(targetBand);
    }

    if (opts.tableHeader && !isLog && totalLines > 1) {
      headerEl = document.createElement('div');
      headerEl.className = 'agterm-header';
      const num = document.createElement('div');
      num.className = 'agterm-gutter';
      num.textContent = '1';
      const hpre = document.createElement('pre');
      const hcode = document.createElement('code');
      hcode.textContent = lines[0];
      hpre.append(hcode);
      headerEl.append(num, hpre);
      headerTrack = document.createElement('div');
      headerTrack.className = 'agterm-header-track';
      headerTrack.append(headerEl);
      page.append(headerTrack);
    }

    layoutAll();

    if (isLog && follow) {
      scrollToY(scroller.scrollHeight);
    } else if (Number.isInteger(opts.topShown) && opts.topShown >= 0) {
      scrollToY(opts.topShown === 0 ? 0 : lineTop(opts.topShown) - fullHeaderHeight());
    } else if (opts.preserveScroll) {
      scrollToY(prevY);
      scroller.scrollLeft = prevX;
    }

    // Reconcile shift against the DOM's actual rendered snapshot using raw file byte line lengths (exact for CRLF & ANSI)
    let effectiveShift = opts.shift || null;
    if (isLog && opts.logKey) {
      if (renderedLogKey === opts.logKey) {
        effectiveShift = { dropped: 0, cut: false, replaced: false };
      } else if (renderedLogKey && opts.fromLogKey !== undefined && renderedLogKey !== opts.fromLogKey) {
        effectiveShift = computeLogShift(renderedLogMeta, opts.logMeta || null);
      }
      renderedLogKey = opts.logKey;
      renderedLogMeta = opts.logMeta || null;
    }

    // Defer TreeWalker node mapping until a search query is actually active
    nodes = [];
    starts = new Int32Array(0);
    nodesDirty = true;
    if (query) {
      findMatches();
      if (isLog && effectiveShift) {
        if (!restoreAnchor(anchor, effectiveShift)) pickMatch();
      } else {
        pickMatch();
      }
      paintMatches(true);
    } else {
      offsets = new Int32Array(0);
      lengths = new Int32Array(0);
      current = -1;
      paintMatches(true);
    }

    return [offsets.length ? current + 1 : 0, offsets.length];
  };

  window.agSearch = (q) => {
    query = q || '';
    if (!query) {
      offsets = new Int32Array(0);
      lengths = new Int32Array(0);
      current = -1;
      paintMatches(true);
      return [0, 0];
    }
    findMatches();
    pickMatch();
    paintMatches(true);
    if (current >= 0 && !(isLog && follow)) revealMatch();
    return [offsets.length ? current + 1 : 0, offsets.length];
  };

  window.agStep = (forward) => {
    if (!offsets.length) return [0, 0];
    if (isLog && follow) {
      follow = false;
      notify('scrolled', false);
    }
    current = (current + (forward ? 1 : offsets.length - 1)) % offsets.length;
    paintMatches(false);
    revealMatch();
    return [current + 1, offsets.length];
  };

  window.agCurrentMatchLine = () => {
    if (current < 0 || current >= offsets.length) return '';
    const offset = offsets[current];
    const lineStart = plain.lastIndexOf('\n', offset - 1) + 1;
    const lineEnd = plain.indexOf('\n', lineStart);
    return lineEnd < 0 ? plain.slice(lineStart) : plain.slice(lineStart, lineEnd);
  };

  window.agWrap = (w) => {
    const next = !!w;
    if (next === wrapped) return;
    const line = topShownLine();
    const gap = Math.min(0, scroller.scrollTop + headerHeight() - lineTop(line));
    wrapped = next;
    document.body.classList.toggle('agterm-wrapped', wrapped);
    layoutAll();
    if (isLog && follow) scrollToY(scroller.scrollHeight);
    else scrollToY(lineTop(line) - fullHeaderHeight() + gap);
    trackFile();
  };

  window.agFollow = (f) => {
    follow = !!f;
    if (follow) scrollToY(scroller.scrollHeight);
  };

  window.agTopShown = () => topShownLine();

  window.agLineRange = (first, last) => {
    if (isLog || !totalLines || first < 0 || last < first) return;
    targetRange = [first, last];
    if (!targetBand) {
      targetBand = document.createElement('div');
      targetBand.className = 'agterm-band';
      page.prepend(targetBand);
    }
    targetBand.hidden = false;
    placeBand(targetBand, first, last);
    const top = lineTop(first);
    const h = lineBottom(last) - top;
    scrollToY(top - (scroller.clientHeight - h) / 2);
  };

  window.agChange = (forward) => {
    if (!diffState || !diffState.blocks.length) return [0, 0];
    const blocks = diffState.blocks;
    const count = blocks.length;
    const vTop = scroller.scrollTop;
    const vBottom = vTop + scroller.clientHeight;
    const visible = (b) => lineBottom(b[1]) > vTop && lineTop(b[0]) < vBottom;
    const origin = curChange >= 0 && (visible(blocks[curChange]) || enteredTop === scroller.scrollTop);
    enteredTop = null;
    if (origin) {
      curChange = (curChange + (forward ? 1 : count - 1)) % count;
    } else {
      const below = blocks.findIndex((b) => lineTop(b[0]) >= vTop);
      if (forward) curChange = below < 0 ? 0 : below;
      else curChange = ((below < 0 ? count : below) - 1 + count) % count;
    }
    placeAllBands();
    const b = blocks[curChange];
    const start = lineTop(b[0]);
    if (start < vTop || lineBottom(b[0]) > vBottom) {
      scrollToY(start - scroller.clientHeight / 3);
    }
    const fi = fileIndexForLine(b[0]);
    curFile = fi;
    filePin = scroller.scrollTop;
    return [curChange + 1, fi + 1];
  };

  window.agFile = (index) => {
    if (!diffState || index < 0 || index >= diffState.sections.length) return [0, 0];
    const sections = diffState.sections;
    scrollToY(lineTop(sections[index]));
    scroller.scrollLeft = 0;
    curFile = index;
    filePin = scroller.scrollTop;
    const nextLine = index + 1 < sections.length ? sections[index + 1] : Infinity;
    curChange = diffState.blocks.findIndex((b) => b[0] >= sections[index] && b[0] < nextLine);
    enteredTop = scroller.scrollTop;
    placeAllBands();
    return [curChange + 1, diffState.blocks.length];
  };

  // --- Scroll & resize tracking ---

  const noteIntent = () => { intent = Date.now(); };
  ['wheel', 'keydown', 'touchstart'].forEach((k) => window.addEventListener(k, noteIntent, { passive: true }));
  window.addEventListener('pointerdown', () => { held = true; noteIntent(); }, { passive: true });
  ['pointerup', 'pointercancel'].forEach((k) => window.addEventListener(k, () => { held = false; noteIntent(); }, { passive: true }));

  window.addEventListener('scroll', () => {
    const vertical = scroller.scrollTop !== lastTop;
    lastTop = scroller.scrollTop;
    updateHeaderVisibility();
    trackFile();
    if (!isLog || !vertical || (!held && Date.now() - intent > 700)) return;
    const at = scroller.scrollTop + scroller.clientHeight >= scroller.scrollHeight - 4;
    if (at !== follow) {
      follow = at;
      notify('scrolled', at);
    }
  }, { passive: true });

  window.addEventListener('resize', () => {
    if (wrapped) layoutAll();
    if (isLog && follow) scrollToY(scroller.scrollHeight);
    trackFile();
  });
})();
