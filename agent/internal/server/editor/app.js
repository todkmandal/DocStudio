'use strict';
/* DocStudio PC Editor — runs fully in the browser, talks to this agent's
   existing token-protected APIs (printers / jobs / inbox). One executable:
   mobile app prints through the agent, shop PC edits here. */
var $ = function (id) { return document.getElementById(id); };

var PAPER = { A4: [210, 297], A5: [148, 210], A6: [105, 148], Letter: [215.9, 279.4], Legal: [215.9, 355.6] };

function defaultItem() {
  return { rot: 0, flipH: false, flipV: false, crop: null, bright: 100, contrast: 100, sat: 100, gray: false, blur: 0 };
}

var state = {
  images: [], activeId: null, tool: 'select',
  texts: [], shapes: [], selText: -1,
  page: { size: 'A4', customW: 210, customH: 297, orient: 'portrait', dpi: 300, margin: 10 },
  layout: { mode: 'single', cols: 2, rows: 2, gap: 4, passport: '35x45', fill: 'cycle' },
  history: []
};
var lastSlots = []; // {x,y,w,h (mm), item}
var draft = null;   // page fractions {x0,y0,x1,y1}
var dragText = -1;
var imgSeq = 0;

function clone(o) { return JSON.parse(JSON.stringify(o)); }
function activeImage() {
  for (var i = 0; i < state.images.length; i++) if (state.images[i].id === state.activeId) return state.images[i];
  return state.images[0] || null;
}
function setStatus(msg) { $('statusLine').textContent = msg; }
function snapshot() {
  var imgs = state.images.map(function (im) { return { im: im, params: clone(im.item) }; });
  state.history.push({ imgs: imgs, texts: clone(state.texts), shapes: clone(state.shapes), page: clone(state.page), layout: clone(state.layout) });
  if (state.history.length > 40) state.history.shift();
}
function undo() {
  var s = state.history.pop();
  if (!s) { setStatus('Undo ke liye kuch nahi hai.'); return; }
  state.images = s.imgs.map(function (x) { x.im.item = x.params; x.im._key = ''; return x.im; });
  if (!activeImage()) state.activeId = state.images.length ? state.images[0].id : null;
  state.texts = s.texts; state.shapes = s.shapes; state.page = s.page; state.layout = s.layout;
  state.selText = -1;
  syncPageControls(); renderImgList(); syncControls(); renderTextList(); renderShapeList(); renderPreview();
  setStatus('Undo ho gaya.');
}

function pageMm() {
  var w, h;
  if (state.page.size === 'Custom') { w = state.page.customW; h = state.page.customH; }
  else { var p = PAPER[state.page.size] || PAPER.A4; w = p[0]; h = p[1]; }
  if (state.page.orient === 'landscape') { var t = w; w = h; h = t; }
  return { w: Math.max(20, w), h: Math.max(20, h) };
}

function slotListMm() {
  var pm = pageMm(), m = Math.min(state.page.margin, pm.w / 2 - 5, pm.h / 2 - 5);
  if (!(m >= 0)) m = 0;
  var cw = pm.w - 2 * m, ch = pm.h - 2 * m, gap = state.layout.gap;
  var out = [], cols, rows, sw, sh, x0, y0, c, r;
  function fitCols(slotW) { return Math.max(1, Math.floor((cw + gap) / (slotW + gap))); }
  function fitRows(slotH) { return Math.max(1, Math.floor((ch + gap) / (slotH + gap))); }
  function grid(cc, rr, cellW, cellH) {
    var tw = cc * cellW + (cc - 1) * gap, th = rr * cellH + (rr - 1) * gap;
    var sx = m + (cw - tw) / 2, sy = m + (ch - th) / 2;
    for (r = 0; r < rr; r++) for (c = 0; c < cc; c++)
      out.push({ x: sx + c * (cellW + gap), y: sy + r * (cellH + gap), w: cellW, h: cellH });
  }
  if (state.layout.mode === 'passport') {
    var parts = state.layout.passport.split('x');
    sw = parseFloat(parts[0]) || 35; sh = parseFloat(parts[1]) || 45;
    cols = fitCols(sw); rows = fitRows(sh); grid(cols, rows, sw, sh);
  } else if (state.layout.mode === 'aadhaar') {
    sw = 86; sh = 54; cols = fitCols(sw); rows = fitRows(sh); grid(cols, rows, sw, sh);
  } else if (state.layout.mode === 'grid') {
    cols = Math.max(1, state.layout.cols | 0); rows = Math.max(1, state.layout.rows | 0);
    sw = (cw - (cols - 1) * gap) / cols; sh = (ch - (rows - 1) * gap) / rows;
    grid(cols, rows, sw, sh);
  } else {
    out.push({ x: m, y: m, w: cw, h: ch });
  }
  return out;
}

function itemForSlot(i) {
  if (!state.images.length) return null;
  if (state.layout.fill === 'active') return activeImage();
  return state.images[i % state.images.length];
}

function transformedCanvas(im) {
  var key = JSON.stringify(im.item);
  if (im._key === key && im._canvas) return im._canvas;
  var src = im.img, sw = src.naturalWidth || src.width || 0, sh = src.naturalHeight || src.height || 0;
  if (!sw || !sh) return null;
  var cx = 0, cy = 0, cw = sw, ch = sh;
  if (im.item.crop) {
    cx = Math.round(im.item.crop.x * sw); cy = Math.round(im.item.crop.y * sh);
    cw = Math.max(1, Math.round(im.item.crop.w * sw)); ch = Math.max(1, Math.round(im.item.crop.h * sh));
  }
  var tmp = document.createElement('canvas'); tmp.width = cw; tmp.height = ch;
  tmp.getContext('2d').drawImage(src, cx, cy, cw, ch, 0, 0, cw, ch);
  var rot = ((im.item.rot % 360) + 360) % 360;
  var swap = (rot === 90 || rot === 270);
  var out = document.createElement('canvas');
  out.width = swap ? ch : cw; out.height = swap ? cw : ch;
  var ctx = out.getContext('2d');
  ctx.translate(out.width / 2, out.height / 2);
  ctx.rotate(rot * Math.PI / 180);
  ctx.scale(im.item.flipH ? -1 : 1, im.item.flipV ? -1 : 1);
  var blurPx = im.item.blur * Math.max(out.width, out.height) / 900;
  ctx.filter = 'brightness(' + im.item.bright + '%) contrast(' + im.item.contrast + '%) saturate(' +
    (im.item.gray ? 0 : im.item.sat) + '%)' + (im.item.gray ? ' grayscale(100%)' : '') +
    (blurPx > 0 ? ' blur(' + blurPx.toFixed(2) + 'px)' : '');
  ctx.drawImage(tmp, -cw / 2, -ch / 2);
  im._canvas = out; im._key = key;
  return out;
}

function drawPageTo(canvas, showDraft) {
  var pm = pageMm();
  var W = canvas.width, pxPerMm = W / pm.w;
  var H = Math.round(pm.h * pxPerMm);
  if (canvas.height !== H) canvas.height = H;
  var ctx = canvas.getContext('2d');
  ctx.fillStyle = '#ffffff'; ctx.fillRect(0, 0, W, H);
  var slots = slotListMm();
  lastSlots = [];
  slots.forEach(function (s, i) {
    var item = itemForSlot(i);
    var px = s.x * pxPerMm, py = s.y * pxPerMm, pw = s.w * pxPerMm, ph = s.h * pxPerMm;
    lastSlots.push({ x: s.x, y: s.y, w: s.w, h: s.h, item: item });
    ctx.save();
    ctx.beginPath(); ctx.rect(px, py, pw, ph); ctx.clip();
    var tc = item ? transformedCanvas(item) : null;
    if (tc) {
      var scale = Math.max(pw / tc.width, ph / tc.height);
      var dw = tc.width * scale, dh = tc.height * scale;
      ctx.drawImage(tc, px + (pw - dw) / 2, py + (ph - dh) / 2, dw, dh);
    } else {
      ctx.fillStyle = '#eef2f6'; ctx.fillRect(px, py, pw, ph);
      ctx.fillStyle = '#8aa0b4'; ctx.font = '600 ' + Math.max(12, 5 * pxPerMm) + 'px system-ui, Arial';
      ctx.textAlign = 'center'; ctx.fillText('Photo ' + (i + 1), px + pw / 2, py + ph / 2);
    }
    ctx.restore();
    ctx.strokeStyle = 'rgba(0,0,0,0.22)'; ctx.lineWidth = 1; ctx.strokeRect(px, py, pw, ph);
  });
  state.shapes.forEach(function (sh) {
    ctx.beginPath();
    if (sh.type === 'ellipse') ctx.ellipse((sh.x + sh.w / 2) * W, (sh.y + sh.h / 2) * H, Math.abs(sh.w * W) / 2, Math.abs(sh.h * H) / 2, 0, 0, Math.PI * 2);
    else ctx.rect(Math.min(sh.x, sh.x + sh.w) * W, Math.min(sh.y, sh.y + sh.h) * H, Math.abs(sh.w * W), Math.abs(sh.h * H));
    ctx.lineWidth = Math.max(1, sh.widthMm * pxPerMm);
    ctx.strokeStyle = sh.color;
    if (sh.fill) { ctx.fillStyle = sh.color; ctx.fill(); }
    ctx.stroke();
  });
  state.texts.forEach(function (t, idx) {
    var px = Math.max(8, t.sizeMm * pxPerMm);
    ctx.font = '600 ' + px + 'px system-ui, Arial'; ctx.textAlign = 'center';
    if (idx === state.selText) {
      var tw = ctx.measureText(t.text).width;
      ctx.strokeStyle = '#2b7de0'; ctx.lineWidth = 1.5;
      ctx.strokeRect(t.x * W - tw / 2 - 6, t.y * H - px, tw + 12, px * 1.5);
    }
    ctx.fillStyle = t.color; ctx.fillText(t.text, t.x * W, t.y * H);
  });
  if (showDraft && draft) {
    ctx.strokeStyle = '#1663c7'; ctx.lineWidth = 2; ctx.setLineDash([8, 5]);
    ctx.strokeRect(draft.x0 * W, draft.y0 * H, (draft.x1 - draft.x0) * W, (draft.y1 - draft.y0) * H);
    ctx.setLineDash([]);
  }
  return canvas;
}

function renderPreview() {
  var pm = pageMm();
  var dpi = Math.min(state.page.dpi, 220);
  var W = Math.round(pm.w / 25.4 * dpi);
  if (W > 1500) W = 1500;
  if (W < 300) W = 300;
  var c = $('pageCanvas'); c.width = W;
  drawPageTo(c, true);
}

/* ---------- controls sync ---------- */
function num(v, d) { var n = parseFloat(v); return Number.isFinite(n) ? n : d; }
function syncControls() {
  var im = activeImage();
  $('activeName').textContent = im ? ('Active: ' + im.name) : 'Koi photo nahi';
  if (!im) return;
  var it = im.item;
  $('brightRange').value = it.bright; $('brightVal').textContent = it.bright;
  $('contrastRange').value = it.contrast; $('contrastVal').textContent = it.contrast;
  $('satRange').value = it.sat; $('satVal').textContent = it.sat;
  $('blurRange').value = it.blur; $('blurVal').textContent = it.blur;
  $('grayChk').checked = !!it.gray;
}
function syncPageControls() {
  $('pageSizeSel').value = state.page.size; $('orientSel').value = state.page.orient;
  $('dpiSel').value = String(state.page.dpi); $('marginInput').value = state.page.margin;
  var uf2 = unitFactorToMm();
  $('customWInput').value = fmtUnit(state.page.customW / uf2); $('customHInput').value = fmtUnit(state.page.customH / uf2);
  $('layoutSel').value = state.layout.mode; $('colsInput').value = state.layout.cols;
  $('rowsInput').value = state.layout.rows; $('gapInput').value = state.layout.gap;
  $('passportSizeSel').value = state.layout.passport; $('fillModeSel').value = state.layout.fill;
  togglePageOpts();
}
function togglePageOpts() {
  $('customWrap').hidden = state.page.size !== 'Custom';
  $('gridOpts').hidden = state.layout.mode !== 'grid';
  $('passportOpts').hidden = state.layout.mode !== 'passport';
}
function unitFactorToMm() {
  var u = ($('unitSel') ? $('unitSel').value : 'mm');
  if (u === 'cm') return 10;
  if (u === 'inch') return 25.4;
  if (u === 'px') return 25.4 / Math.max(1, num($('dpiSel') ? $('dpiSel').value : 300, 300));
  return 1;
}
function fmtUnit(v) { return String(Math.round(v * 100) / 100); }
function convertCustomInputs(oldFactor, newFactor) {
  if (oldFactor === newFactor) return;
  var w = num($('customWInput').value, 0), h = num($('customHInput').value, 0);
  $('customWInput').value = fmtUnit(w * oldFactor / newFactor);
  $('customHInput').value = fmtUnit(h * oldFactor / newFactor);
}
function readPageControls() {
  state.page.size = $('pageSizeSel').value; state.page.orient = $('orientSel').value;
  state.page.dpi = num($('dpiSel').value, 300); state.page.margin = num($('marginInput').value, 10);
  var uf = unitFactorToMm();
  state.page.customW = num($('customWInput').value, 210) * uf; state.page.customH = num($('customHInput').value, 297) * uf;
  state.layout.mode = $('layoutSel').value; state.layout.cols = num($('colsInput').value, 2);
  state.layout.rows = num($('rowsInput').value, 2); state.layout.gap = num($('gapInput').value, 4);
  state.layout.passport = $('passportSizeSel').value; state.layout.fill = $('fillModeSel').value;
  togglePageOpts();
}

/* ---------- image list ---------- */
function renderImgList() {
  var box = $('imgList'); box.innerHTML = '';
  state.images.forEach(function (im) {
    var row = document.createElement('div');
    row.className = 'img-row' + (im.id === state.activeId ? ' active' : '');
    row.innerHTML = '<img alt=""><span class="nm"></span><button type="button" data-move="-1" title="Upar lao">↑</button><button type="button" data-move="1" title="Neeche bhejo">↓</button><button type="button" data-del="1">✕</button>';
    row.querySelector('img').src = im.url;
    row.querySelector('.nm').textContent = im.name;
    row.addEventListener('click', function () { state.activeId = im.id; renderImgList(); syncControls(); renderPreview(); });
    row.querySelectorAll('[data-move]').forEach(function (btn) {
      btn.addEventListener('click', function (e) {
        e.stopPropagation();
        var idx = state.images.indexOf(im);
        var target = idx + parseInt(btn.dataset.move, 10);
        if (idx < 0 || target < 0 || target >= state.images.length) return;
        snapshot();
        var tmp = state.images[idx];
        state.images[idx] = state.images[target];
        state.images[target] = tmp;
        renderImgList();
        renderPreview();
      });
    });
    row.querySelector('[data-del]').addEventListener('click', function (e) {
      e.stopPropagation(); snapshot();
      state.images = state.images.filter(function (x) { return x.id !== im.id; });
      if (state.activeId === im.id) state.activeId = state.images.length ? state.images[0].id : null;
      renderImgList(); syncControls(); renderPreview();
    });
    box.appendChild(row);
  });
  if (!state.images.length) box.innerHTML = '<p class="hint">Abhi koi photo nahi hai.</p>';
}
function addImageBlob(blob, name, done) {
  var url = URL.createObjectURL(blob);
  var img = new Image();
  img.onload = function () {
    snapshot();
    var im = { id: 'img' + (++imgSeq) + Date.now(), name: name || 'photo', url: url, img: img, item: defaultItem(), _key: '', _canvas: null };
    state.images.push(im); state.activeId = im.id;
    renderImgList(); syncControls(); renderPreview();
    setStatus('Photo add ho gayi: ' + im.name);
    if (done) done(im);
  };
  img.onerror = function () { setStatus('Ye photo open nahi ho payi. JPG/PNG/WebP try karo.'); if (done) done(null); };
  img.src = url;
}
function openFiles(files) {
  var all = Array.prototype.slice.call(files || []);
  var images = all.filter(function (f) { return f.type.indexOf('image/') === 0; });
  var pdfs = all.filter(function (f) { return f.type === 'application/pdf' || /\.pdf$/i.test(f.name); });
  if (!images.length && !pdfs.length) { setStatus('Sirf image ya PDF files open hoti hain.'); return; }
  images.forEach(function (f) { addImageBlob(f, f.name); });
  pdfs.forEach(function (f) { importPdfFile(f); });
}
async function importPdfFile(file) {
  try {
    setStatus('PDF pages bana raha hoon: ' + file.name);
    var resp = await fetch('/api/v1/pdf-render', { method: 'POST', headers: authHeaders(), body: file });
    var text = await resp.text();
    var data = null;
    try { data = JSON.parse(text); } catch (e) { data = null; }
    if (!resp.ok) throw new Error((data && data.error) || ('HTTP ' + resp.status));
    var pages = data.pages || [];
    for (var i = 0; i < pages.length; i++) {
      var pr = await fetch('/api/v1/pdf-render/' + data.id + '/' + pages[i].index + '.png', { headers: authHeaders() });
      if (!pr.ok) throw new Error('page ' + (i + 1) + ' nahi mila');
      var blob = await pr.blob();
      addImageBlob(blob, file.name.replace(/\.pdf$/i, '') + ' p' + (i + 1));
    }
    setStatus('PDF ke ' + pages.length + ' pages merge ho gaye. Order upar-neeche buttons se badlo.');
  } catch (e) { setStatus('PDF import fail: ' + e.message); }
}

/* ---------- pointer tools ---------- */
function canvasFrac(e) {
  var rect = $('pageCanvas').getBoundingClientRect();
  return { x: (e.clientX - rect.left) / rect.width, y: (e.clientY - rect.top) / rect.height };
}
function hitText(p) {
  for (var i = state.texts.length - 1; i >= 0; i--) {
    var t = state.texts[i];
    if (Math.abs(p.x - t.x) < 0.09 && Math.abs(p.y - t.y) < 0.05) return i;
  }
  return -1;
}
function setupPointer() {
  var c = $('pageCanvas');
  c.addEventListener('pointerdown', function (e) {
    var p = canvasFrac(e); c.setPointerCapture(e.pointerId);
    if (state.tool === 'crop' || state.tool === 'shape') { draft = { x0: p.x, y0: p.y, x1: p.x, y1: p.y }; return; }
    var idx = hitText(p);
    if (idx >= 0) { snapshot(); dragText = idx; state.selText = idx; renderTextList(); renderPreview(); }
    else if (state.tool === 'text' && state.selText >= 0) {
      snapshot();
      state.texts[state.selText].x = p.x; state.texts[state.selText].y = p.y; renderPreview();
    }
  });
  c.addEventListener('pointermove', function (e) {
    var p = canvasFrac(e);
    if (draft) { draft.x1 = p.x; draft.y1 = p.y; renderPreview(); }
    else if (dragText >= 0) { state.texts[dragText].x = p.x; state.texts[dragText].y = p.y; renderPreview(); }
  });
  c.addEventListener('pointerup', function (e) {
    if (dragText >= 0) { dragText = -1; return; }
    if (!draft) return;
    var d = {
      x0: Math.min(draft.x0, draft.x1), y0: Math.min(draft.y0, draft.y1),
      x1: Math.max(draft.x0, draft.x1), y1: Math.max(draft.y0, draft.y1)
    };
    draft = null;
    if (d.x1 - d.x0 < 0.01 || d.y1 - d.y0 < 0.01) { renderPreview(); return; }
    if (state.tool === 'shape') {
      snapshot();
      state.shapes.push({ type: $('shapeType').value, x: d.x0, y: d.y0, w: d.x1 - d.x0, h: d.y1 - d.y0, color: $('shapeColor').value, widthMm: num($('shapeWidth').value, 0.8), fill: $('shapeFill').checked });
      renderShapeList(); renderPreview(); setStatus('Shape ban gaya.'); return;
    }
    // crop: map page fractions into the active photo's slot fractions
    var im = activeImage(); if (!im) { renderPreview(); return; }
    var pm = pageMm(), slot = null, i;
    for (i = 0; i < lastSlots.length; i++) if (lastSlots[i].item === im) { slot = lastSlots[i]; break; }
    if (!slot) { setStatus('Active photo page par nahi hai — layout check karo.'); renderPreview(); return; }
    var sx = slot.x / pm.w, sy = slot.y / pm.h, sw = slot.w / pm.w, sh = slot.h / pm.h;
    var fx0 = clamp01((d.x0 - sx) / sw), fy0 = clamp01((d.y0 - sy) / sh);
    var fx1 = clamp01((d.x1 - sx) / sw), fy1 = clamp01((d.y1 - sy) / sh);
    if (fx1 - fx0 < 0.03 || fy1 - fy0 < 0.03) { setStatus('Crop bahut chhota hai.'); renderPreview(); return; }
    snapshot();
    im.item.crop = { x: fx0, y: fy0, w: fx1 - fx0, h: fy1 - fy0 };
    renderPreview(); setStatus('Crop lag gaya. Undo se wapas ho jayega.');
  });
}
function clamp01(v) { return v < 0 ? 0 : (v > 1 ? 1 : v); }

/* ---------- text / shape lists ---------- */
function renderTextList() {
  var box = $('textList'); box.innerHTML = '';
  state.texts.forEach(function (t, i) {
    var row = document.createElement('div'); row.className = 'list-row';
    row.innerHTML = '<span class="grow"></span><button type="button">✕</button>';
    row.querySelector('.grow').textContent = '"' + t.text + '" ' + t.sizeMm + 'mm';
    if (i === state.selText) row.style.borderColor = '#2b7de0';
    row.addEventListener('click', function () { state.selText = i; renderTextList(); renderPreview(); });
    row.querySelector('button').addEventListener('click', function (e) {
      e.stopPropagation(); snapshot(); state.texts.splice(i, 1);
      if (state.selText >= state.texts.length) state.selText = state.texts.length - 1;
      renderTextList(); renderPreview();
    });
    box.appendChild(row);
  });
}
function renderShapeList() {
  var box = $('shapeList'); box.innerHTML = '';
  state.shapes.forEach(function (s, i) {
    var row = document.createElement('div'); row.className = 'list-row';
    row.innerHTML = '<span class="grow"></span><button type="button">✕</button>';
    row.querySelector('.grow').textContent = (s.type === 'ellipse' ? 'Ellipse' : 'Rectangle') + ' ' + s.color;
    row.querySelector('button').addEventListener('click', function () {
      snapshot(); state.shapes.splice(i, 1); renderShapeList(); renderPreview();
    });
    box.appendChild(row);
  });
}

/* ---------- export / PDF ---------- */
function renderFullCanvas() {
  var pm = pageMm();
  var W = Math.round(pm.w / 25.4 * state.page.dpi);
  if (W > 7000) W = 7000;
  if (W < 10) W = 10;
  var c = document.createElement('canvas'); c.width = W;
  drawPageTo(c, false);
  return c;
}
function canvasBlob(canvas, type, quality) {
  return new Promise(function (resolve, reject) {
    canvas.toBlob(function (b) { b ? resolve(b) : reject(new Error('Export image nahi bana.')); }, type, quality);
  });
}
async function jpegForPage(canvas) {
  var targetKB = num($('targetKbInput').value, 0);
  var q = num($('expQualityRange').value, 92) / 100;
  if (!(targetKB > 0)) return { blob: await canvasBlob(canvas, 'image/jpeg', q), quality: q };
  var target = targetKB * 1024, lo = 0.05, hi = 0.98, best = null, bestBlob = null, i, b, qq;
  for (i = 0; i < 9; i++) {
    qq = (lo + hi) / 2;
    b = await canvasBlob(canvas, 'image/jpeg', qq);
    var diff = Math.abs(b.size - target);
    if (!best || diff < best) { best = diff; bestBlob = b; best.q = qq; }
    if (b.size > target) hi = qq; else lo = qq;
    if (diff <= target * 0.1) break;
  }
  bestBlob._quality = best.q;
  return { blob: bestBlob, quality: best.q };
}
function pdfNum(v) { var r = Math.round(v * 1000) / 1000; return String(Object.is(r, -0) ? 0 : r); }
function pdfEsc(s) { return String(s || '').replace(/\\/g, '\\\\').replace(/\(/g, '\\(').replace(/\)/g, '\\)'); }
function buildPdf(jpeg, imgW, imgH, pageWPt, pageHPt, title) {
  var enc = new TextEncoder();
  function u(s) { return enc.encode(s); }
  var content = u('q\n' + pdfNum(pageWPt) + ' 0 0 ' + pdfNum(pageHPt) + ' 0 0 cm\n/Im0 Do\nQ\n');
  var safeTitle = pdfEsc((title || 'DocStudio').slice(0, 120));
  var chunks = [], length = 0, offsets = [0];
  function push(x) { var b = typeof x === 'string' ? u(x) : x; chunks.push(b); length += b.length; }
  function obj(id, body) { offsets[id] = length; push(id + ' 0 obj\n'); push(body); push('endobj\n'); }
  push(new Uint8Array([0x25, 0x50, 0x44, 0x46, 0x2d, 0x31, 0x2e, 0x34, 0x0a, 0x25, 0xe2, 0xe3, 0xcf, 0xd3, 0x0a]));
  obj(1, '<< /Type /Catalog /Pages 2 0 R >>\n');
  obj(2, '<< /Type /Pages /Kids [3 0 R] /Count 1 >>\n');
  obj(3, '<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ' + pdfNum(pageWPt) + ' ' + pdfNum(pageHPt) + '] /Resources << /XObject << /Im0 4 0 R >> >> /Contents 5 0 R >>\n');
  offsets[4] = length; push('4 0 obj\n<< /Type /XObject /Subtype /Image /Width ' + imgW + ' /Height ' + imgH + ' /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ' + jpeg.length + ' >>\nstream\n'); push(jpeg); push('\nendstream\nendobj\n');
  offsets[5] = length; push('5 0 obj\n<< /Length ' + content.length + ' >>\nstream\n'); push(content); push('\nendstream\nendobj\n');
  obj(6, '<< /Title (' + safeTitle + ') /Producer (DocStudio PC Editor) /Creator (DocStudio PC Editor) >>\n');
  var xo = length;
  push('xref\n0 7\n0000000000 65535 f \n');
  for (var id = 1; id <= 6; id++) push(String(offsets[id]).padStart(10, '0') + ' 00000 n \n');
  push('trailer\n<< /Size 7 /Root 1 0 R /Info 6 0 R >>\nstartxref\n' + xo + '\n%%EOF\n');
  var out = new Uint8Array(length), off = 0;
  chunks.forEach(function (c) { out.set(c, off); off += c.length; });
  return out;
}
async function makePdfBlob() {
  var canvas = renderFullCanvas();
  var r = await jpegForPage(canvas);
  var jpeg = new Uint8Array(await r.blob.arrayBuffer());
  var pm = pageMm();
  var bytes = buildPdf(jpeg, canvas.width, canvas.height, pm.w * 72 / 25.4, pm.h * 72 / 25.4, 'DocStudio Document');
  return new Blob([bytes], { type: 'application/pdf' });
}
function downloadBlob(blob, name) {
  var url = URL.createObjectURL(blob);
  var a = document.createElement('a'); a.href = url; a.download = name; a.click();
  setTimeout(function () { URL.revokeObjectURL(url); }, 4000);
}
async function doDownloadOriginal() {
  try {
    var im = activeImage();
    if (!im) { setStatus('Pehle photo open karo.'); return; }
    var canvas = transformedCanvas(im);
    if (!canvas) { setStatus('Photo render nahi ho payi.'); return; }
    var fmt = $('expFormatSel').value;
    var base = im.name.replace(/\.[^.]+$/, '') || 'docstudio';
    if (fmt === 'pdf') {
      var r = await jpegForPage(canvas);
      var jpeg = new Uint8Array(await r.blob.arrayBuffer());
      var dpi = Math.max(1, state.page.dpi);
      var bytes = buildPdf(jpeg, canvas.width, canvas.height, canvas.width / dpi * 72, canvas.height / dpi * 72, base);
      downloadBlob(new Blob([bytes], { type: 'application/pdf' }), base + '-original.pdf');
      setStatus('Original size PDF download ho gaya (' + canvas.width + 'x' + canvas.height + ' px).');
      return;
    }
    var blob;
    if (fmt === 'jpg') blob = (await jpegForPage(canvas)).blob;
    else if (fmt === 'webp') blob = await canvasBlob(canvas, 'image/webp', num($('expQualityRange').value, 92) / 100);
    else blob = await canvasBlob(canvas, 'image/png', undefined);
    downloadBlob(blob, base + '-original.' + fmt);
    setStatus('Original size download ho gaya (' + canvas.width + 'x' + canvas.height + ' px, ' + Math.round(blob.size / 1024) + ' KB).');
  } catch (e) { setStatus('Original export fail: ' + e.message); }
}
async function doDownload() {
  try {
    var fmt = $('expFormatSel').value;
    var base = 'docstudio';
    var im = activeImage(); if (im) base = im.name.replace(/\.[^.]+$/, '') || base;
    if (fmt === 'pdf') { downloadBlob(await makePdfBlob(), base + '.pdf'); setStatus('PDF download ho gaya.'); }
    else {
      var canvas = renderFullCanvas();
      var blob;
      if (fmt === 'jpg') blob = (await jpegForPage(canvas)).blob;
      else if (fmt === 'webp') blob = await canvasBlob(canvas, 'image/webp', num($('expQualityRange').value, 92) / 100);
      else blob = await canvasBlob(canvas, 'image/png', undefined);
      downloadBlob(blob, base + '.' + fmt);
      setStatus('Download ho gaya (' + fmt.toUpperCase() + ', ' + Math.round(blob.size / 1024) + ' KB).');
    }
  } catch (e) { setStatus('Export fail: ' + e.message); }
}

/* ---------- agent API ---------- */
function getToken() {
  var t = $('tokenInput').value.trim();
  if (!t) { try { t = sessionStorage.getItem('docstudioToken') || ''; } catch (e) { t = ''; } }
  return t;
}
function authHeaders(extra) {
  var h = extra || {};
  var t = getToken(); if (t) h['X-DocStudio-Token'] = t;
  return h;
}
async function apiJson(path, opts) {
  opts = opts || {};
  opts.headers = authHeaders(opts.headers || {});
  var resp = await fetch(path, opts);
  var text = await resp.text();
  var data = null;
  try { data = JSON.parse(text); } catch (e) { data = null; }
  if (!resp.ok) throw new Error((data && data.error) || ('HTTP ' + resp.status));
  return data || {};
}
async function loadPrinters() {
  var data = await apiJson('/api/v1/printers');
  var sel = $('printerSel'); sel.innerHTML = '<option value="">Auto printer</option>';
  (data.printers || []).forEach(function (p) {
    var o = document.createElement('option'); o.value = p.name;
    o.textContent = p.name + (p.isDefault ? ' (default)' : '');
    sel.appendChild(o);
  });
  var want = data.saved || data.default || '';
  if (want) sel.value = want;
  $('connStatus').textContent = 'Connected — ' + (data.printers || []).length + ' printer mile.';
}
async function loadJobs() {
  var data = await apiJson('/api/v1/jobs');
  var box = $('jobsList'); box.innerHTML = '';
  var jobs = (data.jobs || []).slice().reverse().slice(0, 12);
  if (!jobs.length) { box.innerHTML = '<p class="hint">Koi job nahi hai.</p>'; return; }
  jobs.forEach(function (j) {
    var row = document.createElement('div'); row.className = 'list-row';
    row.innerHTML = '<span class="grow"></span><span class="muted"></span>';
    row.querySelector('.grow').textContent = j.title || j.fileName || j.id;
    row.querySelector('.muted').textContent = j.status || '';
    box.appendChild(row);
  });
}
function inboxName(it) { return it.fileName || it.title || it.name || it.id || 'file'; }
function inboxIsPdf(it, blob) {
  var ct = (blob && blob.type) || it.contentType || '';
  return ct.indexOf('pdf') >= 0 || /\.pdf$/i.test(inboxName(it));
}
async function loadInbox() {
  var data = await apiJson('/api/v1/inbox');
  var box = $('inboxList'); box.innerHTML = '';
  if (!data.configured) { box.innerHTML = '<p class="hint">Relay is PC par configure nahi hai.</p>'; return; }
  var items = data.items || [];
  if (!items.length) { box.innerHTML = '<p class="hint">Received files khaali hain.</p>'; return; }
  items.forEach(function (it) {
    var row = document.createElement('div'); row.className = 'list-row';
    row.innerHTML = '<span class="grow"></span><button type="button" data-act="load">Editor me kholo</button><button type="button" data-act="print">Print</button><button type="button" data-act="del">Delete</button>';
    row.querySelector('.grow').textContent = inboxName(it);
    row.addEventListener('click', function (e) {
      var act = e.target && e.target.dataset ? e.target.dataset.act : '';
      if (!act) return;
      if (act === 'del') deleteInbox(it);
      else loadInboxItem(it, act === 'print' ? 'print' : 'load');
    });
    box.appendChild(row);
  });
}
async function fetchInboxBlob(it) {
  var resp = await fetch('/api/v1/inbox/' + encodeURIComponent(it.id) + '/file', { headers: authHeaders() });
  if (!resp.ok) throw new Error('File download fail (HTTP ' + resp.status + ')');
  return resp.blob();
}
async function printBlob(blob, name) {
  var fd = new FormData();
  fd.append('file', blob, name);
  fd.append('title', name.replace(/\.pdf$/i, ''));
  fd.append('printer', $('printerSel').value || '');
  fd.append('copies', String(Math.max(1, num($('copiesInput').value, 1) | 0)));
  fd.append('color', $('colorChk').checked ? 'true' : 'false');
  fd.append('duplex', $('duplexChk').checked ? 'true' : 'false');
  fd.append('paper', $('paperSel').value || '');
  fd.append('source', 'pc-editor');
  fd.append('filename', name);
  var data = await apiJson('/api/v1/jobs', { method: 'POST', body: fd });
  var job = data.job || {};
  $('printStatus').textContent = 'Job ' + job.status + ' ' + (job.id || '');
  loadJobs();
  return job;
}
async function loadInboxItem(it, mode) {
  try {
    setStatus('Received file laa raha hoon…');
    var blob = await fetchInboxBlob(it);
    if (mode === 'print') {
      if (!inboxIsPdf(it, blob)) { setStatus('Ye PDF nahi hai — pehle "Editor me kholo", adjust karke Print karo.'); return; }
      $('printStatus').textContent = 'Print bhej raha hoon…';
      var job = await printBlob(blob, inboxName(it));
      setStatus('Print job bhej diya (' + (job.status || 'queued') + ').');
      return;
    }
    if (blob.type.indexOf('image/') === 0) addImageBlob(blob, inboxName(it));
    else setStatus('Ye image nahi hai — PDF hai to "Print" dabao.');
  } catch (e) { setStatus('Received file fail: ' + e.message); }
}
async function deleteInbox(it) {
  if (!window.confirm('Received file delete kar dein?')) return;
  try {
    await apiJson('/api/v1/inbox/' + encodeURIComponent(it.id), { method: 'DELETE' });
    setStatus('Received file delete ho gayi.'); loadInbox();
  } catch (e) { setStatus('Delete fail: ' + e.message); }
}
async function doPrint() {
  try {
    if (!getToken()) { $('printStatus').textContent = 'Pehle token daalo aur Connect karo.'; return; }
    $('printStatus').textContent = 'PDF bana raha hoon…';
    var pdf = await makePdfBlob();
    var im = activeImage();
    var name = ((im ? im.name.replace(/\.[^.]+$/, '') : 'docstudio') || 'docstudio') + '.pdf';
    var job = await printBlob(pdf, name);
    $('printStatus').textContent = 'Print queue me: ' + (job.status || 'queued');
    setStatus('Print job ' + job.id + ' — ' + job.status);
    for (var i = 0; i < 6 && job.id; i++) {
      await new Promise(function (r) { setTimeout(r, 1500); });
      try {
        var d = await apiJson('/api/v1/jobs/' + encodeURIComponent(job.id));
        job = d.job || job;
        $('printStatus').textContent = 'Status: ' + job.status;
        if (job.status === 'done' || job.status === 'failed' || job.status === 'cancelled') break;
      } catch (e) { break; }
    }
    loadJobs();
  } catch (e) { $('printStatus').textContent = 'Print fail: ' + e.message; }
}

/* ---------- wiring ---------- */
function bindRange(id, valId, prop) {
  var el = $(id);
  el.addEventListener('input', function () {
    var im = activeImage(); if (!im) return;
    if (!el._snapped) { snapshot(); el._snapped = true; }
    im.item[prop] = parseFloat(el.value);
    $(valId).textContent = el.value;
    renderPreview();
  });
  el.addEventListener('change', function () { el._snapped = false; });
}
function init() {
  try { var t = sessionStorage.getItem('docstudioToken'); if (t) $('tokenInput').value = t; } catch (e) {}
  $('saveTokenBtn').addEventListener('click', function () {
    try { sessionStorage.setItem('docstudioToken', $('tokenInput').value.trim()); } catch (e) {}
    setStatus('Token is session ke liye save ho gaya.');
  });
  $('connectBtn').addEventListener('click', async function () {
    try { sessionStorage.setItem('docstudioToken', $('tokenInput').value.trim()); } catch (e) {}
    try { await loadPrinters(); await loadInbox().catch(function () {}); await loadJobs().catch(function () {}); }
    catch (e) { $('connStatus').textContent = 'Connect fail: ' + e.message; }
  });
  $('fileInput').addEventListener('change', function (e) { openFiles(e.target.files); e.target.value = ''; });
  $('openBtn').addEventListener('click', function () { $('fileInput').click(); });
  $('removeImgBtn').addEventListener('click', function () {
    var im = activeImage(); if (!im) return;
    snapshot();
    state.images = state.images.filter(function (x) { return x.id !== im.id; });
    state.activeId = state.images.length ? state.images[0].id : null;
    renderImgList(); syncControls(); renderPreview();
  });
  var wrap = $('canvasWrap');
  wrap.addEventListener('dragover', function (e) { e.preventDefault(); });
  wrap.addEventListener('drop', function (e) { e.preventDefault(); openFiles(e.dataTransfer.files); });

  document.querySelectorAll('.tool-btn').forEach(function (b) {
    b.addEventListener('click', function () {
      document.querySelectorAll('.tool-btn').forEach(function (x) { x.classList.remove('active'); });
      b.classList.add('active'); state.tool = b.dataset.tool;
    });
  });
  $('undoBtn').addEventListener('click', undo);

  $('rotLBtn').addEventListener('click', function () { var im = activeImage(); if (im) { snapshot(); im.item.rot -= 90; renderPreview(); } });
  $('rotRBtn').addEventListener('click', function () { var im = activeImage(); if (im) { snapshot(); im.item.rot += 90; renderPreview(); } });
  $('flipHBtn').addEventListener('click', function () { var im = activeImage(); if (im) { snapshot(); im.item.flipH = !im.item.flipH; renderPreview(); } });
  $('flipVBtn').addEventListener('click', function () { var im = activeImage(); if (im) { snapshot(); im.item.flipV = !im.item.flipV; renderPreview(); } });

  bindRange('brightRange', 'brightVal', 'bright');
  bindRange('contrastRange', 'contrastVal', 'contrast');
  bindRange('satRange', 'satVal', 'sat');
  bindRange('blurRange', 'blurVal', 'blur');
  $('grayChk').addEventListener('change', function () { var im = activeImage(); if (im) { snapshot(); im.item.gray = $('grayChk').checked; renderPreview(); } });
  $('resetAdjBtn').addEventListener('click', function () {
    var im = activeImage(); if (!im) return; snapshot();
    im.item.bright = 100; im.item.contrast = 100; im.item.sat = 100; im.item.blur = 0; im.item.gray = false;
    syncControls(); renderPreview();
  });

  document.querySelectorAll('.aspect-btn').forEach(function (b) {
    b.addEventListener('click', function () {
      var im = activeImage(); if (!im) { setStatus('Pehle photo open karo.'); return; }
      var A = parseFloat(b.dataset.aspect); if (!(A > 0)) return;
      var sw = im.img.naturalWidth || im.img.width, sh = im.img.naturalHeight || im.img.height;
      if (!sw || !sh) return;
      var cw, ch;
      if (sw / sh > A) { ch = sh; cw = sh * A; } else { cw = sw; ch = sw / A; }
      snapshot();
      im.item.crop = { x: (1 - cw / sw) / 2, y: (1 - ch / sh) / 2, w: cw / sw, h: ch / sh };
      renderPreview(); setStatus('Crop preset lag gaya: ' + b.textContent.trim());
    });
  });
  $('clearCropBtn').addEventListener('click', function () { var im = activeImage(); if (im) { snapshot(); im.item.crop = null; renderPreview(); } });

  $('addTextBtn').addEventListener('click', function () {
    var v = $('textInput').value.trim(); if (!v) { setStatus('Text likho pehle.'); return; }
    snapshot();
    state.texts.push({ text: v.slice(0, 60), x: 0.5, y: 0.5, sizeMm: num($('textSize').value, 10), color: $('textColor').value });
    state.selText = state.texts.length - 1;
    renderTextList(); renderPreview(); setStatus('Text add — preview par drag karke sahi jagah rakho.');
  });

  var lastUnitFactor = 1;
  var unitSelEl = $('unitSel');
  if (unitSelEl) unitSelEl.addEventListener('change', function () {
    var nf = unitFactorToMm();
    convertCustomInputs(lastUnitFactor, nf);
    lastUnitFactor = nf;
    readPageControls(); renderPreview();
  });
  ['pageSizeSel', 'orientSel', 'dpiSel', 'marginInput', 'customWInput', 'customHInput', 'layoutSel', 'colsInput', 'rowsInput', 'gapInput', 'passportSizeSel', 'fillModeSel'].forEach(function (id) {
    $(id).addEventListener('change', function () { readPageControls(); renderPreview(); });
    $(id).addEventListener('input', function () { readPageControls(); renderPreview(); });
  });

  $('expQualityRange').addEventListener('input', function () { $('expQualityVal').textContent = this.value; });
  $('downloadBtn').addEventListener('click', doDownload);
  $('downloadOriginalBtn').addEventListener('click', doDownloadOriginal);
  $('pairQrBtn').addEventListener('click', async function () {
    try {
      if (!getToken()) { setStatus('Pehle token daalo aur Connect karo.'); return; }
      var info = await apiJson('/api/v1/pairing-code');
      var resp = await fetch('/api/v1/pair-qr.png', { headers: authHeaders() });
      if (!resp.ok) throw new Error('QR nahi mila (HTTP ' + resp.status + ')');
      var blob = await resp.blob();
      var img = $('pairQrImg');
      img.src = URL.createObjectURL(blob);
      img.hidden = false;
      $('pairCodeText').textContent = info.payload;
      setStatus('Mobile pairing QR ready hai — phone se photo lekar connect karo.');
    } catch (e) { setStatus('Pairing QR fail: ' + e.message); }
  });
  $('refreshPrintersBtn').addEventListener('click', function () { loadPrinters().catch(function (e) { $('printStatus').textContent = e.message; }); });
  $('refreshInboxBtn').addEventListener('click', function () { loadInbox().catch(function (e) { setStatus(e.message); }); });
  $('refreshJobsBtn').addEventListener('click', function () { loadJobs().catch(function (e) { setStatus(e.message); }); });
  $('printBtn').addEventListener('click', doPrint);

  setupPointer();
  togglePageOpts(); renderImgList(); renderTextList(); renderShapeList(); syncControls(); renderPreview();
  if (getToken()) loadPrinters().catch(function () {});
}
document.addEventListener('DOMContentLoaded', init);
