'use strict';
// Arc-Sim browser mode: the desktop window rebuilt in the page, tab for tab, talking to com.arc.sim.web.WebServer.
// Each tab below follows the matching Swing builder (ArcSimGui.buildFullSweepTab and friends, RocketBuilderPanel,
// LibraryPanel, DataViewerPanel) so the two stay the same; the rocket previews are the app's own RocketPreviewPanel,
// drawn on the server.

// ================================================================== basics
const $ = (id) => document.getElementById(id);
function el(tag, attrs = {}, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v === undefined || v === null || v === false) continue;
    if (k === 'class') e.className = v;
    else if (k === 'style' && typeof v === 'object') Object.assign(e.style, v);
    else if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
    else if (k === 'html') e.innerHTML = v;
    else e.setAttribute(k, v === true ? '' : v);
  }
  for (const k of kids.flat()) if (k !== null && k !== undefined && k !== false) e.append(k.nodeType ? k : document.createTextNode(String(k)));
  return e;
}
const q = (o) => Object.entries(o).filter(([, v]) => v !== '' && v !== null && v !== undefined)
  .map(([k, v]) => encodeURIComponent(k) + '=' + encodeURIComponent(v)).join('&');
const store = {
  get: (k, d) => { try { const v = localStorage.getItem('arcsim.' + k); return v === null ? d : JSON.parse(v); } catch { return d; } },
  set: (k, v) => { try { localStorage.setItem('arcsim.' + k, JSON.stringify(v)); } catch { /* private mode */ } },
};
const fmt = (v, d = 2) => (v === null || v === undefined || Number.isNaN(v)) ? '-' : (typeof v === 'number' ? v.toFixed(d) : String(v));
const grp = (n) => Number(n).toLocaleString('en-US');
const S = { info: null, lib: null, rocket: null, sel: null };

async function api(path, opts = {}) {
  const o = { method: opts.method || (opts.body !== undefined ? 'POST' : 'GET'), headers: {} };
  // Lets the host's Hosting tab show which tab each visitor is on.
  if (MainTabs && MainTabs.current) o.headers['X-ArcSim-Tab'] = MainTabs.current();
  if (opts.body !== undefined) {
    if (opts.raw) { o.body = opts.body; o.headers['Content-Type'] = 'application/octet-stream'; }
    else { o.body = JSON.stringify(opts.body); o.headers['Content-Type'] = 'application/json'; }
  }
  const r = await fetch(path, o);
  if (r.status === 401 && S.info && S.info.remote) signedOut(r);
  const type = r.headers.get('Content-Type') || '';
  if (!type.includes('json')) { if (!r.ok) throw new Error('HTTP ' + r.status); return r; }
  const j = await r.json();
  if (!r.ok) {
    const err = new Error(j.error || ('HTTP ' + r.status));
    err.shown = true;
    if (!opts.quiet) D.message('Error', j.error || ('HTTP ' + r.status), 'err');
    throw err;
  }
  return j;
}
/** The host kicked this user or stopped hosting: say so once, then go back to the sign-in page. */
let signingOut = false;
async function signedOut(r) {
  if (signingOut) return;
  signingOut = true;
  let msg = 'You were signed out.';
  try { msg = (await r.clone().json()).error || msg; } catch { /* not json */ }
  await D.message('Signed out', msg, 'warn');
  location.href = '/';
}
function download(path) { const a = el('a', { href: path, download: '' }); document.body.append(a); a.click(); a.remove(); }
/** What the window would print to its Log shows briefly in the status bar instead; warnings get a message box. */
let statusTimer = null;
function logLine(s) {
  const t = String(s).trim();
  if (/^WARNING/.test(t)) { D.message('Warning', t.replace(/^WARNING:?\s*/, ''), 'warn'); return; }
  const st = $('status');
  if (!st) return;
  st.textContent = t.length > 160 ? t.slice(0, 157) + '...' : t;
  st.title = t;
  clearTimeout(statusTimer);
  statusTimer = setTimeout(() => { st.textContent = ' '; st.title = ''; }, 8000);
}

// ================================================================== Metal widgets
const W = {
  button(text, onclick, opts = {}) {
    const b = el('button', { class: 'btn' + (opts.primary ? ' primary' : '') + (opts.cls ? ' ' + opts.cls : ''), title: opts.tip, type: 'button' }, text);
    if (onclick) b.addEventListener('click', (e) => { if (!b.disabled) onclick(e); });
    if (opts.disabled) b.disabled = true;
    return b;
  },
  tf(cols, value = '', opts = {}) {
    const i = el('input', { class: 'tf' + (opts.num ? ' num' : ''), type: opts.type || 'text', value, spellcheck: 'false', autocomplete: opts.type === 'password' ? 'new-password' : 'off' });
    if (cols) i.style.width = (cols * 7 + 10) + 'px';
    if (opts.grow) i.style.width = '100%';
    return i;
  },
  /** JSpinner with a SpinnerNumberModel. */
  spin(value, min, max, step, opts = {}) {
    const dec = opts.decimals ?? (Number.isInteger(step) && Number.isInteger(value) ? 0 : 3);
    const box = el('span', { class: 'spin' });
    const inp = el('input', { type: 'text', spellcheck: 'false' });
    const up = el('b', { class: 'up' }), dn = el('b', { class: 'dn' });
    box.append(inp, el('span', { class: 'arrows' }, up, dn));
    box.style.width = (opts.width || 80) + 'px';
    let v = value;
    const show = () => { inp.value = Number(v).toLocaleString('en-US', { maximumFractionDigits: dec, minimumFractionDigits: 0 }); };
    const set = (x, fire = true) => {
      if (Number.isNaN(x)) { show(); return; }
      x = Math.max(min, Math.min(max, x));
      x = dec === 0 ? Math.round(x) : x;
      const changed = x !== v; v = x; show();
      if (changed && fire) box.dispatchEvent(new Event('change'));
    };
    inp.addEventListener('change', () => set(parseFloat(inp.value.replace(/,/g, ''))));
    inp.addEventListener('keydown', (e) => { if (e.key === 'ArrowUp') { set(+(v + step).toFixed(10)); e.preventDefault(); } if (e.key === 'ArrowDown') { set(+(v - step).toFixed(10)); e.preventDefault(); } });
    const hold = (d) => (e) => {
      if (box.classList.contains('disabled')) return;
      e.preventDefault(); set(+(v + d).toFixed(10));
      let t = setTimeout(function rep() { set(+(v + d).toFixed(10)); t = setTimeout(rep, 60); }, 400);
      const stop = () => { clearTimeout(t); window.removeEventListener('mouseup', stop); };
      window.addEventListener('mouseup', stop);
    };
    up.addEventListener('mousedown', hold(step)); dn.addEventListener('mousedown', hold(-step));
    Object.defineProperty(box, 'value', { get: () => v, set: (x) => set(+x, false) });
    box.setValue = (x) => set(+x, true);
    box.setEnabled = (on) => { box.classList.toggle('disabled', !on); inp.disabled = !on; };
    show();
    return box;
  },
  /** JComboBox: items are strings or {value, label}. */
  combo(items, value, opts = {}) {
    const wrap = el('span', { class: 'combo' + (opts.cls ? ' ' + opts.cls : ''), title: opts.tip });
    const s = el('select');
    wrap.append(s);
    wrap.select = s;
    wrap.setItems = (list, val) => {
      s.innerHTML = '';
      for (const it of list) {
        const o = typeof it === 'object' ? it : { value: it, label: it };
        s.append(el('option', { value: o.value, selected: val !== undefined && String(o.value) === String(val) }, o.label));
      }
    };
    wrap.setItems(items, value);
    if (opts.width) wrap.style.width = opts.width + 'px';
    if (opts.grow) wrap.style.width = '100%';
    Object.defineProperty(wrap, 'value', { get: () => s.value, set: (x) => { s.value = x; } });
    Object.defineProperty(wrap, 'selectedIndex', { get: () => s.selectedIndex, set: (x) => { s.selectedIndex = x; } });
    wrap.setEnabled = (on) => { s.disabled = !on; wrap.classList.toggle('disabled', !on); };
    s.addEventListener('change', () => wrap.dispatchEvent(new Event('change')));
    return wrap;
  },
  cb(label, checked = false, opts = {}) {
    const i = el('input', { type: 'checkbox', checked });
    const l = el('label', { class: 'cb' + (opts.light ? ' light' : '') + (opts.radio ? ' radio' : ''), title: opts.tip }, i, label);
    if (opts.radio) { i.type = 'radio'; i.name = opts.radio; }
    Object.defineProperty(l, 'checked', { get: () => i.checked, set: (x) => { i.checked = !!x; } });
    l.input = i;
    l.setEnabled = (on) => { i.disabled = !on; l.classList.toggle('disabled', !on); };
    i.addEventListener('change', () => l.dispatchEvent(new Event('toggle')));
    return l;
  },
  label: (t, cls) => el('span', { class: cls }, t),
  hint: (html, wide) => el('div', { class: 'hint' + (wide ? ' wide' : ''), html }),
  flow: (...kids) => el('div', { class: 'flow' }, ...kids),
  /** A titled group (TitledBorder). */
  group(title, ...content) { return el('fieldset', { class: 'tb grp' }, el('legend', {}, title), el('div', { class: 'inner' }, ...content)); },
  titled(title, ...content) { return el('fieldset', { class: 'tb' }, el('legend', {}, title), ...content); },
  /** FormBuilder: label/field rows like the app's GridBagLayout forms. */
  form() {
    const f = el('div', { class: 'form' });
    f.row = (label, field) => { f.append(el('span', { class: 'lab' }, label || ''), field); return field; };
    f.full = (field) => { field.classList.add('full'); f.append(field); return field; };
    return f;
  },
  /** JTable with a row sorter. cols: [{name, w, align}] or names. */
  table(cols, opts = {}) {
    const wrap = el('div', { class: 'table' });
    const t = el('table', { class: 'jt' });
    const thead = el('thead'), tbody = el('tbody');
    t.append(thead, tbody); wrap.append(t);
    let rows = [], sortCol = -1, asc = true, selKey = null;
    const C = cols.map((c) => typeof c === 'string' ? { name: c } : c);
    const head = el('tr');
    C.forEach((c, i) => {
      const th = el('th', { style: c.w ? { width: c.w + 'px' } : {} }, c.name);
      th.addEventListener('click', () => { if (opts.sortable === false) return; asc = sortCol === i ? !asc : true; sortCol = i; render(); });
      head.append(th);
    });
    thead.append(head);
    const cell = (v, c) => {
      if (c.bool) return el('td', { class: 'c' }, el('span', { class: 'tick' + (v ? ' on' : '') }));
      const n = typeof v === 'number';
      return el('td', { class: c.align === 'left' ? '' : (c.align === 'right' || (n && c.align !== 'left') ? 'n' : '') , title: v === null || v === undefined ? '' : String(v) },
        v === null || v === undefined ? '' : (n && c.dec !== undefined ? v.toFixed(c.dec) : String(v)));
    };
    function render() {
      tbody.innerHTML = '';
      head.querySelectorAll('th').forEach((th, i) => th.textContent = C[i].name + (i === sortCol ? (asc ? ' ▲' : ' ▼') : ''));
      let rs = rows.slice();
      if (sortCol >= 0) rs.sort((a, b) => { const x = a.cells[sortCol], y = b.cells[sortCol]; const c = (typeof x === 'number' && typeof y === 'number') ? x - y : String(x ?? '').localeCompare(String(y ?? ''), undefined, { numeric: true }); return asc ? c : -c; });
      if (opts.filter) rs = rs.filter(opts.filter);
      const frag = document.createDocumentFragment();
      for (const r of rs) {
        const tr = el('tr', { class: (r.key !== undefined && r.key === selKey ? 'sel' : '') + (opts.highlight && opts.highlight(r) ? ' hl' : '') });
        r.cells.forEach((v, i) => tr.append(cell(v, C[i] || {})));
        tr.addEventListener('mousedown', () => { selKey = r.key; tbody.querySelectorAll('tr.sel').forEach((x) => x.classList.remove('sel')); tr.classList.add('sel'); if (opts.onSelect) opts.onSelect(r.item, r); });
        if (opts.onDblClick) tr.addEventListener('dblclick', () => opts.onDblClick(r.item, r));
        frag.append(tr);
      }
      tbody.append(frag);
      if (opts.onRender) opts.onRender(rs.length);
    }
    wrap.setRows = (rs) => { rows = rs.map((r, i) => ({ key: r.key ?? i, ...r })); if (!rows.some((r) => r.key === selKey)) selKey = null; render(); };
    wrap.selected = () => { const r = rows.find((x) => x.key === selKey); return r ? r.item : null; };
    wrap.refresh = render;
    wrap.setColumns = (cs) => { C.length = 0; cs.forEach((c) => C.push(typeof c === 'string' ? { name: c } : c)); head.innerHTML = ''; C.forEach((c, i) => { const th = el('th', {}, c.name); th.addEventListener('click', () => { asc = sortCol === i ? !asc : true; sortCol = i; render(); }); head.append(th); }); sortCol = -1; };
    return wrap;
  },
  /** JTabbedPane. pages: [[title, element], ...]. */
  tabs(pages, opts = {}) {
    const box = el('div', { class: 'tabs', id: opts.id });
    const strip = el('div', { class: 'tabstrip' }), body = el('div', { class: 'tabbody' });
    box.append(strip, body);
    const tabs = [];
    let current = 0;
    box.select = (i) => {
      current = i;
      tabs.forEach((t, j) => { t.tab.classList.toggle('sel', i === j); t.page.classList.toggle('sel', i === j); });
      if (opts.key) store.set(opts.key, i);
      if (tabs[i].onShow) tabs[i].onShow();
      if (opts.onChange) opts.onChange(i);
      window.dispatchEvent(new Event('resize'));
    };
    pages.forEach(([title, content, onShow], i) => {
      const tab = el('div', { class: 'tab' }, el('span', {}, title));
      const page = el('div', { class: 'page' }, content);
      tab.addEventListener('mousedown', () => box.select(i));
      strip.append(tab); body.append(page);
      tabs.push({ tab, page, onShow });
    });
    box.tabs = tabs;
    box.current = () => pages[current][0];
    box.selectTitle = (title) => { const i = pages.findIndex((p) => p[0] === title); if (i >= 0) box.select(i); };
    box.select(Math.min(opts.key ? store.get(opts.key, 0) : 0, tabs.length - 1));
    return box;
  },
  /** JSplitPane (one-touch expandable, continuous). weight = share of the first part. */
  split(first, second, opts = {}) {
    const vert = opts.horizontal !== true;
    const box = el('div', { class: 'fill', style: { flexDirection: vert ? 'column' : 'row' } });
    const div = el('div', { class: 'divider' + (vert ? '' : ' v') }, el('span', { class: 'arrows' }, el('i', { class: 'up' }), el('i', { class: 'down' })));
    const a = el('div', { class: 'fill', style: { flex: 'none', minHeight: '0', minWidth: '0' } }, first);
    const b = el('div', { class: 'fill', style: { minHeight: '0', minWidth: '0' } }, second);
    box.append(a, div, b);
    let frac = opts.key ? store.get('split.' + opts.key, opts.weight ?? 0.5) : (opts.weight ?? 0.5);
    let fixed = opts.firstSize ? store.get('splitpx.' + (opts.key || ''), opts.firstSize) : null;
    const apply = () => {
      const total = vert ? box.clientHeight : box.clientWidth;
      if (!total) return;
      const size = fixed !== null ? fixed : Math.round((total - 9) * frac);
      a.style[vert ? 'height' : 'width'] = Math.max(0, Math.min(total - 9, size)) + 'px';
    };
    new ResizeObserver(apply).observe(box);
    div.addEventListener('mousedown', (e) => {
      if (e.target.tagName === 'I') return;
      e.preventDefault();
      const r0 = box.getBoundingClientRect();
      const move = (ev) => {
        const total = vert ? box.clientHeight : box.clientWidth;
        const pos = vert ? ev.clientY - r0.top : ev.clientX - r0.left;
        if (fixed !== null) fixed = Math.max(0, Math.min(total - 9, pos)); else frac = Math.max(0, Math.min(1, pos / (total - 9)));
        apply();
      };
      const up = () => { window.removeEventListener('mousemove', move); window.removeEventListener('mouseup', up); if (opts.key) { store.set('split.' + opts.key, frac); if (fixed !== null) store.set('splitpx.' + opts.key, fixed); } };
      window.addEventListener('mousemove', move); window.addEventListener('mouseup', up);
    });
    const [i1, i2] = div.querySelectorAll('i');
    i1.addEventListener('click', () => { if (fixed !== null) fixed = 0; else frac = frac >= 0.999 ? (opts.weight ?? 0.5) : 0; apply(); });
    i2.addEventListener('click', () => { if (fixed !== null) fixed = 100000; else frac = frac <= 0.001 ? (opts.weight ?? 0.5) : 1; apply(); });
    return box;
  },
};

// ------------------------------------------------------------------ tooltips (ToolTipManager: 750 ms, Ocean colours)
(() => {
  let timer = null, tip = null, target = null;
  const hide = () => { clearTimeout(timer); if (tip) tip.remove(); tip = null; };
  document.addEventListener('mouseover', (e) => {
    const t = e.target.closest('[title],[data-tip]');
    if (!t || t === target) return;
    if (t.hasAttribute('title')) { const s = t.getAttribute('title'); t.removeAttribute('title'); if (s) t.dataset.tip = s; }
    hide(); target = t;
    if (!t.dataset.tip) return;
    timer = setTimeout(() => {
      tip = el('div', { class: 'tip' }, t.dataset.tip);
      document.body.append(tip);
      const r = t.getBoundingClientRect();
      let x = e.clientX, y = r.bottom + 4;
      if (x + tip.offsetWidth > innerWidth - 4) x = innerWidth - tip.offsetWidth - 4;
      if (y + tip.offsetHeight > innerHeight - 4) y = r.top - tip.offsetHeight - 4;
      tip.style.left = x + 'px'; tip.style.top = y + 'px';
    }, 750);
  });
  document.addEventListener('mouseout', (e) => { if (target && !target.contains(e.relatedTarget)) { target = null; hide(); } });
  document.addEventListener('mousedown', hide);
})();

// ------------------------------------------------------------------ popup menus (JPopupMenu / JMenu)
const Menu = {
  open: null,
  show(x, y, items, owner) {
    Menu.close();
    const stack = [];
    const build = (list, px, py, level) => {
      const p = el('div', { class: 'popup' });
      for (const it of list) {
        if (it === '-') { p.append(el('div', { class: 'sep' })); continue; }
        const row = el('div', { class: 'item' + (it.disabled ? ' disabled' : '') + (it.sub ? ' sub' : ''), title: it.tip }, it.label);
        row.addEventListener('mouseenter', () => {
          while (stack.length > level + 1) stack.pop().remove();
          p.querySelectorAll('.item.open').forEach((x) => x.classList.remove('open'));
          if (it.sub) { row.classList.add('open'); const r = row.getBoundingClientRect(); stack.push(build(it.sub, r.right - 2, r.top - 2, level + 1)); }
        });
        row.addEventListener('mouseup', () => { if (it.sub || it.disabled) return; Menu.close(); it.action && it.action(); });
        p.append(row);
      }
      document.body.append(p);
      const w = p.offsetWidth, h = p.offsetHeight;
      p.style.left = Math.min(px, innerWidth - w - 2) + 'px';
      p.style.top = Math.max(0, Math.min(py, innerHeight - h - 2)) + 'px';
      return p;
    };
    stack.push(build(items, x, y, 0));
    Menu.open = { stack, owner };
    Menu.shownAt = Date.now();
    if (owner) owner.classList.add('open');
  },
  below(anchor, items) { const r = anchor.getBoundingClientRect(); Menu.show(r.left, r.bottom, items, anchor.classList.contains('menu') ? anchor : null); },
  close() { if (!Menu.open) return; Menu.open.stack.forEach((p) => p.remove()); if (Menu.open.owner) Menu.open.owner.classList.remove('open'); Menu.open = null; },
};
document.addEventListener('mousedown', (e) => { if (Menu.open && Date.now() - Menu.shownAt > 60 && !e.target.closest('.popup') && !e.target.closest('#menubar .menu')) Menu.close(); });

// ------------------------------------------------------------------ dialogs (JOptionPane)
const D = {
  /** A modal dialog. buttons: [label, ...]; resolves with the index pressed (or -1 when closed). */
  show(title, content, buttons = ['OK'], opts = {}) {
    return new Promise((resolve) => {
      const back = el('div', { class: 'modal' });
      const btns = buttons.map((b, i) => W.button(b, () => done(i)));
      const dlg = el('div', { class: 'dlg', style: opts.width ? { width: opts.width + 'px' } : {} },
        el('div', { class: 'title' }, el('span', { class: 'x', onclick: () => done(-1) }), title),
        el('div', { class: 'body' }, opts.icon ? el('div', { class: 'icon ' + opts.icon }) : null, el('div', { class: 'msg', style: { flex: '1', minWidth: '0' } }, content)),
        el('div', { class: 'buttons' }, ...btns));
      back.append(dlg); document.body.append(back);
      const key = (e) => { if (e.key === 'Escape') done(-1); if (e.key === 'Enter' && !(e.target.tagName === 'TEXTAREA')) { e.preventDefault(); done(opts.enter ?? (buttons.length - 1)); } };
      document.addEventListener('keydown', key);
      function done(i) { if (opts.validate && i >= 0 && opts.validate(i) === false) return; document.removeEventListener('keydown', key); back.remove(); resolve(i); }
      const f = dlg.querySelector('input,textarea,select'); if (f) setTimeout(() => f.focus(), 0); else btns[btns.length - 1].focus();
    });
  },
  message(title, msg, kind = 'info') {
    const body = typeof msg === 'string' ? el('div', { style: { whiteSpace: 'pre-wrap', maxWidth: '560px' } }, msg) : msg;
    return D.show(title, body, ['OK'], { icon: kind });
  },
  async confirm(title, msg, buttons = ['Cancel', 'OK'], kind = 'q') {
    return D.show(title, el('div', { style: { whiteSpace: 'pre-wrap', maxWidth: '560px' } }, msg), buttons, { icon: kind });
  },
  async input(title, prompt, def = '') {
    const f = W.tf(28, def ?? ''); f.style.width = '100%';
    const i = await D.show(title, el('div', { style: { display: 'flex', flexDirection: 'column', gap: '6px', minWidth: '300px' } }, el('div', { html: prompt }), f), ['Cancel', 'OK'], { icon: 'q' });
    return i === 1 ? f.value : null;
  },
};

// ================================================================== persistence like bindPersistentText / Spinner / Check
/** The rocket tabs start on (MOD3C-CAD). OLD_DEFAULT: what they started on before, moved over once per browser. */
const OLD_DEFAULT = /(^|[/\\])(ARC_V2_template(_aero)?|CSWARCMOD1E|CSWARCMOD3C)\.ork$/i;
function moveToDefaultRocket() {
  S.info.defaultRocket = S.info.defaultRocket || { id: 'MOD3C-CAD', path: 'OpenRocket/Designs/CSWARCMOD3C_CAD.ork' }; // info cached by an older version
  const d = S.info.defaultRocket;
  const mark = d.id + ' 50 mm';
  if (store.get('default.site', null) !== 'SPAAR_LANCASTER') {
    // MDRA used to come first and was saved without being picked.
    for (const k of ['engine2', 'engine3', 'builderenv', 'flightlog']) { const v = store.get('site.' + k, null); if (v && v.id === 'MDRA_SOD_FARM') store.set('site.' + k, null); }
    const l2 = store.get('ld', {}); if (l2.site === 'MDRA_SOD_FARM') { l2.site = 'SPAAR_LANCASTER'; store.set('ld', l2); }
    store.set('default.site', 'SPAAR_LANCASTER');
  }
  if (store.get('default.rocket', null) === mark) return;
  for (const k of ['engine2', 'engine3', 'engine4', 'flightlog']) if (OLD_DEFAULT.test(store.get(`f.${k}.orkFile`, null) || '')) store.set(`f.${k}.orkFile`, d.path);
  const ld = store.get('ld', {});
  if (ld.rocket && (OLD_DEFAULT.test(ld.rocket) || ['design:MOD1E', 'design:MOD3C'].includes(ld.rocket))) { ld.rocket = 'design:' + d.id; ld.rocketLabel = d.id; store.set('ld', ld); }
  store.set('default.rocket', mark);
}
const P = {
  /** A rocket file field: the saved file, or the default rocket. */
  ork(key) { const f = P.text(key, W.tf(0, '')); if (!f.value.trim()) f.value = S.info.defaultRocket.path; return f; },
  text(key, input) { const v = store.get('f.' + key, null); if (v !== null && v !== '') input.value = v; input.addEventListener('input', () => store.set('f.' + key, input.value)); input.addEventListener('change', () => store.set('f.' + key, input.value)); return input; },
  spin(key, s) { const v = store.get('f.' + key, null); if (v !== null) s.value = v; s.addEventListener('change', () => store.set('f.' + key, s.value)); return s; },
  check(key, c) { const v = store.get('f.' + key, null); if (v !== null) c.checked = v; c.addEventListener('toggle', () => store.set('f.' + key, c.checked)); return c; },
  combo(key, c) { const v = store.get('f.' + key, null); if (v !== null) c.value = v; c.addEventListener('change', () => store.set('f.' + key, c.value)); return c; },
};

// ================================================================== no log in browser mode
// The web page has no Log panel (results, progress and errors show in each tab, the job rows and dialogs), and the
// server doesn't hand its log to visitors. Lines the tabs would have logged are dropped here.
const Log = {
  append() { /* no log panel */ },
  start() { /* nothing to poll */ },
};

// ================================================================== jobs (JobsPanel + status bar)
const Jobs = {
  watchers: new Map(),
  atOnce: null,
  /** Starts a job and calls back as it runs: onUpdate(job) every poll, onDone(job) once. */
  async start(path, body, onUpdate, onDone) {
    const j = await api(path, { body });
    if (j.id !== undefined) Jobs.watchers.set(j.id, { onUpdate, onDone, done: false });
    Jobs.poll();
    return j;
  },
  async poll() {
    let s;
    try { s = await api('/api/jobs/status', { quiet: true }); } catch { return; }
    $('summary').textContent = s.summary;
    $('cancelAll').disabled = !(s.jobs || []).some((j) => j.state === 'running' || j.state === 'queued');
    if (Jobs.atOnce && document.activeElement !== Jobs.atOnce.querySelector('input')) Jobs.atOnce.value = s.atOnce;
    Jobs.render(s.jobs || []);
    Jobs.notifyFinished(s.jobs || []);
    for (const [id, w] of Jobs.watchers) {
      let j = (s.jobs || []).find((x) => x.id === id);
      if (!j && s.id === id) j = s;
      if (!j) { try { j = await api('/api/jobs/job?id=' + id, { quiet: true }); } catch { j = null; } }
      if (!j || j.gone) { Jobs.watchers.delete(id); continue; }
      if (w.onUpdate) w.onUpdate(j);
      if (!w.done && !['queued', 'running'].includes(j.state)) {
        w.done = true; Jobs.watchers.delete(id);
        if (w.onDone) w.onDone(j);
        // No Log panel in the browser, so a failure has to say so here.
        if (j.state === 'failed') D.message(j.name || 'Job failed', 'This run failed:\n' + (j.error || 'no details'), 'err');
      }
    }
  },
  /**
   * A browser notification when one of your jobs that ran a while (30 s or more) finishes and this tab isn't in front,
   * so nobody has to watch the progress bar. Asks for permission on the first click on the page.
   */
  seen: new Map(),
  notifyFinished(list) {
    for (const j of list) {
      if (j.host) continue;
      const before = Jobs.seen.get(j.id);
      Jobs.seen.set(j.id, { state: j.state, ranMs: j.state === 'running' ? (before && before.ranMs ? before.ranMs : Date.now()) : (before ? before.ranMs : 0) });
      if (!before || before.state !== 'running' || j.state === 'running' || j.state === 'queued') continue;
      if (!before.ranMs || Date.now() - before.ranMs < 30000) continue;
      if (!document.hidden || typeof Notification === 'undefined' || Notification.permission !== 'granted') continue;
      const word = j.state === 'done' ? 'finished' : j.state === 'failed' ? 'failed' : 'stopped';
      try { new Notification('Arc-Sim: ' + (j.name || 'job') + ' ' + word, { body: j.state === 'failed' ? (j.error || '') : 'took ' + (j.elapsed || ''), tag: 'arcsim-job-' + j.id }); } catch { /* not allowed here */ }
    }
  },
  render(list) {
    const box = $('jobrows');
    box.style.display = list.length ? 'block' : 'none';
    box.innerHTML = '';
    const colors = { queued: '#808080', running: '#1f5fa8', done: '#2e7d32', stopped: '#9a6a00', failed: '#b01c2e' };
    const names = { queued: 'Queued', running: 'Running', done: 'Done', stopped: 'Stopped', failed: 'Failed' };
    for (const j of list) {
      const pct = j.total > 0 ? Math.max(0, Math.min(100, 100 * j.processed / j.total)) : 0;
      let text = 'waiting for a free slot';
      if (j.state === 'running') text = j.stopping ? 'stopping at the next safe checkpoint...' : (j.total > 0 ? `${grp(j.processed)} / ${grp(j.total)}  (${pct.toFixed(0)}%)` : 'starting');
      else if (j.state === 'done') text = 'complete';
      else if (j.state !== 'queued') text = (j.error || j.state).length > 60 ? (j.error || j.state).slice(0, 57) + '...' : (j.error || j.state);
      const bar = el('span', { class: 'pbar' + (j.state === 'running' && !(j.total > 0) ? ' ind' : '') }, el('i', { style: { width: (j.state === 'done' ? 100 : pct) + '%' } }), el('span', {}, text));
      const time = j.state === 'running' ? `elapsed ${j.elapsed}${j.eta ? '   ETA ' + j.eta : ''}` : (j.elapsed && j.state !== 'queued' ? 'took ' + j.elapsed : ' ');
      const active = j.state === 'queued' || j.state === 'running';
      // The host's own jobs show on a web user's list too, read-only: no Cancel, marked "host".
      const b = j.host ? el('span', { class: 'jtime', title: 'Started on the Arc-Sim computer; only the host can cancel it' }, 'host')
        : W.button(active ? 'Cancel' : 'Dismiss', async () => { await api(active ? '/api/jobs/cancel' : '/api/jobs/dismiss', { body: { id: j.id } }); Jobs.poll(); }, { cls: 'small' });
      if (j.stopping && !j.host) b.disabled = true;
      box.append(el('div', { class: 'jrow' + (j.host ? ' jhost' : '') }, el('span', { class: 'jstate', style: { color: colors[j.state] } }, names[j.state] || j.state),
        el('span', { class: 'jname', title: j.host ? j.name + ' (the host\'s job)' : j.name }, `${j.tag}  ${j.host ? '[host] ' : ''}${j.name}`), bar, el('span', { class: 'jtime' }, time), b));
    }
  },
};

// ================================================================== file pickers (JFileChooser, inside the Arc-Sim folder)
async function chooseFile(title, exts, opts = {}) {
  const files = await api('/api/files?' + q({ dir: '.' }));
  let list = files.filter((f) => !exts || exts.some((x) => f.name.toLowerCase().endsWith('.' + x)));
  let picked = null;
  const t = W.table([{ name: 'Name' }, { name: 'Folder' }, { name: 'Modified', w: 150 }], {
    onSelect: (f) => { picked = f; name.value = f.path; },
    onDblClick: (f) => { picked = f; name.value = f.path; dlgOk(); },
  });
  t.style.height = '320px';
  const name = W.tf(0, opts.current || ''); name.style.width = '100%';
  if (opts.dirs) {
    const dirs = new Set(['OpenRocket']);
    files.forEach((f) => { const p = f.path.split('/'); p.pop(); for (let i = 1; i <= p.length; i++) dirs.add(p.slice(0, i).join('/')); });
    list = [...dirs].filter(Boolean).sort().map((d) => ({ path: d, name: d.split('/').pop(), folder: d.split('/').slice(0, -1).join('/'), modified: null }));
  }
  t.setRows(list.map((f) => ({ item: f, cells: [f.name, f.path.split('/').slice(0, -1).join('/') || '.', f.modified ? new Date(f.modified).toLocaleString() : ''] })));
  const up = el('input', { type: 'file', accept: exts ? exts.map((x) => '.' + x).join(',') : '', style: { display: 'none' }, multiple: !!opts.multiple });
  up.addEventListener('change', async () => {
    const out = [];
    for (const f of up.files) {
      const r = await api('/api/files/upload?' + q({ name: f.name, folder: opts.uploadFolder || 'OpenRocket/Uploads' }), { body: await f.arrayBuffer(), raw: true });
      out.push(r.path);
    }
    if (out.length) { name.value = out[0]; picked = { path: out[0] }; logLine('Uploaded ' + out.join(', ')); dlgOk(); }
  });
  let dlgOk = () => {};
  const content = el('div', { style: { display: 'flex', flexDirection: 'column', gap: '8px', width: '720px' } },
    el('div', { class: 'flow' }, 'Look in: ', el('b', {}, S.info && S.info.remote ? 'OpenRocket and motors (shared link)' : 'the Arc-Sim folder'), el('span', { style: { flex: 1 } }),
      opts.dirs ? null : W.button('Upload from this computer...', () => up.click())), t,
    el('div', { class: 'row' }, el('span', {}, opts.dirs ? 'Folder name:' : 'File name:'), el('span', { class: 'grow' }, name)), up);
  const p = new Promise((resolve) => {
    D.show(title, content, ['Cancel', opts.okText || 'Open'], {}).then((i) => resolve(i === 1 ? (name.value.trim() || null) : null));
    dlgOk = () => { const b = document.querySelectorAll('.dlg .buttons .btn'); b[b.length - 1].click(); };
  });
  return p;
}

/** The default rocket on top of a design menu. */
const defaultFirst = (designs) => { const id = S.info.defaultRocket.id; return [...designs.filter((d) => d.id === id), ...designs.filter((d) => d.id !== id)]; };
/** FormBuilder.addFileRow: text field, Browse..., and for .ork files the "ARC designs" menu. */
function fileRow(field, ext, opts = {}) {
  const row = el('div', { class: 'row' }, el('span', { class: 'grow' }, field));
  field.style.width = '100%';
  const buttons = el('div', { class: 'flow g4 nowrap' });
  buttons.append(W.button('Browse...', async () => { const f = await chooseFile(opts.title || 'Open', ext ? [ext] : null, { current: field.value }); if (f) { field.value = f; field.dispatchEvent(new Event('change')); } }));
  if (ext === 'ork') {
    const arc = W.button('ARC designs ▾', null, { tip: 'Use a bundled ARC rocket: MOD3C-CAD (the default), another of the CSW designs from MOD1E on, or the V2 CAD template' });
    arc.addEventListener('mousedown', async (e) => {
      e.preventDefault();
      const designs = await api('/api/designs');
      const items = defaultFirst(designs).map((d) => ({ label: d.label, tip: d.summary + ' ' + d.motors, action: async () => { const r = await api('/api/designs/' + d.id); field.value = r.path; field.dispatchEvent(new Event('change')); } }));
      items.push('-');
      for (const m of S.info.printMaterials) items.push({ label: 'ARC V2 CAD template, ' + m.label, action: async () => { const r = await api('/api/designs/template', { body: { material: m.id } }); field.value = r.path; field.dispatchEvent(new Event('change')); Previews.refreshAll(); } });
      const r = arc.getBoundingClientRect(); Menu.show(r.left, r.bottom, items);
    });
    buttons.append(arc);
  }
  row.append(buttons);
  row.buttons = buttons;
  return row;
}
function dirRow(field) {
  const row = el('div', { class: 'row' }, el('span', { class: 'grow' }, field));
  field.style.width = '100%';
  row.append(el('div', { class: 'flow g4' }, W.button('Browse...', async () => { const f = await chooseFile('Choose a folder', null, { dirs: true, current: field.value, okText: 'Choose' }); if (f) { field.value = f; field.dispatchEvent(new Event('change')); } })));
  return row;
}
function axisRow(min, max, count) {
  return el('div', { class: 'flow g4' }, min, 'to', max, 'at', count, 'steps');
}

// ================================================================== rocket previews (RocketPreviewPanel on the server)

// ================================================================== WebGL rocket viewer
/**
 * Draws a rocket preview in the browser with WebGL instead of asking the server for a picture on every drag. The
 * server sends the mesh once (gzip, 16-bit coordinates); turning, panning and zooming are local and free. Same
 * controls and look as the window's preview: drag to rotate (about the rocket's axis and the screen vertical),
 * right-drag or Shift-drag to pan, wheel to zoom at the cursor, double-click to reset; one finger rotates, two pan
 * and pinch.
 */
const GL3D = {
  ok: (() => { try { const c = document.createElement('canvas'); return !!(c.getContext('webgl') || c.getContext('experimental-webgl')); } catch { return false; } })(),
  /** Meshes by hash, shared by every preview on the page and kept in the browser's cache between visits. */
  mem: new Map(),
  known() { return [...new Set([...GL3D.mem.keys(), ...store.get('gl.hashes', [])])].slice(-12); },
  async get(hash) {
    if (GL3D.mem.has(hash)) return GL3D.mem.get(hash);
    try { const c = await caches.open('arcsim-mesh'); const r = await c.match('/glmesh/' + hash); if (r) { const b = await r.arrayBuffer(); GL3D.mem.set(hash, b); return b; } } catch { /* no cache storage */ }
    return null;
  },
  async put(hash, buf) {
    GL3D.mem.set(hash, buf);
    if (GL3D.mem.size > 6) GL3D.mem.delete(GL3D.mem.keys().next().value);
    store.set('gl.hashes', [...store.get('gl.hashes', []).filter((h) => h !== hash), hash].slice(-8));
    try { const c = await caches.open('arcsim-mesh'); await c.put('/glmesh/' + hash, new Response(buf.slice(0))); } catch { /* no cache storage */ }
  },
};

/** Unpacks an AMSH mesh: positions, crease-smoothed normals and colours per vertex, the class of each triangle. */
const MESH_COLORS = [[0xC4, 0xCE, 0xDE], [0xD6, 0x60, 0x40], [0x78, 0x7C, 0x84]].map((a) => a.map((v) => v / 255));
function decodeMesh(bytes) {
  const dv = new DataView(bytes);
  const hl = dv.getUint32(4, true);
  const meta = JSON.parse(new TextDecoder().decode(new Uint8Array(bytes, 8, hl)));
  const off = 8 + hl + ((4 - hl % 4) % 4);
  const n = meta.n;
  const q = new Int16Array(bytes, off, n * 9), cls = new Uint8Array(bytes, off + n * 18, n);
  const pos = new Float32Array(n * 9), nrm = new Float32Array(n * 9), col = new Float32Array(n * 9);
  for (let i = 0; i < n * 9; i++) { const a = i % 3; pos[i] = meta.lo[a] + (q[i] + 32768) / 65535 * (meta.hi[a] - meta.lo[a]); }
  // Face normals, then smooth across edges flatter than 38 degrees (the window's crease angle).
  const fn = new Float32Array(n * 3);
  for (let t = 0; t < n; t++) {
    const o = t * 9, ux = pos[o + 3] - pos[o], uy = pos[o + 4] - pos[o + 1], uz = pos[o + 5] - pos[o + 2], wx = pos[o + 6] - pos[o], wy = pos[o + 7] - pos[o + 1], wz = pos[o + 8] - pos[o + 2];
    let x = uy * wz - uz * wy, y = uz * wx - ux * wz, z = ux * wy - uy * wx; const l = Math.hypot(x, y, z) || 1;
    fn[t * 3] = x / l; fn[t * 3 + 1] = y / l; fn[t * 3 + 2] = z / l;
  }
  const keyOf = (o) => `${q[o]},${q[o + 1]},${q[o + 2]}`;
  const at = new Map();
  for (let t = 0; t < n; t++) for (let k = 0; k < 3; k++) { const key = keyOf(t * 9 + k * 3); let a = at.get(key); if (!a) at.set(key, a = []); a.push(t); }
  const COS = Math.cos(38 * Math.PI / 180);
  for (let t = 0; t < n; t++) {
    const fx = fn[t * 3], fy = fn[t * 3 + 1], fz = fn[t * 3 + 2];
    const c = MESH_COLORS[cls[t]] || MESH_COLORS[0];
    for (let k = 0; k < 3; k++) {
      let x = 0, y = 0, z = 0;
      for (const u of at.get(keyOf(t * 9 + k * 3))) { const gx = fn[u * 3], gy = fn[u * 3 + 1], gz = fn[u * 3 + 2]; if (gx * fx + gy * fy + gz * fz >= COS) { x += gx; y += gy; z += gz; } }
      const l = Math.hypot(x, y, z) || 1, o = t * 9 + k * 3;
      nrm[o] = x / l; nrm[o + 1] = y / l; nrm[o + 2] = z / l; col[o] = c[0]; col[o + 1] = c[1]; col[o + 2] = c[2];
    }
  }
  return { meta, n, q, cls, pos, nrm, col };
}

function glViewer(box, id, masses) {
  const canvas = el('canvas', { class: 'glview' }), over = el('canvas', { class: 'gloverlay' });
  box.prepend(canvas, over);
  const gl = canvas.getContext('webgl', { antialias: true, preserveDrawingBuffer: false }) || canvas.getContext('experimental-webgl');
  const ctx = over.getContext('2d');
  const VS = `attribute vec3 p; attribute vec3 n; attribute vec3 c; uniform mat4 m; uniform mat3 r; varying vec3 vn; varying vec3 vc;
    void main() { gl_Position = m * vec4(p, 1.0); vn = r * n; vc = c; }`;
  const FS = `precision mediump float; varying vec3 vn; varying vec3 vc;
    void main() { vec3 N = normalize(vn); if (N.z < 0.0) N = -N;
      vec3 L1 = normalize(vec3(-0.35, 0.55, 0.75)), L2 = normalize(vec3(0.6, -0.3, 0.5));
      float d = max(dot(N, L1), 0.0) * 0.72 + max(dot(N, L2), 0.0) * 0.22 + 0.26;
      float sp = pow(max(dot(N, normalize(L1 + vec3(0.0, 0.0, 1.0))), 0.0), 40.0) * 0.28;
      gl_FragColor = vec4(min(vc * d + sp, 1.0), 1.0); }`;
  const sh = (type, src) => { const x = gl.createShader(type); gl.shaderSource(x, src); gl.compileShader(x); return x; };
  const prog = gl.createProgram(); gl.attachShader(prog, sh(gl.VERTEX_SHADER, VS)); gl.attachShader(prog, sh(gl.FRAGMENT_SHADER, FS)); gl.linkProgram(prog);
  const loc = { p: gl.getAttribLocation(prog, 'p'), n: gl.getAttribLocation(prog, 'n'), c: gl.getAttribLocation(prog, 'c'), m: gl.getUniformLocation(prog, 'm'), r: gl.getUniformLocation(prog, 'r') };
  const buf = { p: gl.createBuffer(), n: gl.createBuffer(), c: gl.createBuffer() };
  const bg = getComputedStyle(document.documentElement).getPropertyValue('--canvas').trim() || '#1e1f26';
  const bgRgb = (() => { const m = bg.match(/^#?([0-9a-f]{6})$/i); const h = m ? parseInt(m[1], 16) : 0x1e1f26; return [(h >> 16 & 255) / 255, (h >> 8 & 255) / 255, (h & 255) / 255]; })();
  let meta = null, count = 0, have = '0', centre = [0, 0, 0], span = 1;
  const view = { roll: 0.55, tilt: 0.30, zoom: 1, panX: 0, panY: 0 };
  const reset = () => { view.roll = 0.55; view.tilt = 0.30; view.zoom = 1; view.panX = 0; view.panY = 0; };

  function upload(bytes) {
    const d = decodeMesh(bytes);
    meta = d.meta; count = d.n * 3;
    const matBox = box.querySelector('.printmat'); if (matBox) matBox.style.display = meta.printMaterial === false ? 'none' : '';
    const { pos, nrm, col } = d;
    for (const [b, data] of [[buf.p, pos], [buf.n, nrm], [buf.c, col]]) { gl.bindBuffer(gl.ARRAY_BUFFER, b); gl.bufferData(gl.ARRAY_BUFFER, data, gl.STATIC_DRAW); }
    centre = [0, 1, 2].map((a) => (meta.lo[a] + meta.hi[a]) / 2);
    span = Math.max(meta.hi[0] - meta.lo[0], 1e-9);
  }

  // Rotation: tilt about the screen vertical, then roll about the rocket (x) axis, like MeshRenderer.View.
  function rotation() {
    const cr = Math.cos(view.roll), sr = Math.sin(view.roll), ct = Math.cos(view.tilt), st = Math.sin(view.tilt);
    // R = Ry(tilt) * Rx(roll), column-major 3x3
    return [ct, 0, -st, st * sr, cr, ct * sr, st * cr, -sr, ct * cr];
  }
  function scaleFor(W, H) {
    const diam = meta ? Math.max(meta.hi[1] - meta.lo[1], meta.hi[2] - meta.lo[2]) : 1;
    return Math.min((W - 80) / (span * 1.03), (H - 80) / (diam * 2.0)) * view.zoom;
  }
  function project(x, y, z, R, s, W, H) {
    const px = x - centre[0], py = y - centre[1], pz = z - centre[2];
    const X = R[0] * px + R[3] * py + R[6] * pz, Y = R[1] * px + R[4] * py + R[7] * pz;
    return [W / 2 + view.panX + X * s, H / 2 + 4 + view.panY - Y * s];
  }

  function draw() {
    const dpr = Math.min(2, window.devicePixelRatio || 1), W = box.clientWidth, H = box.clientHeight;
    if (W < 20 || H < 20) return;
    if (canvas.width !== Math.round(W * dpr) || canvas.height !== Math.round(H * dpr)) {
      canvas.width = over.width = Math.round(W * dpr); canvas.height = over.height = Math.round(H * dpr);
    }
    gl.viewport(0, 0, canvas.width, canvas.height);
    gl.clearColor(bgRgb[0], bgRgb[1], bgRgb[2], 1); gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0); ctx.clearRect(0, 0, W, H);
    const R = rotation(), s = scaleFor(W, H);
    if (meta && count) {
      gl.enable(gl.DEPTH_TEST); gl.useProgram(prog);
      // clip = ortho(scale) * translate(pan) * R * translate(-centre); depth range from the model's radius.
      const sx = 2 * s / W, sy = 2 * s / H, depth = 1 / (span * 1.2);
      const tx = 2 * view.panX / W, ty = -2 * (view.panY + 4) / H;
      const c = centre, m = new Float32Array(16);
      for (let col = 0; col < 3; col++) { m[col * 4] = R[col * 3] * sx; m[col * 4 + 1] = R[col * 3 + 1] * sy; m[col * 4 + 2] = -R[col * 3 + 2] * depth; }
      m[12] = -(m[0] * c[0] + m[4] * c[1] + m[8] * c[2]) + tx; m[13] = -(m[1] * c[0] + m[5] * c[1] + m[9] * c[2]) + ty; m[14] = -(m[2] * c[0] + m[6] * c[1] + m[10] * c[2]); m[15] = 1;
      gl.uniformMatrix4fv(loc.m, false, m); gl.uniformMatrix3fv(loc.r, false, new Float32Array(R));
      for (const [b, a] of [[buf.p, loc.p], [buf.n, loc.n], [buf.c, loc.c]]) { gl.bindBuffer(gl.ARRAY_BUFFER, b); gl.enableVertexAttribArray(a); gl.vertexAttribPointer(a, 3, gl.FLOAT, false, 0, 0); }
      gl.drawArrays(gl.TRIANGLES, 0, count);
    }
    // Captions and point masses (the window draws these on top of the model too).
    ctx.font = '11px ' + getComputedStyle(document.body).fontFamily;
    if (meta) {
      ctx.fillStyle = 'rgba(30,31,38,0.75)'; ctx.fillRect(0, 0, W, 22); ctx.fillRect(0, H - 22, W, 22);
      ctx.fillStyle = '#d8dee9'; ctx.fillText(meta.caption, 40, 16);
      ctx.font = 'italic 10px ' + getComputedStyle(document.body).fontFamily; ctx.fillStyle = '#8a93a6'; ctx.fillText(meta.footer || '', 40, H - 8);
      if (meta.warning) { ctx.fillStyle = '#f0b43c'; ctx.fillText(meta.warning, 40, 32); }
      if (meta.masses && meta.masses.length && count) {
        ctx.font = '9px ' + getComputedStyle(document.body).fontFamily;
        const toModel = 1 / (meta.toMetres || 1);
        const bottom = project(centre[0], meta.lo[1], centre[2], R, s, W, H)[1];
        let alt = false;
        for (const pm of meta.masses) {
          const [x] = project(meta.lo[0] + pm.x * toModel, centre[1], centre[2], R, s, W, H);
          const y = Math.min(H - 46, Math.max(bottom, H / 2) + 16) + (alt ? 13 : 0); alt = !alt;
          ctx.fillStyle = '#c49cec'; ctx.beginPath(); ctx.arc(x, y, 3, 0, 7); ctx.fill();
          ctx.fillText(`${pm.label} (${pm.g.toFixed(0)}g)`, x + 5, y + 3);
        }
      }
    } else { ctx.fillStyle = '#8a93a6'; ctx.fillText('Loading...', 12, 18); }
  }
  let queued = false;
  const redraw = () => { if (queued) return; queued = true; requestAnimationFrame(() => { queued = false; draw(); }); };

  // One request at a time; a refresh asked for meanwhile runs once after it. The server answers 204 when the mesh is
  // one this browser already holds (this preview's, another preview's, or one cached on an earlier visit).
  let busy = false, again = false;
  async function refresh() {
    if (!box.isConnected) return;
    if (busy) { again = true; return; }
    busy = true;
    try {
      const r = await fetch(`/api/view/${id}/mesh?` + q({ have: GL3D.known().join(','), masses: masses ? 1 : 0 }));
      const hash = r.headers.get('X-Frame-Hash') || '0';
      if (r.status === 200) { const b = await r.arrayBuffer(); GL3D.put(hash, b); if (hash !== have) { have = hash; upload(b); } }
      else if (r.status === 204 && hash !== have) { const b = await GL3D.get(hash); if (b) { have = hash; upload(b); } else { store.set('gl.hashes', []); GL3D.mem.clear(); again = true; } }
      else if (r.status === 401 && S.info && S.info.remote) signedOut(r);
    } catch { /* keep what we have */ }
    busy = false;
    redraw();
    if (again) { again = false; refresh(); }
  }

  // Input: pointer events cover mouse, pen and touch.
  const pts = new Map(); let mode = null, last = null, pinch = null;
  canvas.addEventListener('contextmenu', (e) => e.preventDefault());
  canvas.addEventListener('pointerdown', (e) => {
    canvas.setPointerCapture(e.pointerId); pts.set(e.pointerId, { x: e.clientX, y: e.clientY });
    mode = pts.size >= 2 ? 'pinch' : (e.button === 2 || e.shiftKey ? 'pan' : 'rotate');
    last = { x: e.clientX, y: e.clientY };
    if (mode === 'pinch') { const [a, b] = [...pts.values()]; pinch = { d: Math.hypot(a.x - b.x, a.y - b.y), cx: (a.x + b.x) / 2, cy: (a.y + b.y) / 2 }; }
  });
  canvas.addEventListener('pointermove', (e) => {
    if (!pts.has(e.pointerId)) return;
    pts.set(e.pointerId, { x: e.clientX, y: e.clientY });
    if (mode === 'pinch' && pts.size >= 2) {
      const [a, b] = [...pts.values()], d = Math.hypot(a.x - b.x, a.y - b.y), cx = (a.x + b.x) / 2, cy = (a.y + b.y) / 2;
      if (pinch && pinch.d > 0) { zoomAt(d / pinch.d, cx, cy); view.panX += cx - pinch.cx; view.panY += cy - pinch.cy; }
      pinch = { d, cx, cy }; redraw(); return;
    }
    const dx = e.clientX - last.x, dy = e.clientY - last.y; last = { x: e.clientX, y: e.clientY };
    if (mode === 'pan') { view.panX += dx; view.panY += dy; }
    else { view.tilt += dx * 0.01; view.roll += dy * 0.01; }
    redraw();
  });
  const up = (e) => { pts.delete(e.pointerId); if (pts.size === 0) { mode = null; pinch = null; } else if (pts.size === 1) { mode = 'rotate'; last = [...pts.values()][0]; pinch = null; } };
  canvas.addEventListener('pointerup', up); canvas.addEventListener('pointercancel', up);
  canvas.addEventListener('dblclick', () => { reset(); redraw(); });
  function zoomAt(f, clientX, clientY) {
    const r = canvas.getBoundingClientRect(), mx = clientX - r.left - r.width / 2 - view.panX, my = clientY - r.top - r.height / 2 - 4 - view.panY;
    const z = Math.max(0.2, Math.min(40, view.zoom * f)); f = z / view.zoom; view.zoom = z;
    view.panX -= mx * (f - 1); view.panY -= my * (f - 1);
  }
  canvas.addEventListener('wheel', (e) => { e.preventDefault(); zoomAt(e.deltaY < 0 ? 1.15 : 1 / 1.15, e.clientX, e.clientY); redraw(); }, { passive: false });
  new ResizeObserver(redraw).observe(box);
  return { refresh, redraw, bytes: () => GL3D.get(have), hash: () => have };
}

// ================================================================== 3D view (perspective, exploded parts, flight playback)
const M4 = {
  mul(a, b) { const o = new Float32Array(16); for (let c = 0; c < 4; c++) for (let r = 0; r < 4; r++) { let s = 0; for (let k = 0; k < 4; k++) s += a[k * 4 + r] * b[c * 4 + k]; o[c * 4 + r] = s; } return o; },
  persp(fov, asp, n, f) { const t = 1 / Math.tan(fov / 2), o = new Float32Array(16); o[0] = t / asp; o[5] = t; o[10] = (f + n) / (n - f); o[11] = -1; o[14] = 2 * f * n / (n - f); return o; },
  look(e, c, u) {
    const z = norm3([e[0] - c[0], e[1] - c[1], e[2] - c[2]]), x = norm3(cross3(u, z)), y = cross3(z, x), o = new Float32Array(16);
    o[0] = x[0]; o[4] = x[1]; o[8] = x[2]; o[1] = y[0]; o[5] = y[1]; o[9] = y[2]; o[2] = z[0]; o[6] = z[1]; o[10] = z[2];
    o[12] = -(x[0] * e[0] + x[1] * e[1] + x[2] * e[2]); o[13] = -(y[0] * e[0] + y[1] * e[1] + y[2] * e[2]); o[14] = -(z[0] * e[0] + z[1] * e[1] + z[2] * e[2]); o[15] = 1; return o;
  },
  /** Rotation taking +Y to the unit vector d, then translation t. */
  pose(d, t) {
    const up = [0, 1, 0], v = cross3(up, d), c = d[1], s = Math.hypot(...v), o = new Float32Array(16);
    let R;
    if (s < 1e-6) R = c > 0 ? [1, 0, 0, 0, 1, 0, 0, 0, 1] : [1, 0, 0, 0, -1, 0, 0, 0, -1];
    else {
      const k = norm3(v), K = [0, k[2], -k[1], -k[2], 0, k[0], k[1], -k[0], 0]; // column-major cross matrix
      const ang = Math.atan2(s, c), sn = Math.sin(ang), cs = 1 - Math.cos(ang);
      const KK = [0, 1, 2].flatMap((col) => [0, 1, 2].map((row) => [0, 1, 2].reduce((acc, j) => acc + K[j * 3 + row] * K[col * 3 + j], 0)));
      R = [0, 1, 2, 3, 4, 5, 6, 7, 8].map((i) => (i % 4 === 0 ? 1 : 0) + sn * K[i] + cs * KK[i]);
    }
    o[0] = R[0]; o[1] = R[1]; o[2] = R[2]; o[4] = R[3]; o[5] = R[4]; o[6] = R[5]; o[8] = R[6]; o[9] = R[7]; o[10] = R[8];
    o[12] = t[0]; o[13] = t[1]; o[14] = t[2]; o[15] = 1; return o;
  },
};
function cross3(a, b) { return [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]]; }
function norm3(a) { const l = Math.hypot(a[0], a[1], a[2]) || 1; return [a[0] / l, a[1] / l, a[2] / l]; }

/**
 * The rocket standing on a ground grid, seen in perspective: orbit, zoom, an exploded view with a part list, and (given
 * a simulated flight) playback of the whole flight with the rocket turning as it flies and the parachute after deployment.
 * World axes: x east, y up, z south. Lengths in metres.
 */
async function open3D(preview, flight) {
  const bytes = preview && preview.gl ? await preview.gl.bytes() : null;
  if (!bytes) return D.message('3D view', 'The rocket is still loading, or this browser has no WebGL.', 'warn');
  const d = decodeMesh(bytes), meta = d.meta, k = meta.toMetres || 1;
  const lo = meta.lo, hi = meta.hi, L = (hi[0] - lo[0]) * k, R0 = Math.max(hi[1] - lo[1], hi[2] - lo[2]) * k / 2;
  const cy = (lo[1] + hi[1]) / 2, cz = (lo[2] + hi[2]) / 2, mid = (lo[0] + hi[0]) / 2;

  // Parts: body sections by axial position, the fins, the internals; each triangle gets a part id and an explode offset.
  const secs = (meta.sections || []).map((s, i) => ({ name: s.label || s.kind, x0: s.x0, x1: s.x1, i }));
  if (!secs.length) secs.push({ name: 'Airframe', x0: 0, x1: L, i: 0 });
  const parts = [...secs.map((s) => ({ name: s.name, tris: 0 })), { name: 'Fins', tris: 0 }, { name: 'Inside (mount, retainer)', tris: 0 }];
  const FIN = secs.length, INT = secs.length + 1, gap = 0.16 * L / k;
  const ex = new Float32Array(d.n * 9), pid = new Float32Array(d.n * 3);
  const secOf = (a) => { let best = 0, bd = Infinity; secs.forEach((s, i) => { const dd = a < s.x0 ? s.x0 - a : a > s.x1 ? a - s.x1 : 0; if (dd < bd) { bd = dd; best = i; } }); return best; };
  for (let t = 0; t < d.n; t++) {
    const o = t * 9, cx = (d.pos[o] + d.pos[o + 3] + d.pos[o + 6]) / 3, cyt = (d.pos[o + 1] + d.pos[o + 4] + d.pos[o + 7]) / 3 - cy, czt = (d.pos[o + 2] + d.pos[o + 5] + d.pos[o + 8]) / 3 - cz;
    const si = secOf((cx - lo[0]) * k), part = d.cls[t] === 1 ? FIN : d.cls[t] === 2 ? INT : si;
    parts[part].tris++;
    let dx = si * gap, dy = 0, dz = 0;
    if (part === FIN) { const r = Math.hypot(cyt, czt) || 1; dy = cyt / r * 0.9 * R0 / k; dz = czt / r * 0.9 * R0 / k; dx += gap * 0.35; }
    if (part === INT) dx += gap * 0.5;
    for (let v = 0; v < 3; v++) { ex[o + v * 3] = dx; ex[o + v * 3 + 1] = dy; ex[o + v * 3 + 2] = dz; pid[t * 3 + v] = part; }
  }

  const box = el('div', { class: 'v3d' });
  const canvas = el('canvas', { class: 'v3dcanvas' }), over = el('canvas', { class: 'v3dover' });
  const stage = el('div', { class: 'v3dstage' }, canvas, over);
  const gl = canvas.getContext('webgl', { antialias: true }) || canvas.getContext('experimental-webgl');
  const ctx = over.getContext('2d');
  const VS = `attribute vec3 p; attribute vec3 n; attribute vec3 c; attribute vec3 e; attribute float id;
    uniform mat4 M; uniform mat4 VP; uniform float ex; uniform float hl;
    varying vec3 vn; varying vec3 vc; varying vec3 vw;
    void main() { vec4 w = M * vec4(p + e * ex, 1.0); vw = w.xyz; gl_Position = VP * w; vn = mat3(M) * n;
      vc = abs(id - hl) < 0.5 ? mix(c, vec3(1.0, 0.82, 0.25), 0.55) : c; }`;
  const FS = `precision mediump float; varying vec3 vn; varying vec3 vc; varying vec3 vw; uniform vec3 eye;
    void main() { vec3 N = normalize(vn); if (dot(N, eye - vw) < 0.0) N = -N;
      vec3 L1 = normalize(vec3(0.45, 0.8, 0.4)), L2 = normalize(vec3(-0.6, 0.3, -0.5)), V = normalize(eye - vw);
      float dd = max(dot(N, L1), 0.0) * 0.7 + max(dot(N, L2), 0.0) * 0.22 + 0.24;
      float sp = pow(max(dot(N, normalize(L1 + V)), 0.0), 40.0) * 0.3;
      gl_FragColor = vec4(min(vc * dd + sp, 1.0), 1.0); }`;
  const LVS = `attribute vec3 p; uniform mat4 VP; void main() { gl_Position = VP * vec4(p, 1.0); }`;
  const LFS = `precision mediump float; uniform vec4 col; void main() { gl_FragColor = col; }`;
  const mk = (vs, fs) => { const pr = gl.createProgram(); for (const [t, src] of [[gl.VERTEX_SHADER, vs], [gl.FRAGMENT_SHADER, fs]]) { const x = gl.createShader(t); gl.shaderSource(x, src); gl.compileShader(x); gl.attachShader(pr, x); } gl.linkProgram(pr); return pr; };
  const prog = mk(VS, FS), lprog = mk(LVS, LFS);
  const A = (pr, n) => gl.getAttribLocation(pr, n), U = (pr, n) => gl.getUniformLocation(pr, n);
  const buffer = (data) => { const b = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, b); gl.bufferData(gl.ARRAY_BUFFER, data, gl.STATIC_DRAW); return b; };
  const rocketBufs = { p: buffer(d.pos), n: buffer(d.nrm), c: buffer(d.col), e: buffer(ex), id: buffer(pid), count: d.n * 3 };
  // Parachute: a red dome, built in the same model units so it can share the program.
  const chute = (() => {
    const P = [], N = [], C = [], E = [], I = [], seg = 24, rings = 6, rad = 0.45 * L / k;
    const v = (a, b) => [-Math.cos(b) * rad * 0.55, Math.sin(b) * Math.cos(a) * rad, Math.sin(b) * Math.sin(a) * rad];
    for (let i = 0; i < seg; i++) for (let j = 0; j < rings; j++) {
      const a0 = i / seg * 2 * Math.PI, a1 = (i + 1) / seg * 2 * Math.PI, b0 = j / rings * Math.PI / 2, b1 = (j + 1) / rings * Math.PI / 2;
      for (const [a, b] of [[a0, b0], [a1, b0], [a1, b1], [a0, b0], [a1, b1], [a0, b1]]) { const q = v(a, b); P.push(q[0] + mid - 0.9 * L / k, q[1] + cy, q[2] + cz); N.push(...norm3([-0.55 * Math.cos(b), Math.sin(b) * Math.cos(a), Math.sin(b) * Math.sin(a)])); C.push(i % 2 ? 0.85 : 0.95, i % 2 ? 0.2 : 0.85, 0.2); E.push(0, 0, 0); I.push(-9); }
    }
    return { p: buffer(new Float32Array(P)), n: buffer(new Float32Array(N)), c: buffer(new Float32Array(C)), e: buffer(new Float32Array(E)), id: buffer(new Float32Array(I)), count: P.length / 3 };
  })();
  const lineBuf = gl.createBuffer();

  // Model units to the rocket's body frame (metres, nose up +y, centred), scaled by s.
  const bodyM = (s) => { const o = new Float32Array(16); o[1] = -k * s; o[4] = k * s; o[10] = k * s; o[12] = -cy * k * s; o[13] = mid * k * s; o[14] = -cz * k * s; o[15] = 1; return o; };

  // Flight data, if any.
  const F = flight && flight.series && flight.series.east ? (() => {
    const s = flight.series, n = s.t.length, out = { t: s.t, n, pos: [], dir: [], alt: s.altitude, v: s.velocity, deploy: flight.marks && flight.marks.deploy, apogee: flight.marks && flight.marks.apogee, burnout: flight.marks && flight.marks.burnout };
    let last = [0, 1, 0];
    for (let i = 0; i < n; i++) {
      out.pos.push([s.east[i] || 0, s.altitude[i] || 0, -(s.north[i] || 0)]);
      const th = s.theta[i], ph = s.phi[i];
      // OpenRocket's theta is the elevation (pi/2 = straight up) and phi the compass heading (0 = north).
      if (th !== null && ph !== null && !Number.isNaN(th) && !(out.deploy && s.t[i] > out.deploy)) last = norm3([Math.cos(th) * Math.sin(ph), Math.sin(th), -Math.cos(th) * Math.cos(ph)]);
      else if (out.deploy && s.t[i] > out.deploy) last = norm3([last[0] * 0.95 + 0.6, last[1] * 0.9, last[2] * 0.95]); // swings toward horizontal under the canopy
      out.dir.push(last);
    }
    const xs = out.pos.map((p) => p[0]), zs = out.pos.map((p) => p[2]), ys = out.pos.map((p) => p[1]);
    out.ext = Math.max(Math.max(...xs) - Math.min(...xs), Math.max(...zs) - Math.min(...zs), Math.max(...ys), 10);
    out.ctr = [(Math.max(...xs) + Math.min(...xs)) / 2, Math.max(...ys) / 2, (Math.max(...zs) + Math.min(...zs)) / 2];
    return out;
  })() : null;

  // State and controls.
  const cam = { yaw: 0.7, pitch: 0.25, dist: 2.4 * L, target: [0, L / 2, 0] };
  let explode = 0, hlPart = -1, playing = !!F, tNow = 0, speed = 1, camMode = F ? 'follow' : 'static', lastFrame = performance.now();
  const explodeSl = el('input', { type: 'range', min: 0, max: 100, value: 0 });
  explodeSl.addEventListener('input', () => { explode = +explodeSl.value / 100; draw(); });
  const list = el('div', { class: 'v3dparts' });
  parts.forEach((p, i) => { if (!p.tris) return; const row = el('div', { class: 'v3dpart' }, p.name); row.addEventListener('mouseenter', () => { hlPart = i; draw(); }); row.addEventListener('mouseleave', () => { hlPart = -1; draw(); }); list.append(row); });
  for (const m of meta.masses || []) list.append(el('div', { class: 'v3dpart mass' }, `${m.label} (${m.g.toFixed(0)} g)`));
  const ctrls = el('div', { class: 'flow g4' });
  const resetB = W.button('Reset View', () => { cam.yaw = 0.7; cam.pitch = 0.25; cam.dist = camMode === 'whole' && F ? F.ext * 2.4 : 2.4 * L; draw(); });
  ctrls.append(resetB, el('span', {}, 'Explode:'), explodeSl);
  let timeSl = null, playB = null;
  if (F) {
    timeSl = el('input', { type: 'range', min: 0, max: 1000, value: 0, style: { width: '280px' } });
    timeSl.addEventListener('input', () => { tNow = +timeSl.value / 1000 * F.t[F.n - 1]; playing = false; playB.textContent = 'Play'; draw(); });
    playB = W.button('Pause', () => { playing = !playing; if (playing && tNow >= F.t[F.n - 1]) tNow = 0; playB.textContent = playing ? 'Pause' : 'Play'; lastFrame = performance.now(); loop(); });
    const sp = W.combo([{ value: 1, label: '1x' }, { value: 2, label: '2x' }, { value: 5, label: '5x' }, { value: 10, label: '10x' }], 1, { width: 60 });
    sp.addEventListener('change', () => { speed = +sp.value; });
    const cm = W.combo([{ value: 'follow', label: 'Follow the rocket' }, { value: 'whole', label: 'Whole flight' }, { value: 'pad', label: 'From the pad' }], 'follow', { width: 150 });
    cm.addEventListener('change', () => { camMode = cm.value; cam.dist = camMode === 'whole' ? F.ext * 2.4 : camMode === 'pad' ? 0 : 3 * L; draw(); });
    ctrls.append(el('span', { style: { width: '12px' } }), playB, timeSl, sp, cm);
  }
  box.append(el('div', { class: 'v3dmain' }, stage, el('div', { class: 'v3dside' }, el('div', { class: 'tblhead' }, 'Parts'), list)), ctrls,
    W.hint('Drag to orbit, wheel or pinch to zoom, right-drag to tilt. Hover a part to find it.' + (F ? ' The rocket is drawn to scale; in Whole flight it is enlarged so you can see it.' : ''), true));

  // Input
  let drag = null;
  canvas.addEventListener('contextmenu', (e) => e.preventDefault());
  canvas.addEventListener('pointerdown', (e) => { canvas.setPointerCapture(e.pointerId); drag = { x: e.clientX, y: e.clientY }; });
  canvas.addEventListener('pointermove', (e) => { if (!drag) return; cam.yaw -= (e.clientX - drag.x) * 0.008; cam.pitch = Math.max(-1.45, Math.min(1.45, cam.pitch + (e.clientY - drag.y) * 0.008)); drag = { x: e.clientX, y: e.clientY }; draw(); });
  canvas.addEventListener('pointerup', () => { drag = null; });
  canvas.addEventListener('wheel', (e) => { e.preventDefault(); cam.dist *= e.deltaY < 0 ? 1 / 1.15 : 1.15; draw(); }, { passive: false });

  const at = (t) => { // interpolated pose at time t
    if (!F) return null;
    let i = 0; while (i < F.n - 2 && F.t[i + 1] < t) i++;
    const f = Math.max(0, Math.min(1, (t - F.t[i]) / ((F.t[i + 1] - F.t[i]) || 1)));
    const lerp = (a, b) => a.map((x, j) => x + (b[j] - x) * f);
    return { pos: lerp(F.pos[i], F.pos[i + 1]), dir: norm3(lerp(F.dir[i], F.dir[i + 1])), alt: F.alt[i] + (F.alt[i + 1] - F.alt[i]) * f, v: F.v[i] + (F.v[i + 1] - F.v[i]) * f, i };
  };

  function drawMesh(bufs, Mw, VP, eye, exAmt, hl) {
    gl.useProgram(prog);
    gl.uniformMatrix4fv(U(prog, 'M'), false, Mw); gl.uniformMatrix4fv(U(prog, 'VP'), false, VP); gl.uniform3fv(U(prog, 'eye'), eye);
    gl.uniform1f(U(prog, 'ex'), exAmt); gl.uniform1f(U(prog, 'hl'), hl);
    for (const [b, nm, sz] of [[bufs.p, 'p', 3], [bufs.n, 'n', 3], [bufs.c, 'c', 3], [bufs.e, 'e', 3], [bufs.id, 'id', 1]]) { const a = A(prog, nm); gl.bindBuffer(gl.ARRAY_BUFFER, b); gl.enableVertexAttribArray(a); gl.vertexAttribPointer(a, sz, gl.FLOAT, false, 0, 0); }
    gl.drawArrays(gl.TRIANGLES, 0, bufs.count);
    for (const nm of ['p', 'n', 'c', 'e', 'id']) gl.disableVertexAttribArray(A(prog, nm));
  }
  function drawLines(pts, col, VP, mode) {
    gl.useProgram(lprog); gl.uniformMatrix4fv(U(lprog, 'VP'), false, VP); gl.uniform4fv(U(lprog, 'col'), col);
    gl.bindBuffer(gl.ARRAY_BUFFER, lineBuf); gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(pts), gl.DYNAMIC_DRAW);
    const a = A(lprog, 'p'); gl.enableVertexAttribArray(a); gl.vertexAttribPointer(a, 3, gl.FLOAT, false, 0, 0);
    gl.drawArrays(mode === 'strip' ? gl.LINE_STRIP : gl.LINES, 0, pts.length / 3); gl.disableVertexAttribArray(a);
  }
  const niceStep = (v) => { const p = Math.pow(10, Math.floor(Math.log10(v))); const m = v / p; return (m < 2 ? 1 : m < 5 ? 2 : 5) * p; };

  function draw() {
    if (!box.isConnected) return;
    const dpr = Math.min(2, window.devicePixelRatio || 1), Wd = stage.clientWidth, Hd = stage.clientHeight;
    if (Wd < 20 || Hd < 20) return;
    if (canvas.width !== Math.round(Wd * dpr)) { canvas.width = over.width = Math.round(Wd * dpr); canvas.height = over.height = Math.round(Hd * dpr); }
    const pose = at(tNow);
    const scale = F && camMode === 'whole' ? Math.max(1, F.ext / (L * 12)) : 1;
    let rocketPos = [0, L / 2, 0], dir = [0, 1, 0];
    if (pose) { rocketPos = [pose.pos[0], pose.pos[1] + L * scale / 2, pose.pos[2]]; dir = pose.dir; }
    if (camMode === 'follow') cam.target = rocketPos;
    else if (camMode === 'whole') cam.target = F.ctr;
    else if (camMode === 'pad') cam.target = rocketPos;
    else cam.target = [0, L / 2 + (explode * secs.length * gap * k) / 2 * 0, 0];
    let eye;
    if (camMode === 'pad') eye = [8 * L, 1.6, 8 * L];
    else eye = [cam.target[0] + cam.dist * Math.cos(cam.pitch) * Math.sin(cam.yaw), cam.target[1] + cam.dist * Math.sin(cam.pitch), cam.target[2] + cam.dist * Math.cos(cam.pitch) * Math.cos(cam.yaw)];
    const far = Math.max(cam.dist * 60, F ? F.ext * 6 : 10), near = Math.max(0.005, Math.min(cam.dist, Math.hypot(eye[0] - cam.target[0], eye[1] - cam.target[1], eye[2] - cam.target[2])) * 0.02);
    const VP = M4.mul(M4.persp(40 * Math.PI / 180, Wd / Hd, near, far), M4.look(eye, cam.target, [0, 1, 0]));
    gl.viewport(0, 0, canvas.width, canvas.height);
    gl.clearColor(0.11, 0.12, 0.15, 1); gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT); gl.enable(gl.DEPTH_TEST);
    // Ground grid: fine around the rocket, coarse for a flight.
    const ext = F ? Math.max(F.ext, 50) * 1.3 : Math.max(L * 1.5, 0.5), step = niceStep(ext / 12), cx0 = F ? Math.round(F.ctr[0] / step) * step : 0, cz0 = F ? Math.round(F.ctr[2] / step) * step : 0;
    const g = [];
    for (let i = -12; i <= 12; i++) { g.push(cx0 + i * step, 0, cz0 - 12 * step, cx0 + i * step, 0, cz0 + 12 * step, cx0 - 12 * step, 0, cz0 + i * step, cx0 + 12 * step, 0, cz0 + i * step); }
    drawLines(g, [0.35, 0.4, 0.48, 1], VP);
    drawLines([0, 0, 0, step * 2, 0, 0, 0, 0, 0, 0, 0, -step * 2], [0.85, 0.35, 0.3, 1], VP); // east (red) and north
    if (F) {
      const pts = F.pos.flatMap((p) => p), upto = pose ? pose.i + 1 : 0;
      drawLines(pts, [0.55, 0.6, 0.7, 1], VP, 'strip');
      if (upto > 1) drawLines(pts.slice(0, upto * 3), [1, 0.78, 0.3, 1], VP, 'strip');
    } else drawLines([0, 0, 0, 0, L * 1.3, 0], [0.6, 0.62, 0.66, 1], VP); // launch rail
    const Mw = M4.mul(M4.pose(dir, rocketPos), bodyM(scale));
    drawMesh(rocketBufs, Mw, VP, eye, explode, hlPart);
    const deployed = F && F.deploy && tNow >= F.deploy;
    if (deployed) {
      const Mc = M4.mul(M4.pose([0, 1, 0], [rocketPos[0], rocketPos[1] + 0.2 * L * scale, rocketPos[2]]), bodyM(scale));
      drawMesh(chute, Mc, VP, eye, 0, -1);
      drawLines([...rocketPos, rocketPos[0], rocketPos[1] + 0.6 * L * scale, rocketPos[2]], [0.9, 0.9, 0.9, 1], VP);
    }
    // Overlay: time, altitude, speed, phase.
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0); ctx.clearRect(0, 0, Wd, Hd);
    ctx.font = '12px ' + getComputedStyle(document.body).fontFamily; ctx.fillStyle = '#d8dee9';
    ctx.fillText(meta.caption || '', 10, 18);
    if (pose) {
      const phase = tNow < (F.burnout || 0) ? 'Boost' : F.apogee && tNow < F.apogee ? 'Coast' : deployed ? 'Under parachute' : 'Falling';
      ctx.font = 'bold 13px ' + getComputedStyle(document.body).fontFamily;
      ctx.fillText(`t = ${tNow.toFixed(1)} s   ${(pose.alt / 0.3048).toFixed(0)} ft   ${Math.abs(pose.v).toFixed(1)} m/s   ${phase}`, 10, Hd - 12);
      if (timeSl && playing) timeSl.value = Math.round(tNow / F.t[F.n - 1] * 1000);
    }
  }
  function loop() {
    if (!box.isConnected) return;
    const now = performance.now(), dt = Math.min(0.1, (now - lastFrame) / 1000); lastFrame = now;
    if (playing && F) { tNow += dt * speed; if (tNow >= F.t[F.n - 1]) { tNow = F.t[F.n - 1]; playing = false; if (playB) playB.textContent = 'Play'; } }
    draw();
    if (playing) requestAnimationFrame(loop);
  }
  D.show(F ? 'Flight in 3D' : '3D view', box, ['Close'], { wide: true });
  new ResizeObserver(() => draw()).observe(stage);
  setTimeout(() => { draw(); if (playing) { lastFrame = performance.now(); loop(); } }, 30);
}

const Previews = {
  all: [],
  id: () => 'v' + Math.random().toString(36).slice(2, 10) + Date.now().toString(36),
  /** A preview box; masses = show point masses (Rocket Builder). */
  make(height, masses) {
    const id = Previews.id();
    const img = el('img', { draggable: 'false', alt: '' });
    const cad = W.cb('Team CAD model', S.info.meshUsesCad, { light: true, tip: 'On: show and export the team\'s CAD parts when the rocket is the ARC V2 or MOD3C airframe. Off: the generated body-of-revolution mesh.' });
    const mat = W.combo(S.info.printMaterials.map((m) => ({ value: m.id, label: m.label })), S.info.printMaterial, { tip: 'Print material of the ARC V2 rocket, for the printed mass shown here.', cls: 'dark printmat' });
    const box = el('div', { class: 'preview', style: { height: height + 'px' } }, img, el('div', { class: 'overlay' }, cad, mat));
    if (S.info.remote) { cad.setEnabled(false); mat.setEnabled(false); }
    cad.addEventListener('toggle', async () => { await api('/api/prefs', { body: { meshUsesCad: cad.checked } }); S.info.meshUsesCad = cad.checked; Previews.syncControls(); Previews.refreshAll(); });
    mat.addEventListener('change', async () => { await api('/api/prefs', { body: { printMaterial: mat.value } }); S.info.printMaterial = mat.value; Previews.syncControls(); Previews.refreshAll(); });
    // WebGL when the browser has it: the server sends the mesh once and every drag is drawn here.
    const glv = GL3D.ok && !store.get('gl.off', false) ? glViewer(box, id, masses) : null;
    if (glv) { img.style.display = 'none'; box.classList.add('gl'); }
    const p3 = glv ? W.button('3D View', () => open3D(p), { tip: 'Perspective view on a ground grid, exploded parts and a part list', cls: 'dark' }) : null;
    if (p3) box.querySelector('.overlay').prepend(p3);
    let pending = false, again = false;
    const refresh = () => {
      if (glv) { if (box.isConnected && box.offsetParent) glv.refresh(); return; }
      if (!box.isConnected || !box.offsetParent) return;
      if (pending) { again = true; return; }
      const w = box.clientWidth, h = box.clientHeight; if (w < 20 || h < 20) return;
      pending = true;
      const next = new Image();
      next.onload = next.onerror = () => { pending = false; if (next.naturalWidth) img.src = next.src; if (again) { again = false; refresh(); } };
      next.src = `/api/view/${id}.png?` + q({ w, h, s: Math.min(2, window.devicePixelRatio || 1), masses: masses ? 1 : 0, t: Date.now() });
    };
    let chain = Promise.resolve();
    const send = (type, e, extra = {}) => {
      const r = img.getBoundingClientRect();
      const body = JSON.stringify({ type, x: Math.round(e.clientX - r.left), y: Math.round(e.clientY - r.top), button: e.button, shift: e.shiftKey, alt: e.altKey, ctrl: e.ctrlKey, meta: e.metaKey, clicks: e.detail || 1, ...extra });
      chain = chain.then(() => fetch(`/api/view/${id}/event`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body })).catch(() => {});
      return chain;
    };
    let dragging = false, lastMove = 0;
    img.addEventListener('mousedown', (e) => {
      e.preventDefault(); dragging = true; send('press', e);
      const move = (ev) => { const now = Date.now(); if (now - lastMove < 30) return; lastMove = now; send('drag', ev, { button: e.button }).then(refresh); };
      const up = (ev) => { dragging = false; window.removeEventListener('mousemove', move); window.removeEventListener('mouseup', up); send('release', ev).then(refresh); };
      window.addEventListener('mousemove', move); window.addEventListener('mouseup', up);
    });
    img.addEventListener('contextmenu', (e) => e.preventDefault());
    img.addEventListener('dblclick', (e) => send('click', e, { clicks: 2 }).then(refresh));
    img.addEventListener('wheel', (e) => { e.preventDefault(); send('wheel', e, { delta: e.deltaY > 0 ? 1 : -1 }).then(() => setTimeout(refresh, 20)); }, { passive: false });
    new ResizeObserver(() => refresh()).observe(box);
    const p = { id, box, refresh, cad, mat, gl: glv,
      async load(body) { const r = await api(`/api/view/${id}/rocket`, { body: { ...body, masses: !!masses } }); refresh(); return r; },
      async clear() { await api(`/api/view/${id}/clear`, { body: { masses: !!masses } }); refresh(); } };
    Previews.all.push(p);
    setTimeout(refresh, 0);
    return p;
  },
  refreshAll() { Previews.all.forEach((p) => p.refresh()); },
  syncControls() { Previews.all.forEach((p) => { p.cad.checked = S.info.meshUsesCad; p.mat.value = S.info.printMaterial; }); },
};

/** LeaderboardPanel: "#", score, apogee, flight time, conditions. */
function leaderboard(title, scoreLabel) {
  const t = W.table([{ name: '#', w: 40 }, { name: scoreLabel }, { name: 'ARC score' }, { name: 'Apogee (m)' }, { name: 'Flight time (s)' }, { name: 'Conditions', w: null }], { sortable: false });
  const fs = W.titled(title, t);
  fs.classList.add('fill');
  fs.style.minHeight = '90px';
  fs.update = (rows) => t.setRows((rows || []).map((r) => ({ cells: [r.rank, r.score.toFixed(2), r.arc || '', r.apogeeM.toFixed(2), r.flightTimeS.toFixed(2), r.detail] })));
  fs.clear = () => t.setRows([]);
  // JTable column widths: 40 / 90 / 100 / 110 / 420 preferred, the rest shared out like AUTO_RESIZE_SUBSEQUENT_COLUMNS.
  const cols = t.querySelectorAll('th');
  [null, '14%', '15%', '14%', '14%', null].forEach((w, i) => { if (w) cols[i].style.width = w; });
  cols[2].title = 'ARC score: |apogee - target| ft + 4 per second outside the time window (lower is better). The top rows get +/- (one sd) from re-flights with other gusts when the run ends.';
  fs.update([]);
  return fs;
}

/** RocketOptionsPanel: "Rocket options (blank = as saved in the .ork)". */
function rocketOptions(prefix) {
  const saved = store.get('opts.' + prefix, {});
  const motor = W.tf(16, saved.motor || ''), delay = W.tf(4, saved.delayS ?? '');
  const payload = W.combo([], ''), chute = W.combo([], ''), cord = W.combo([], ''), print = W.combo([], '');
  payload.style.width = '100%'; chute.style.width = '100%';
  const cordLen = W.tf(4, saved.cordLengthM ?? ''), ballast = W.tf(5, saved.ballastG ?? '');
  const overrides = W.cb('also replace mass overrides', !!saved.printReplacesOverrides);
  const pick = W.button('Pick motor...', async () => { const m = await pickMotor(motor.value); if (m) { motor.value = m.manufacturerShort + '|' + m.designation; if (delay.value === '' && m.delays && m.delays.length) delay.value = m.delays[0]; save(); } });
  const reset = W.button('Reset', () => { motor.value = ''; delay.value = ''; payload.value = ''; chute.value = ''; cord.value = ''; cordLen.value = ''; ballast.value = ''; print.value = ''; overrides.checked = false; save(); });
  const f = W.form();
  f.row('Motor:', el('div', { class: 'flow g4' }, motor, pick, 'delay (s):', delay, reset));
  f.row('Payload:', payload);
  f.row('Parachute:', chute);
  f.row('Shock cord:', el('div', { class: 'flow g4' }, cord, 'length (m):', cordLen));
  f.row('Ballast (g):', el('div', { class: 'flow g4' }, ballast, 'total, split over the ballast components'));
  f.row('Print profile:', el('div', { class: 'flow g4' }, print, overrides));
  const box = W.titled('Rocket options (blank = as saved in the .ork)', f);
  const fill = () => {
    const lib = S.lib; if (!lib) return;
    const s = store.get('opts.' + prefix, {});
    const none = { value: '', label: '(as in the .ork)' };
    payload.setItems([none, ...lib.payloads.map((x) => ({ value: x.id, label: `${x.name} (${fmt(x.totalMassKg * 1000, 1)} g)` }))], s.payload || '');
    chute.setItems([none, ...lib.parachutes.map((x) => ({ value: x.id, label: x.label + (x.massKg ? `, ${fmt(x.massKg * 1000, 1)} g` : '') }))], s.parachute || '');
    cord.setItems([none, ...lib.cords.map((x) => ({ value: x.id, label: `${x.name} (${fmt(x.gramsPerMetre, 2)} g/m)` }))], s.cord || '');
    print.setItems([none, ...lib.printProfiles.map((x) => ({ value: x.id, label: x.name }))], s.printProfile || '');
    cord.style.width = '300px'; print.style.width = '300px';
  };
  const read = () => {
    const o = {};
    if (motor.value.trim()) o.motor = motor.value.trim();
    if (delay.value.trim()) o.delayS = parseFloat(delay.value);
    if (payload.value) o.payload = payload.value;
    if (chute.value) o.parachute = chute.value;
    if (cord.value) o.cord = cord.value;
    if (cordLen.value.trim()) o.cordLengthM = parseFloat(cordLen.value);
    if (ballast.value.trim()) o.ballastG = parseFloat(ballast.value);
    if (print.value) o.printProfile = print.value;
    if (overrides.checked) o.printReplacesOverrides = true;
    return o;
  };
  const save = () => store.set('opts.' + prefix, read());
  [motor, delay, cordLen, ballast].forEach((x) => x.addEventListener('input', save));
  [payload, chute, cord, print].forEach((x) => x.addEventListener('change', save));
  overrides.addEventListener('toggle', save);
  box.read = read; box.fill = fill;
  OptionPanels.push(box);
  fill();
  return box;
}
const OptionPanels = [];

/** SiteSelector: preset combo + lat/lon/alt + Use Current Location. */
function siteSelector(prefix) {
  const sites = S.info.sites;
  const opt = (s) => ({ value: s.id, label: s.label });
  const combo = W.combo([...sites.slice(0, 2).map(opt), { value: 'CUSTOM', label: 'Custom...' }, ...sites.slice(2).map(opt)], sites[0].id);
  combo.title = S.info.sitesNote || '';
  combo.style.width = '275px';
  const lat = W.spin(39.0, -90, 90, 0.0001, { decimals: 5, width: 90 }), lon = W.spin(-76.1, -180, 180, 0.0001, { decimals: 5, width: 90 }), alt = W.spin(100, -500, 10000, 1, { decimals: 0, width: 70 });
  const locate = W.button('Use Current Location', async () => {
    locate.disabled = true; locate.textContent = 'Locating...';
    try { const r = await api('/api/location', { quiet: true }); combo.value = 'CUSTOM'; lat.value = r.lat; lon.value = r.lon; alt.value = r.altM; sync(); }
    catch (e) { logLine('Could not resolve current location: ' + e.message); D.message('Location unavailable', 'Could not resolve current location:\n' + e.message, 'warn'); }
    finally { locate.disabled = false; locate.textContent = 'Use Current Location'; }
  }, { tip: "Resolve this machine's current position (on-device fix if available, otherwise an IP-geolocation approximation) and fill it in as a Custom site." });
  const sync = () => {
    const custom = combo.value === 'CUSTOM';
    [lat, lon, alt].forEach((s) => s.setEnabled(custom));
    const p = sites.find((s) => s.id === combo.value);
    if (p) { lat.value = p.lat; lon.value = p.lon; alt.value = p.altM; }
    store.set('site.' + prefix, { id: combo.value, lat: lat.value, lon: lon.value, alt: alt.value });
  };
  const sv = store.get('site.' + prefix, null);
  if (sv) { combo.value = sv.id; if (sv.id === 'CUSTOM') { lat.value = sv.lat; lon.value = sv.lon; alt.value = sv.alt; } }
  combo.addEventListener('change', sync);
  [lat, lon, alt].forEach((s) => s.addEventListener('change', () => store.set('site.' + prefix, { id: combo.value, lat: lat.value, lon: lon.value, alt: alt.value })));
  sync();
  if (sv && sv.id === 'CUSTOM') { lat.value = sv.lat; lon.value = sv.lon; alt.value = sv.alt; }
  const box = el('div', { class: 'flow' }, combo, 'lat:', lat, 'lon:', lon, 'alt(m):', alt, locate);
  box.site = () => combo.value === 'CUSTOM' ? { id: 'CUSTOM', label: 'Custom site', lat: lat.value, lon: lon.value, altM: alt.value } : combo.value;
  /** Late-March conditions belong to one field: show it and lock the choice. */
  box.lock = (on) => { if (on) { combo.value = sites[0].id; sync(); } combo.setEnabled(!on); locate.disabled = on; };
  box.coords = () => combo.value === 'CUSTOM' ? { lat: lat.value, lon: lon.value, altM: alt.value } : sites.find((s) => s.id === combo.value);
  return box;
}

/** MultiSiteSelector: SPAAR, MDRA, one NAR club and Custom check boxes. */
function multiSiteSelector() {
  const sites = S.info.sites.slice(0, 2), clubs = S.info.sites.slice(2);
  const saved = store.get('sweep.sites2', { MDRA_SOD_FARM: true, SPAAR_LANCASTER: true, CUSTOM: false, lat: 39.0, lon: -76.1, alt: 100 });
  const boxes = sites.map((s) => { const c = W.cb(s.label, saved[s.id] !== false); c.siteId = s.id; return c; });
  const nar = W.cb('NAR club:', !!saved.NAR && !!saved.NARID), club = W.combo(clubs.map((c) => ({ value: c.id, label: c.label })), saved.NARID || clubs[0].id);
  club.style.width = '275px'; club.title = S.info.sitesNote || '';
  const custom = W.cb('Custom...', !!saved.CUSTOM);
  const lat = W.spin(saved.lat ?? 39.0, -90, 90, 0.0001, { decimals: 5, width: 90 }), lon = W.spin(saved.lon ?? -76.1, -180, 180, 0.0001, { decimals: 5, width: 90 }), alt = W.spin(saved.alt ?? 100, -500, 10000, 1, { decimals: 0, width: 70 });
  const save = () => { const o = { NAR: nar.checked, NARID: club.value, CUSTOM: custom.checked, lat: lat.value, lon: lon.value, alt: alt.value }; boxes.forEach((b) => { o[b.siteId] = b.checked; }); store.set('sweep.sites2', o); };
  const en = () => { [lat, lon, alt].forEach((s) => s.setEnabled(custom.checked)); club.setEnabled(nar.checked); };
  nar.addEventListener('toggle', () => { en(); save(); }); club.addEventListener('change', save);
  custom.addEventListener('toggle', () => { en(); save(); });
  boxes.forEach((b) => b.addEventListener('toggle', save));
  [lat, lon, alt].forEach((s) => s.addEventListener('change', save));
  en();
  const locate = W.button('Use Current Location', async () => {
    locate.disabled = true; locate.textContent = 'Locating...';
    try { const r = await api('/api/location', { quiet: true }); custom.checked = true; en(); lat.value = r.lat; lon.value = r.lon; alt.value = r.altM; save(); }
    catch (e) { logLine('Could not resolve current location: ' + e.message); D.message('Location unavailable', 'Could not resolve current location:\n' + e.message, 'warn'); }
    finally { locate.disabled = false; locate.textContent = 'Use Current Location'; }
  }, { tip: "Resolve this machine's current position (on-device fix if available, otherwise an IP-geolocation approximation), check Custom, and fill it in." });
  const box = el('div', { class: 'flow' }, ...boxes, nar, club, custom, 'lat:', lat, 'lon:', lon, 'alt(m):', alt, locate);
  box.sites = () => { const out = boxes.filter((b) => b.checked).map((b) => b.siteId); if (nar.checked) out.push(club.value); if (custom.checked) out.push({ id: 'CUSTOM', label: 'Custom site', lat: lat.value, lon: lon.value, altM: alt.value }); return out; };
  box.specs = () => { const out = boxes.filter((b) => b.checked).map((b) => b.siteId); if (nar.checked) out.push(club.value); if (custom.checked) out.push(`CUSTOM:${lat.value}|${lon.value}|${alt.value}`); return out; };
  box.setSites = (list) => {
    boxes.forEach((b) => { b.checked = false; }); custom.checked = false; nar.checked = false;
    for (const s of list) { const b = boxes.find((x) => x.siteId === s.id); if (b) b.checked = true; else if (clubs.some((c) => c.id === s.id) && !nar.checked) { nar.checked = true; club.value = s.id; } else { custom.checked = true; lat.value = s.lat; lon.value = s.lon; alt.value = s.altM; } }
    en(); save();
  };
  return box;
}

/**
 * Inspect Rocket: fills the ballast / parachute / fin set combos and the preview, with the rocket options applied,
 * so the parachute and shock cord listed are the ones the engine will fly. Changing an option re-inspects.
 */
function inspector(field, preview, engineName, opts) {
  const ballast = W.combo([], ''), chute = W.combo([], ''), fins = W.combo([], '');
  [ballast, chute, fins].forEach((c) => { c.setEnabled(false); c.style.width = '100%'; });
  const recovery = el('div', { class: 'hintline' }, '');
  const state = { inspected: null };
  const inspect = async (quietly) => {
    const path = field.value.trim();
    if (!path) { if (!quietly) D.message('Missing input', 'Please choose a rocket .ork file.', 'warn'); return; }
    const keep = state.inspected === path ? { b: ballast.value, c: chute.value, f: fins.value } : null;
    let r;
    try { r = await api('/api/inspect', { body: { path, view: preview.id, options: opts ? opts.read() : {} }, quiet: true }); } catch (e) { if (!quietly) D.message('Error', 'Could not inspect rocket: ' + e.message, 'err'); return; }
    preview.refresh();
    ballast.setItems(r.masses.map((x) => ({ value: x.id, label: x.label })), keep ? keep.b : r.ballast);
    chute.setItems(r.parachutes.map((x) => ({ value: x.id, label: x.label })), keep ? keep.c : r.parachute);
    fins.setItems(r.fins.map((x) => ({ value: x.id, label: x.label })), keep ? keep.f : r.finSet);
    ballast.setEnabled(r.masses.length > 0); chute.setEnabled(r.parachutes.length > 0); fins.setEnabled(r.fins.length > 0);
    recovery.textContent = (r.optionsError ? 'Rocket options: ' + r.optionsError + ' ' : '') + (r.recovery || '');
    recovery.style.color = r.optionsError ? '#b01c2e' : '';
    const again = state.inspected === path;
    state.inspected = path;
    if (quietly && again) return;
    logLine(engineName === 2
      ? `Inspected ${r.file}: found ${r.masses.length} mass component(s), ${r.parachutes.length} parachute(s), ${r.fins.length} trapezoidal fin set(s). Defaults pre-selected -- override any of them below if the guess is wrong.`
      : `Inspected ${r.file}: found ${r.masses.length} mass component(s), ${r.parachutes.length} parachute(s), ${r.fins.length} trapezoidal fin set(s).`);
    if (!r.fins.length) logLine(engineName === 2 ? "WARNING: no trapezoidal fin sets found -- Design Solver needs one to drive fin height/sweep. If your fins are a different shape (freeform/elliptical), this engine can't solve fin geometry for this rocket."
      : 'WARNING: no trapezoidal fin sets found -- Weather-Driven Design needs one, same as Design Solver.');
  };
  const button = W.button('Inspect Rocket', () => inspect(false));
  // A rocket option changed after inspecting: list the components again as they'll now fly.
  if (opts) { let t = null; opts.addEventListener('change', () => { if (!state.inspected) return; clearTimeout(t); t = setTimeout(() => inspect(true), 300); }); }
  return { button, ballast, chute, fins, state, recovery,
    selection: () => ({ ballast: ballast.value || null, parachute: chute.value || null, finSet: fins.value || null }) };
}

function requireFile(field, label) {
  const p = field.value.trim();
  if (!p) { D.message('Missing input', 'Please choose a ' + label + '.', 'warn'); return null; }
  return p;
}

/** Late March at SPAAR, 2 pm (the default) or another launch time, or the tab's own conditions; apply(typical day, or null for the tab's own), now and on each change. */
function conditionsBox(key, other, apply) {
  const { hour, hours } = S.info.lateMarch, first = hours.find((h) => h.hour === hour);
  const value = (h) => (h.hour === hour ? 'march' : 'march' + h.hour);
  const box = W.combo([{ value: 'march', label: first.label + ' (default)' }, ...hours.filter((h) => h !== first).map((h) => ({ value: value(h), label: h.label })), { value: 'own', label: other }],
    store.get('f.' + key, 'march'));
  box.day = () => hours.find((h) => value(h) === box.value) || null;
  box.fields = () => ({ lateMarch: !!box.day(), ...(box.day() ? { lateMarchHour: box.day().hour } : {}) });
  box.addEventListener('change', () => { store.set('f.' + key, box.value); apply(box.day()); });
  apply(box.day());
  return box;
}
const LATE_MARCH_HINT = 'Late March solves for the median of about 190 real days (dry, wind up to 20 mph) at that launch time, 20 to 31 March 2007 to 2026, with the wind measured at Lancaster Airport, then flies the design on every one of them and reports how often it scores.';

// ================================================================== Design Solver (buildDesignTab)
function engine2Tab() {
  const ork = P.ork('engine2.orkFile');
  const preview = Previews.make(180, false);
  const site = siteSelector('engine2');
  const sp = (key, v, mn, mx, st, w) => P.spin('engine2.' + key, W.spin(v, mn, mx, st, { width: w || 100 }));
  const targetApogee = sp('targetApogee', 243.84, 0, 100000, 1), tMin = sp('targetTimeMin', 37.5, 0, 600, 0.5), tMax = sp('targetTimeMax', 39.5, 0, 600, 0.5);
  const windAvg = sp('windAvg', 3.8, 0, 20, 0.1), windStd = sp('windStdDev', 0.6, 0, 5, 0.1), turb = sp('turbulencePct', 17, 0, 50, 0.5), windDir = sp('windDir', 270, 0, 360, 0.5),
    tempC = sp('tempC', 7.06, -50, 60, 0.5), press = sp('pressureMbar', 999.76, 800, 1100, 0.5);
  const conditions = conditionsBox('engine2.conditions', 'Entered below', (m) => {
    const on = !!m;
    site.lock(on);
    if (on) { windAvg.setValue(m.windAvg); windStd.setValue(m.windStdDev); turb.setValue(m.turbulencePct); windDir.setValue(m.windDir); tempC.setValue(m.tempC); press.setValue(m.pressureMbar); }
    [windAvg, windStd, turb, windDir, tempC, press].forEach((x) => x.setEnabled(!on));
  });
  const maxBallast = sp('maxBallastKg', 5, 0, 1000, 0.5), maxFin = sp('maxFinHeightM', 0.5, 0.01, 10, 0.05), maxHole = sp('maxHoleRadiusIn', 3.5, 0, 4, 0.1),
    maxPasses = P.spin('engine2.maxSolverPasses', W.spin(1000, 1, 100000, 50, { decimals: 0, width: 100 }));
  [targetApogee, tMin, tMax, windAvg, windStd, turb, windDir, tempC, press, maxBallast, maxFin, maxHole, maxPasses].forEach((s) => { s.style.width = '100%'; });
  const outDir = P.text('engine2.outDir', W.tf(0, ''));
  const big = W.button('Big rocket? Use larger bounds', () => { maxBallast.setValue(25); maxFin.setValue(1.2); });
  const opts = rocketOptions('engine2');
  const ins = inspector(ork, preview, 2, opts);

  const rf = W.form();
  rf.row('Rocket (.ork) file:', fileRow(ork, 'ork'));
  rf.row('', opts);
  rf.row('', el('div', {}, ins.button));
  rf.row('Ballast component:', ins.ballast);
  rf.row('Parachute (held fixed):', ins.chute);
  rf.row('Fin set to solve:', ins.fins);
  rf.row('', ins.recovery);
  const tf = W.form();
  tf.row('Target apogee (m):', targetApogee); tf.row('Target flight time min (s):', tMin); tf.row('Target flight time max (s):', tMax); tf.row('Launch site:', site);
  const ef = W.form();
  ef.row('Conditions:', conditions); ef.row('', W.hint(LATE_MARCH_HINT));
  ef.row('Wind average (m/s):', windAvg); ef.row('Wind std dev (m/s):', windStd); ef.row('Turbulence intensity (%):', turb); ef.row('Wind direction (deg):', windDir);
  ef.row('Temperature (C):', tempC); ef.row('Pressure (mbar):', press);
  const bf = W.form();
  bf.row('Max ballast (kg):', maxBallast); bf.row('Max fin height (m):', maxFin);
  bf.row('Max parachute center hole radius (in, 4 in = 8 in diameter max):', maxHole); bf.row('Max solver passes (ballast+fin+hole rounds):', maxPasses);
  bf.row('', el('div', {}, big));
  bf.row(`Output folder (blank = "${S.info.folders.solves}" next to the rocket file):`, dirRow(outDir));
  bf.row('CAD parts:', meshSourceCheck('Use the team CAD model (ARC V2, MOD3C) for the exported parts (unchecked = generated solids)'));
  const grouped = el('div', {}, W.group('Rocket & components', rf), W.group('Targets & launch site', tf), W.group('Conditions to design for', ef), W.group('Search bounds', bf));

  const board = leaderboard('Closest simulation to target seen so far (live)', 'Error score');
  const run = W.button('Solve Ballast + Fin Height + Parachute Hole', () => {
    if (!ins.state.inspected) return D.message('Not inspected yet', "Click 'Inspect Rocket' first so the solver knows which ballast/parachute/fin set to use.", 'warn');
    board.clear();
    Jobs.start('/api/jobs/design', {
      path: ork.value.trim(), options: opts.read(), selection: ins.selection(), outDir: outDir.value.trim(), useCad: S.info.meshUsesCad, ...conditions.fields(),
      env: { site: site.site(), windAvg: windAvg.value, windStdDev: windStd.value, turbulencePct: turb.value, windDir: windDir.value, tempC: tempC.value, pressureMbar: press.value },
      targets: { apogeeM: targetApogee.value, timeMinS: tMin.value, timeMaxS: tMax.value },
      bounds: { maxBallastKg: maxBallast.value, maxFinHeightM: maxFin.value, maxHoleRadiusIn: maxHole.value, maxPasses: maxPasses.value },
    }, (j) => board.update(j.boards && j.boards.main), (j) => { if (j.state === 'done' && j.result) designSummary('Design Solver: solved design', j.result); });
  }, { primary: true });
  const top = el('div', { class: 'fill' }, preview.box, el('div', { class: 'scroll fill' }, grouped));
  return el('div', { class: 'pad fill' }, W.split(top, board, { weight: 0.6, key: 'e2' }), el('div', { class: 'buttonrow' }, run));
}

/** What the window prints as "=== FINAL DESIGN ===", shown as a message box (browser mode has no Log). */
function designSummary(title, r, extra) {
  const ft = (m) => (m / 0.3048).toFixed(1);
  const lines = [
    `Ballast: ${r.ballastG.toFixed(1)} g`,
    `Fin height: ${r.finHeightMm.toFixed(1)} mm (sweep ${r.fixedSweepMm.toFixed(1)} mm, unchanged)`,
    `Parachute center hole: ${r.holeRadiusIn.toFixed(2)} in radius`,
    r.apogeeM == null ? 'Apogee: -' : `Apogee: ${r.apogeeM.toFixed(2)} m (${ft(r.apogeeM)} ft)${r.apogeeOk ? '' : '  -- outside tolerance'}`,
    r.flightTimeS == null ? 'Flight time: -' : `Flight time: ${r.flightTimeS.toFixed(2)} s${r.timeOk ? '' : '  -- outside the window'}`,
  ];
  if (r.arcScore) lines.push(`ARC score: ${r.arcScore} (one sd over ${r.arcFlights} re-flights with other gusts and +/-10% wind)`);
  if (r.lateMarch) lines.push('', r.lateMarch);
  if (r.savedOrk) lines.push('', 'Saved: ' + r.savedOrk);
  if (r.partsDir) lines.push('Parts: ' + r.partsDir);
  if (extra && extra.runDir) lines.push('Run folder: ' + extra.runDir);
  D.message(title, lines.join('\n'));
}

/** MeshSourceCheckBox: the app-wide "use the team CAD model" switch. */
function meshSourceCheck(label) {
  const c = W.cb(label, S.info.meshUsesCad);
  if (S.info.remote) c.setEnabled(false);
  c.addEventListener('toggle', async () => { await api('/api/prefs', { body: { meshUsesCad: c.checked } }); S.info.meshUsesCad = c.checked; Previews.syncControls(); Previews.refreshAll(); MeshChecks.forEach((x) => { x.checked = c.checked; }); });
  MeshChecks.push(c);
  return c;
}
const MeshChecks = [];

// ================================================================== Weather-Driven Design (buildWeatherTab)
function engine3Tab() {
  const opts = rocketOptions('engine3');
  const site = siteSelector('engine3');
  const status = el('span', { style: { color: '#808080' } }, 'Not fetched yet.');
  const spinw = (v, mn, mx, st) => { const s = W.spin(v, mn, mx, st); s.style.width = '100%'; return s; };
  const windAvg = spinw(0, 0, 100, 0.1), windGust = spinw(0, 0, 150, 0.1), windStd = spinw(0.5, 0, 20, 0.1), turb = spinw(17, 0, 50, 0.5),
    windDir = spinw(0, 0, 360, 0.5), temp = spinw(15, -50, 60, 0.5), press = spinw(1013.25, 800, 1100, 0.5);
  let reading = null;
  const apply = (r) => {
    reading = r;
    windAvg.value = r.windAvg; windGust.value = r.windGust; windStd.value = r.windStdDevEstimate; windDir.value = r.windDir; temp.value = r.tempC; press.value = r.pressureMbar;
    status.textContent = `${r.location} -- "${r.condition}" -- fetched ${r.fetched}`;
    logLine(`Weather pulled for ${r.location}: wind ${r.windAvg.toFixed(2)} m/s (gust ${r.windGust.toFixed(2)} m/s), ${r.windDir.toFixed(0)} deg, ${r.tempC.toFixed(1)} C, ${r.pressureMbar.toFixed(1)} mbar -- "${r.condition}" (fetched ${r.fetched})`);
  };
  const fetchNow = W.button('Fetch Weather Now', async () => {
    if (!S.info.weatherKeySet) return D.message('Weather API key required', 'No weather API key is configured yet. Set one under File > Preferences (a free key is available at weatherapi.com) to use live weather pulls.', 'warn');
    status.textContent = 'Fetching...'; fetchNow.disabled = true;
    try { const c = site.coords(); apply(await api('/api/weather?' + q({ lat: c.lat, lon: c.lon, alt: c.altM || 0 }), { quiet: true })); }
    catch (e) { status.textContent = 'Fetch failed: ' + e.message; }
    finally { fetchNow.disabled = false; }
  });
  const tomorrow = new Date(Date.now() + 86400000);
  const date = W.tf(10, tomorrow.toISOString().slice(0, 10));
  const hour = W.spin(12, 0, 23, 1, { decimals: 0, width: 50 });
  const fetchFc = W.button('Fetch Forecast', async () => {
    if (!S.info.weatherKeySet) return D.message('Weather API key required', 'No weather API key is configured yet. Set one under File > Preferences.', 'warn');
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date.value.trim())) return D.message('Bad date', 'Date must be in yyyy-mm-dd format.', 'warn');
    status.textContent = 'Fetching forecast...'; fetchFc.disabled = true;
    try { const c = site.coords(); apply(await api('/api/weather?' + q({ lat: c.lat, lon: c.lon, alt: c.altM || 0, date: date.value.trim(), hour: hour.value }), { quiet: true })); }
    catch (e) { status.textContent = 'Forecast fetch failed: ' + e.message; }
    finally { fetchFc.disabled = false; }
  });
  const conditions = conditionsBox('engine4.conditions', 'Live weather or forecast', (m) => {
    const on = !!m;
    site.lock(on);
    [windAvg, windGust, windStd, turb, windDir, temp, press].forEach((x) => x.setEnabled(!on));
    fetchNow.disabled = on; fetchFc.disabled = on;
    if (on) {
      reading = { location: m.location, condition: m.condition };
      windAvg.value = m.windAvg; windGust.value = m.windGust; windStd.value = m.windStdDev; turb.value = m.turbulencePct; windDir.value = m.windDir; temp.value = m.tempC; press.value = m.pressureMbar;
      status.textContent = m.location + ': ' + m.condition;
    } else { reading = null; turb.value = 17; status.textContent = 'Not fetched yet.'; if (S.info.weatherKeySet) setTimeout(() => fetchNow.click(), 50); }
  });
  const wf = W.form();
  wf.row('Weather to design for:', conditions); wf.row('', W.hint(LATE_MARCH_HINT));
  wf.row('Launch site (weather pulled for this location):', site);
  wf.row('', el('div', {}, fetchNow));
  wf.row('Or plan for a future launch time:', el('div', { class: 'flow' }, 'Date (yyyy-mm-dd):', date, 'Hour (0-23, local time):', hour, fetchFc));
  wf.row('', W.hint("Forecasts are limited by your weatherapi.com plan's window (a few days ahead on the free tier) -- requesting further out returns an error. Fetching either current or forecast weather fills in the same fields below, which you can still hand-edit afterward."));
  wf.row('', status);
  wf.row('Wind average (m/s, from API -- editable):', windAvg);
  wf.row('Wind gust (m/s, from API -- editable):', windGust);
  wf.row('Wind std dev (m/s, ESTIMATED from gust -- override if you know better):', windStd);
  wf.row('Turbulence intensity (%, NOT from API -- typical default, override as needed):', turb);
  wf.row('Wind direction (deg, from API -- editable):', windDir);
  wf.row('Temperature (C, from API -- editable):', temp);
  wf.row("Pressure at the pad (mbar, from API and the site's height -- editable):", press);
  wf.row('', W.hint("Wind std dev isn't reported by the weather API -- it's estimated from the gust value ((gust - avg) / 2.5, a rough turbulence rule of thumb), pre-filled but editable. Turbulence intensity isn't reported either and defaults to 17% -- override both if you have better local knowledge (a nearby anemometer log, prior field experience, etc)."));

  const ork = P.ork('engine4.orkFile');
  const preview = Previews.make(160, false);
  const ins = inspector(ork, preview, 3, opts);
  const rf = W.form();
  rf.row('Rocket (.ork) file:', fileRow(ork, 'ork'));
  rf.row('', opts);
  rf.row('', el('div', {}, ins.button));
  rf.row('Ballast component:', ins.ballast); rf.row('Parachute (held fixed):', ins.chute); rf.row('Fin set to solve:', ins.fins);
  rf.row('', ins.recovery);
  const sp = (key, v, mn, mx, st, dec) => { const s = P.spin('engine4.' + key, W.spin(v, mn, mx, st, { decimals: dec })); s.style.width = '100%'; return s; };
  const targetApogee = sp('targetApogee', 243.84, 0, 100000, 1), tMin = sp('targetTimeMin', 37.5, 0, 600, 0.5), tMax = sp('targetTimeMax', 39.5, 0, 600, 0.5);
  const tf = W.form();
  tf.row('Target apogee (m):', targetApogee); tf.row('Target flight time min (s):', tMin); tf.row('Target flight time max (s):', tMax);
  const maxBallast = sp('maxBallastKg', 5, 0, 1000, 0.5), maxFin = sp('maxFinHeightM', 0.5, 0.01, 10, 0.05), maxHole = sp('maxHoleRadiusIn', 3.5, 0, 4, 0.1),
    maxPasses = sp('maxSolverPasses', 1000, 1, 100000, 50, 0), samples = sp('localSweepSamples', 1000, 50, 200000, 100, 0);
  const big = W.button('Big rocket? Use larger bounds', () => { maxBallast.setValue(25); maxFin.setValue(1.2); });
  const bf = W.form();
  bf.row('Max ballast (kg):', maxBallast); bf.row('Max fin height (m):', maxFin);
  bf.row('Max parachute center hole radius (in, 4 in = 8 in diameter max):', maxHole); bf.row('Max solver passes (ballast+fin+hole rounds):', maxPasses);
  bf.row('Local-conditions sweep sample count:', samples);
  const varyBuild = P.check('engine4.varyBuild', W.cb('Vary motor impulse, dry mass and CG, parachute Cd and rod tilt too', true,
    { tip: 'Each sweep sample also draws its own motor (3% impulse), mass (1%), CG (3 mm), parachute Cd (5%) and rod tilt (1 deg), so the ARC score +/- includes what changes between real launches.' }));
  bf.row('', varyBuild);
  bf.row('', el('div', {}, big));
  bf.row('', W.hint("The local-conditions sweep re-uses the ALREADY-SOLVED design (fixed ballast/fin height/hole radius) across a narrow, realistic day-of envelope centered on the pulled weather -- not Full Factorial Sweep's wide worst-case envelope. Margin fin sets always re-solve fin height only at +/-0.5 and +/-1.0 wind-speed std deviations around the pulled average, holding ballast and hole radius fixed."));
  const outDir = P.text('engine4.outDir', W.tf(0, ''));
  const of = W.form();
  of.row(`Output folder (blank = "${S.info.folders.engine3}" next to the rocket file):`, dirRow(outDir));
  of.row('CAD export mesh:', meshSourceCheck('Use the team CAD model (ARC V2, MOD3C) for the main design and margin fin sets (unchecked = generated mesh)'));
  of.row('', W.hint('Each run gets its own new subfolder (&lt;rocketName&gt;_weatherdesign_&lt;timestamp&gt;/) inside the output folder above -- the solved .ork, both CAD exports, the local sweep .xlsx, and all four margin fin CAD pairs land together in that one run subfolder.'));
  const grouped = el('div', {}, W.group('Weather', wf), W.group('Rocket & components', rf), W.group('Targets', tf),
    W.group('Search bounds & local sweep settings', bf), W.group('Output', of));

  const mainBoard = leaderboard('Closest simulation to target seen so far -- main solve (live)', 'Error score');
  const localBoard = leaderboard('Most favorable local conditions seen so far -- day-of variability check (live)', 'Error score');
  const boards = el('div', { class: 'fill', style: { gap: '6px' } }, mainBoard, localBoard);
  const eta = el('div', { class: 'bold', style: { minHeight: '15px' } }, ' ');
  let lastKey = null;
  const report = W.button('Generate PDF Report', () => { if (lastKey) Jobs.start('/api/jobs/report', { kind: 'weather', runKey: lastKey }); },
    { disabled: true, tip: 'Enabled after a run completes -- summarizes the solved design, weather used, and margin fin sets.' });
  const run = W.button('Run Weather-Driven Design (Solve + CAD + Sweep + Margin Fins)', () => {
    if (!ins.state.inspected) return D.message('Not inspected yet', "Click 'Inspect Rocket' first so the solver knows which ballast/parachute/fin set to use.", 'warn');
    if (!reading) return D.message('Weather not ready', 'No weather data yet -- wait for the fetch to finish (see status above).', 'warn');
    mainBoard.clear(); localBoard.clear(); eta.textContent = 'Starting...';
    Jobs.start('/api/jobs/weather', {
      path: ork.value.trim(), options: opts.read(), selection: ins.selection(), outDir: outDir.value.trim(),
      weather: { site: site.site(), location: reading.location, condition: reading.condition, windAvg: windAvg.value, windGust: windGust.value, windStdDev: windStd.value,
        turbulencePct: turb.value, windDir: windDir.value, tempC: temp.value, pressureMbar: press.value },
      targets: { apogeeM: targetApogee.value, timeMinS: tMin.value, timeMaxS: tMax.value },
      bounds: { maxBallastKg: maxBallast.value, maxFinHeightM: maxFin.value, maxHoleRadiusIn: maxHole.value, maxPasses: maxPasses.value },
      localSweepSamples: samples.value, varyBuild: varyBuild.checked, ...conditions.fields(),
    }, (j) => {
      mainBoard.update(j.boards && j.boards.main); localBoard.update(j.boards && j.boards.local);
      if (j.total > 0 && j.state === 'running') eta.textContent = `Progress: ${grp(j.processed)} / ${grp(j.total)} -- ETA ${j.eta || '--'}`;
    }, (j) => {
      eta.textContent = 'Done.';
      if (j.result && j.result.runKey) { lastKey = j.result.runKey; report.disabled = false; }
      if (j.state === 'done' && j.result && j.result.main) designSummary('Weather-Driven Design: design for ' + (conditions.day() ? 'late March' : 'today\'s weather'), j.result.main, j.result);
    });
  }, { primary: true });
  const top = el('div', { class: 'fill' }, preview.box, el('div', { class: 'scroll fill' }, grouped));
  return el('div', { class: 'pad fill' }, W.split(top, boards, { weight: 0.6, key: 'e3' }), eta, el('div', { class: 'buttonrow' }, run, report));
}

// ================================================================== Geometry Exporter (buildGeometryExportTab)
function geometryTab() {
  const ork = P.ork('engine3.orkFile');
  const preview = Previews.make(180, false);
  const stl = W.cb('STL', true), obj = W.cb('OBJ', true);
  const parts = P.check('geometry.parts', W.cb('Each part separately (one fin per fin set)', true));
  const outDir = P.text('engine3.outDir', W.tf(0, ''));
  let loaded = null;
  const load = W.button('Load Rocket', async () => {
    const p = requireFile(ork, 'rocket .ork file'); if (!p) return;
    try {
      const r = await preview.load({ path: p });
      loaded = p;
      logLine(`Loaded ${r.name}: ${r.bodies} body section(s), ${r.fins} fin set(s), total length ${r.length.toFixed(3)} m.`);
      if (r.skipped && r.skipped.length) logLine('Skipped (not renderable as external geometry): [' + r.skipped.join(', ') + ']');
    } catch (e) { /* shown */ }
  });
  load.classList.add('wide');
  const form = W.form();
  form.row('Rocket (.ork) file:', fileRow(ork, 'ork'));
  form.row('', load);
  form.row('Export format(s):', el('div', { class: 'flow g12' }, stl, obj, parts));
  form.row('Mesh source:', meshSourceCheck('Use the team CAD model (ARC V2, MOD3C) (unchecked = generated mesh)'));
  form.row(`Output folder (blank = "${S.info.folders.cad}" next to the rocket file):`, dirRow(outDir));
  form.row('', W.hint("With 'Team CAD model' ticked (top right of the preview), an ARC V2 or MOD3C airframe exports the real CAD geometry (thin-wall shells, airfoil fins resized to the loaded fin set, motor mount). Unticked, or for any other rocket, it exports the generated body-of-revolution + flat-fin mesh, which has no wall thickness, internals or airfoil sections. Units: millimeters. Each run gets its own new subfolder (&lt;rocketName&gt;_geometry_&lt;timestamp&gt;/) inside the output folder above, so nothing is ever overwritten and every export's files stay together."));
  const exp = W.button('Export Mesh', () => {
    if (!loaded) return D.message('Not loaded yet', "Click 'Load Rocket' first.", 'warn');
    if (!stl.checked && !obj.checked) return D.message('Nothing to export', 'Pick at least one export format.', 'warn');
    Jobs.start('/api/jobs/geometry', { path: loaded, stl: stl.checked, obj: obj.checked, parts: parts.checked, outDir: outDir.value.trim() }, null, (j) => {
      if (j.result && j.state === 'done') offerDownloads(j.result);
    });
  }, { primary: true });
  preview.box.style.height = '100%';
  return el('div', { class: 'pad fill' }, W.split(el('div', { class: 'fill' }, preview.box), el('div', { class: 'scroll fill' }, form), { weight: 0.4, key: 'geo' }),
    el('div', { class: 'buttonrow' }, exp));
}

/** After an export on another computer there is no Finder window to open, so list the files to download. */
function offerDownloads(result) {
  const files = Object.entries(result).filter(([k, v]) => typeof v === 'string' && /\.(stl|obj|ork|pdf|xlsx|parquet|csv)$/i.test(v));
  if (!files.length || !S.info.remote) return;
  const list = el('div', { style: { display: 'flex', flexDirection: 'column', gap: '4px' } }, ...files.map(([, v]) => el('a', { href: '/api/files/download?' + q({ path: v }) }, v)));
  D.show('Files written', list, ['OK'], { icon: 'info' });
}

// ================================================================== Rocket Builder (RocketBuilderPanel)
const ICON_FOLDER = 'data:image/svg+xml,' + encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" width="16" height="14"><path d="M1.5 2.5h5l1 1.5h7v8.5h-13z" fill="#fff" stroke="#333"/><path d="M1.5 5.5h13" stroke="#333"/></svg>');
const ICON_LEAF = 'data:image/svg+xml,' + encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" width="16" height="14"><path d="M3.5 0.5h6l3 3v10h-9z" fill="#fff" stroke="#333"/><path d="M9.5 0.5v3h3" fill="none" stroke="#333"/></svg>');
const UNIT = { m: ['mm', 1000], kg: ['g', 1000], rad: ['deg', 180 / Math.PI] };
const toDisp = (v, u) => (UNIT[u] && typeof v === 'number') ? v * UNIT[u][1] : v;
const fromDisp = (v, u) => UNIT[u] ? v / UNIT[u][1] : v;

const Builder = {};
function builderTab() {
  const B = Builder;
  B.undo = W.button('Undo', () => act('undo')); B.redo = W.button('Redo', () => act('redo'));
  B.remove = W.button('Remove Component', async () => { const ok = await D.confirm('Remove component', 'Remove the selected component and everything inside it?', ['No', 'Yes']); if (ok === 1) comp('remove', {}); });
  B.up = W.button('Move Up', () => comp('move', { dir: 'up' })); B.down = W.button('Move Down', () => comp('move', { dir: 'down' }));
  const newB = W.button('New Rocket', async () => { if (!await discardOk()) return; openRocket({ source: 'template' }); },
    { tip: 'Starts from a copy of MOD3C-CAD, the default rocket (50 mm fins, F20W-4, printed masses from its CAD). The other designs are under Library' });
  const openB = W.button('Open .ork...', async () => { if (!await discardOk()) return; const f = await chooseFile('Open', ['ork']); if (f) openRocket({ source: 'file', path: f }); });
  const saveB = W.button('Save', () => doSave()), saveAsB = W.button('Save As...', () => doSaveAs());
  const addB = W.button('Add Component ▾');
  addB.addEventListener('mousedown', (e) => {
    e.preventDefault(); if (!S.rocket) return;
    const node = findNode(S.rocket.tree, S.sel) || S.rocket.tree;
    const items = node.addable.length ? node.addable.map((a) => ({ label: a.label, action: () => comp('add', { type: a.id }) })) : [{ label: '(nothing can be added to this component)', disabled: true }];
    Menu.below(addB, items);
  });
  const libB = W.button('Library ▾', null, { tip: 'Open an ARC design, apply a print profile to every printed part, or swap the payload' });
  libB.addEventListener('mousedown', async (e) => {
    e.preventDefault();
    const designs = await api('/api/designs'); const lib = await library();
    Menu.below(libB, [
      { label: 'Open ARC design', sub: defaultFirst(designs).map((d) => ({ label: d.label, tip: d.summary, action: async () => { if (await discardOk()) openRocket({ source: 'design', id: d.id }); } })) },
      { label: 'Apply print profile to all printed parts', sub: lib.printProfiles.map((p) => ({ label: p.name, action: async () => {
        const k = await D.confirm('Print profile', 'Parts with a mass override (for example weighed or CAD masses)\nkeep it unless you choose Yes. Replace mass overrides too?', ['Cancel', 'No', 'Yes']);
        if (k <= 0) return;
        const r = await api(`/api/rockets/${S.rocket.id}/apply`, { body: { printProfile: p.id, printReplacesOverrides: k === 2 } });
        setRocket(r); B.status.textContent = (r.report || []).join('; ');
      } })) },
      { label: 'Replace payload', sub: lib.payloads.map((p) => ({ label: `${p.name} (${fmt(p.totalMassKg * 1000, 1)} g)`, tip: p.description, action: async () => setRocket(await api(`/api/rockets/${S.rocket.id}/apply`, { body: { payload: p.id } })) })) },
    ]);
  });
  const sep = () => el('span', { style: { width: '2px', height: '22px', borderLeft: '1px solid #7a8a99', borderRight: '1px solid #fff', margin: '0 1px' } });
  const flyB = W.button('Fly It', builderFly, { tip: 'One flight of this rocket as it stands: apogee, time, ARC score, speeds, and the altitude curve' });
  const checkB = W.button('Check Rocket', builderCheck, { tip: 'ARC 2027 rules, thrust to weight, rail exit, stability, fin flutter, deployment and landing loads, shock cord' });
  const motorsB = W.button('Compare Motors', builderMotors, { tip: 'Fly this rocket on every ARC-legal motor that fits its mount and rank them by ARC score' });
  const massB = W.button('Mass Budget', builderMass, { tip: 'Every part\'s mass and CG against the 650 g ARC limit' });
  const toolbar = el('div', { class: 'flow' }, newB, openB, saveB, saveAsB, sep(), B.undo, B.redo, sep(), addB, B.remove, B.up, B.down, sep(), libB, sep(), flyB, checkB, massB, motorsB);
  toolbar.style.padding = '4px 0';
  const hint = W.hint('Build a rocket from scratch: select a node on the left and click "Add Component" to attach nose cones, body tubes, transitions, fin sets, internal structure, recovery hardware, or ballast beneath it. Edit geometry, material, and position on the right. Any body tube or inner tube can be made a motor mount and assigned a real motor from the bundled thrust-curve database. Save as a plain .ork file usable anywhere else in Arc-Sim.', true);
  B.stability = el('div', { class: 'bold', style: { padding: '6px 2px 6px' } }, ' ');
  B.tree = el('div', { class: 'tree' });
  B.props = el('div', { class: 'scroll fill' });
  const treeBox = W.titled('Component Tree', el('div', { class: 'table', style: { border: '0' } }, B.tree)); treeBox.classList.add('fill');
  B.propBox = W.titled('Properties', B.props); B.propBox.classList.add('fill');
  B.preview = Previews.make(190, true);
  B.preview.box.style.height = '100%';
  const pv = el('div', { class: 'fill', style: { border: '1px solid #b8cfe5', padding: '2px' } }, B.preview.box);
  B.status = el('div', { class: 'gray', style: { padding: '8px 0 0' } }, ' ');
  const treeAndProps = W.split(treeBox, B.propBox, { horizontal: true, weight: 0.32, key: 'bt' });
  // Undo / redo shortcuts while this tab shows.
  document.addEventListener('keydown', (e) => {
    if (!B.page || !B.page.offsetParent || !(e.metaKey || e.ctrlKey) || ['INPUT', 'TEXTAREA', 'SELECT'].includes(document.activeElement.tagName)) return;
    if (e.key === 'z' && !e.shiftKey) { e.preventDefault(); act('undo'); } else if (e.key === 'y' || (e.key === 'z' && e.shiftKey)) { e.preventDefault(); act('redo'); }
  });
  B.page = el('div', { class: 'pad fill' }, toolbar, hint, B.stability, W.split(treeAndProps, pv, { weight: 0.65, key: 'bm' }), B.status);
  return B.page;
}

// ================================================================== Rocket Builder: fly it, check it, weigh it
/** Asks for the flight conditions (remembered); resolves with an env object or null. */
async function envDialog(title, okText) {
  const sv = store.get('builder.env', { windAvg: 3, windGust: 5, windDir: 270, tempC: 15, pressureMbar: 1013.25, rodAngle: 0 });
  const site = siteSelector('builderenv');
  const sp = (v, mn, mx, st) => W.spin(v, mn, mx, st, { width: 90 });
  const wAvg = sp(sv.windAvg, 0, 30, 0.1), wGust = sp(sv.windGust, 0, 40, 0.1), wDir = sp(sv.windDir, 0, 360, 1), temp = sp(sv.tempC, -40, 50, 0.5),
    press = sp(sv.pressureMbar, 800, 1100, 0.5), rod = sp(sv.rodAngle, 0, 30, 1);
  const f = W.form();
  f.row('Launch site:', site);
  f.row('Wind (m/s):', el('div', { class: 'flow g4' }, wAvg, 'gusts:', wGust, 'from (deg):', wDir));
  f.row('Temperature (C):', el('div', { class: 'flow g4' }, temp, 'pressure (mbar):', press, 'rail tilt (deg):', rod));
  const box = el('div', { style: { width: '760px' } }, f);
  if ((await D.show(title, box, ['Cancel', okText || 'Fly'])) !== 1) return null;
  const e = { windAvg: wAvg.value, windGust: Math.max(wAvg.value, wGust.value), windDir: wDir.value, tempC: temp.value, pressureMbar: press.value, rodAngle: rod.value };
  store.set('builder.env', e);
  const sd = Math.max(0, (e.windGust - e.windAvg) / 2.5);
  return { ...e, site: site.site(), windStdDev: sd, turbulencePct: e.windAvg < 0.5 ? 10 : Math.max(5, Math.min(40, 100 * sd / e.windAvg)) };
}

/** Coloured go / caution / no-go list, grouped. */
function checkList(items) {
  const box = el('div', { class: 'sclist' });
  let group = null;
  for (const i of items) {
    if (i.group !== group) { group = i.group; box.append(el('div', { class: 'scgroup' }, group)); }
    box.append(el('div', { class: 'scitem ' + i.level }, el('i'), el('div', {}, el('b', {}, i.title), ' ', el('span', {}, i.text))));
  }
  return box;
}

async function builderFly() {
  if (!S.rocket) return;
  const env = await envDialog('Fly the rocket', 'Fly');
  if (!env) return;
  const r = await api(`/api/rockets/${S.rocket.id}/simulate`, { body: { env } });
  if (!r.ok) return D.message('Simulation failed', r.error || 'OpenRocket could not fly this rocket.', 'warn');
  const ft = (m) => m / 0.3048, f = (v, d = 1) => v === null || v === undefined || Number.isNaN(v) ? '-' : v.toFixed(d);
  const score = Math.abs(ft(r.apogeeM) - 800) + 4 * Math.max(0, 37 - r.flightTimeS, r.flightTimeS - 40);
  const t = W.table([{ name: '', w: 190 }, { name: 'Value', w: 170 }], { sortable: false });
  t.setRows([
    ['Apogee', `${f(r.apogeeFt, 0)} ft (${f(r.apogeeM, 1)} m) at ${f(r.timeToApogeeS)} s`], ['Flight time', `${f(r.flightTimeS)} s`],
    ['ARC score (800 ft, 37-40 s)', f(score)], ['Top speed', `${f(r.maxVelocityMs)} m/s, Mach ${f(r.maxMach, 2)}`],
    ['Peak acceleration', `${f(r.maxAccelerationMs2 / 9.80665)} g`], ['Off the rail', `${f(r.railExitVelocityMs)} m/s`],
    ['Parachute opens at', `${f(r.deploymentVelocityMs)} m/s`], ['Best ejection delay', `${f(r.optimumDelayS)} s`], ['Touchdown', `${f(r.groundHitVelocityMs)} m/s`],
  ].map((c) => ({ cells: c })));
  t.style.height = '200px';
  const s = r.series || {};
  const chart = flightChart({ after: 'Altitude' });
  chart.style.width = '560px';
  const box = el('div', { style: { display: 'flex', gap: '10px', alignItems: 'flex-start' } }, chart, el('div', {}, t,
    el('div', { class: 'hint', style: { width: '360px' } }, (r.calibration ? 'Calibrated from a flight log: ' + r.calibration + '. ' : '') + 'One flight with fixed gusts; Launch Day gives the spread.')));
  const watch = W.button('Watch in 3D', () => open3D(Builder.preview, r), { primary: true });
  box.lastChild.append(el('div', { class: 'buttonrow left' }, watch));
  D.show('Flight: ' + (S.rocket.name || 'rocket'), box);
  setTimeout(() => chart.draw({ after: s.t ? { t: s.t, ft: s.altitude.map((a) => a / 0.3048) } : null }), 30);
}

async function builderCheck() {
  if (!S.rocket) return;
  const env = await envDialog('Safety and structure check', 'Check');
  if (!env) return;
  const r = await api(`/api/rockets/${S.rocket.id}/safety`, { body: { env } });
  const head = { go: 'Nothing stops this rocket.', caution: 'Flyable, but look at the yellow items.', nogo: 'Do not fly it like this.' }[r.worst];
  const box = el('div', { style: { width: '820px', maxHeight: '560px', overflow: 'auto' } }, el('div', { class: 'scworst ' + r.worst }, head), checkList(r.items));
  D.show('Safety and structure check', box);
}

async function builderMass() {
  if (!S.rocket) return;
  const r = await api(`/api/rockets/${S.rocket.id}/massbudget`, { body: {} });
  const t = W.table([{ name: 'Part', w: 230 }, { name: 'Type', w: 130 }, { name: 'Each (g)', w: 70, dec: 1 }, { name: 'Total (g)', w: 70, dec: 1 }, { name: 'Share', w: 60 },
    { name: 'CG from nose (mm)', w: 110, dec: 0 }, { name: 'Override', w: 60, bool: true }]);
  t.setRows(r.rows.map((x, i) => ({ key: i, cells: [x.name, x.type, x.eachG, x.totalG, (100 * x.totalG / r.launchG).toFixed(1) + '%', x.cgMm, x.overridden] })));
  t.style.height = '360px';
  const left = r.limitG - r.launchG;
  const bar = el('div', { class: 'massbar' }, el('i', { style: { width: Math.min(100, 100 * r.launchG / r.limitG) + '%', background: left < 0 ? '#c62828' : left < 15 ? '#e0a100' : '#2e7d32' } }));
  const box = el('div', { style: { width: '760px' } },
    el('div', { class: 'flow' }, el('b', {}, `Launch mass ${r.launchG.toFixed(1)} g`), `of the ARC limit ${r.limitG.toFixed(0)} g: ${left >= 0 ? left.toFixed(1) + ' g to spare' : (-left).toFixed(1) + ' g over'}. `
      + `Without the motor ${r.structureG.toFixed(1)} g. CG ${r.launchCgMm.toFixed(0)} mm from the nose, length ${r.lengthMm.toFixed(0)} mm.`), bar, t,
    W.hint('From OpenRocket\'s component analysis at launch (motor loaded). Parts with a mass override show it; weigh the real parts and put the numbers in to keep this honest.', true));
  D.show('Mass budget', box);
}

async function builderMotors() {
  if (!S.rocket) return;
  const env = await envDialog('Compare motors', 'Compare');
  if (!env) return;
  B_status('Flying every ARC-legal motor that fits...');
  Jobs.start('/api/jobs/motorcompare', { rocket: S.rocket.id, env }, (j) => { if (j.total > 0) B_status(`Comparing motors... ${j.processed} of ${j.total}`); }, (j) => {
    if (j.state !== 'done' || !j.result) { B_status(j.state === 'stopped' ? 'Stopped.' : 'Motor comparison failed.'); return; }
    const r = j.result;
    B_status(`${r.rows.length} motors of ${r.diameterMm.toFixed(0)} mm compared.`);
    const t = W.table([{ name: 'Motor', w: 150 }, { name: 'Class', w: 40 }, { name: 'N-s', w: 50, dec: 1 }, { name: 'Avg N', w: 50, dec: 1 }, { name: 'Burn s', w: 50, dec: 2 },
      { name: 'T/W', w: 45, dec: 1 }, { name: 'Mass g', w: 60, dec: 1 }, { name: 'Apogee ft', w: 70, dec: 0 }, { name: 'Time s', w: 55, dec: 1 }, { name: 'ARC score', w: 70, dec: 1 },
      { name: 'Rail m/s', w: 60, dec: 1 }, { name: 'Delay', w: 50, dec: 0 }, { name: 'Best delay', w: 70, dec: 1 }, { name: '<= 650 g', w: 60, bool: true }]);
    t.setRows(r.rows.map((x, i) => ({ key: i, item: x, cells: [x.label, x.class, x.impulseNs, x.avgThrustN, x.burnS, x.thrustToWeight, x.launchMassG, x.apogeeFt, x.timeS, x.score, x.railSpeed, x.delayUsed, x.delayBest, x.launchMassG !== null && x.launchMassG <= 650] })));
    t.style.height = '420px';
    const use = W.button('Put Selected Motor In the Rocket', async () => {
      const m = t.selected(); if (!m) return;
      setRocket(await api(`/api/rockets/${S.rocket.id}/apply`, { body: { motor: m.spec, ...(m.delayUsed ? { delayS: m.delayUsed } : {}) } }));
      B_status(`Now flying ${m.label}${m.delayUsed ? '-' + m.delayUsed : ''}.`);
    }, { primary: true });
    const box = el('div', { style: { width: '1000px' } }, t, W.hint(`Each motor flown once in these conditions with its standard delay nearest the one that opens the parachute at apogee; ARC score at 800 ft and 37-40 s with the ballast as it is now, so an over-powered motor can still win once ballasted (Launch Day finds the ballast). Motors in production only, F or lower, 80 N-s at most; check each against the ARC certified motor list.${r.calibration ? ' Calibrated: ' + r.calibration + '.' : ''}`, true), el('div', { class: 'buttonrow left' }, use));
    D.show('Compare motors', box);
  });
}
function B_status(s) { if (Builder.status) Builder.status.textContent = s; }

async function act(what) { if (S.rocket) setRocket(await api(`/api/rockets/${S.rocket.id}/${what}`, { body: {} })); }
async function comp(action, body) { if (S.rocket && S.sel) setRocket(await api(`/api/rockets/${S.rocket.id}/components/${S.sel}/${action}`, { body })); }
async function discardOk() {
  if (!S.rocket || !S.rocket.dirty) return true;
  return (await D.confirm('Unsaved changes', 'The current rocket has unsaved changes. Discard them?', ['No', 'Yes'], 'warn')) === 1;
}
async function doSave() {
  if (!S.rocket) return;
  if (!S.rocket.file) return doSaveAs();
  if (S.info.remote && S.info.userFolder && !S.rocket.file.startsWith(S.info.userFolder + '/')) return doSaveAs();
  await api(`/api/rockets/${S.rocket.id}/save`, { body: {} });
  setRocket(await api('/api/rockets/' + S.rocket.id));
}
async function doSaveAs() {
  if (!S.rocket) return;
  // On a shared link everything you save goes in your own folder.
  const home = S.info.remote && S.info.userFolder ? S.info.userFolder : 'OpenRocket/Rocket Builder';
  const mine = S.rocket.file && (!S.info.remote || !S.info.userFolder || S.rocket.file.startsWith(S.info.userFolder + '/'));
  const f = await chooseFile('Save', ['ork'], { current: (mine && S.rocket.file) || (home + '/' + S.rocket.name.replace(/[^A-Za-z0-9._-]+/g, '_') + '.ork'), okText: 'Save' });
  if (!f) return;
  const path = f.toLowerCase().endsWith('.ork') ? f : f + '.ork';
  await api(`/api/rockets/${S.rocket.id}/save`, { body: { path } });
  setRocket(await api('/api/rockets/' + S.rocket.id));
}
async function openRocket(body) {
  let r;
  try { r = await api('/api/rockets', { body, quiet: true }); } catch (e) { return D.message('Error', 'Could not load rocket: ' + e.message, 'err'); }
  if (S.rocket && S.rocket.id !== r.id && !S.rocket.dirty) api('/api/rockets/' + S.rocket.id, { method: 'DELETE', quiet: true }).catch(() => {});
  setRocket(r);
}
function findNode(n, id) { if (!n) return null; if (n.id === id) return n; for (const c of n.children) { const f = findNode(c, id); if (f) return f; } return null; }

function setRocket(r) {
  S.rocket = r;
  store.set('builder.session', r ? r.id : null);
  if (r && r.selected !== undefined) S.sel = r.selected;
  if (r && (!S.sel || !findNode(r.tree, S.sel))) S.sel = r.tree.id;
  renderBuilder();
}

function renderBuilder() {
  const B = Builder, r = S.rocket;
  if (!r) return;
  B.undo.disabled = !r.canUndo; B.undo.dataset.tip = r.canUndo ? 'Undo: ' + r.undoLabel : 'Nothing to undo';
  B.redo.disabled = !r.canRedo; B.redo.dataset.tip = r.canRedo ? 'Redo: ' + r.redoLabel : 'Nothing to redo';
  const isRoot = S.sel === r.tree.id;
  B.remove.disabled = isRoot; B.up.disabled = isRoot; B.down.disabled = isRoot;
  const st = r.stability;
  if (!st.ok) { B.stability.textContent = st.error; B.stability.style.color = '#808080'; }
  else {
    const colors = { UNSTABLE: 'rgb(180,30,30)', MARGINAL: 'rgb(190,130,0)', STABLE: 'rgb(30,130,60)', OVERSTABLE: 'rgb(30,90,160)' };
    B.stability.style.color = colors[st.rating] || '#808080';
    B.stability.textContent = `Stability: ${st.rating} -- ${st.calibers.toFixed(2)} calibers  (CG ${st.cgM.toFixed(3)} m, CP ${st.cpM.toFixed(3)} m, mass ${st.massKg.toFixed(3)} kg)`;
  }
  B.status.textContent = (r.dirty ? '* ' : '') + (r.absFile || 'unsaved new rocket');
  B.tree.innerHTML = '';
  B.tree.append(treeNode(r.tree));
  B.preview.load({ rocket: r.id }).catch(() => {});
  loadProps();
}

function treeNode(n) {
  const has = n.children.length > 0;
  const row = el('div', { class: 'node' + (n.id === S.sel ? ' sel' : '') }, el('span', { class: 'toggle' + (has ? ' has' : '') }),
    el('img', { class: 'icon', src: has ? ICON_FOLDER : ICON_LEAF }), el('span', { class: 'lbl' }, n.name || n.className));
  row.addEventListener('mousedown', () => { S.sel = n.id; Builder.tree.querySelectorAll('.node.sel').forEach((x) => x.classList.remove('sel')); row.classList.add('sel'); renderBuilderButtons(); loadProps(); });
  const box = el('div', {}, row);
  if (has) box.append(el('div', { class: 'kids' }, n.children.map(treeNode)));
  return box;
}
function renderBuilderButtons() { const root = S.rocket && S.sel === S.rocket.tree.id; [Builder.remove, Builder.up, Builder.down].forEach((b) => { b.disabled = root; }); }

async function loadProps() {
  const r = S.rocket; if (!r || !S.sel) return;
  const node = findNode(r.tree, S.sel);
  const d = await api(`/api/rockets/${r.id}/components/${S.sel}`);
  const box = Builder.props; box.innerHTML = '';
  const form = W.form();
  const send = async (key, val) => setRocket(await api(`/api/rockets/${r.id}/components/${S.sel}`, { body: { props: { [key]: val } } }));
  let first = true;
  for (const p of d.props) {
    let input;
    const u = UNIT[p.unit] ? UNIT[p.unit][0] : p.unit;
    if (p.kind === 'bool') { input = W.cb('', !!p.value); input.addEventListener('toggle', () => send(p.key, input.checked)); }
    else if (p.kind === 'enum') { input = W.combo(p.choices, p.value); input.addEventListener('change', () => send(p.key, input.value)); }
    else if (p.kind === 'material') input = materialCombo(p, (m) => send(p.key, m));
    else if (p.kind === 'text') { input = W.tf(0, p.value ?? ''); input.style.width = '100%'; input.addEventListener('change', () => send(p.key, input.value)); }
    else {
      input = W.tf(0, p.value === null ? '' : String(+toDisp(p.value, p.unit).toFixed(6)), { num: true });
      input.style.width = '100%';
      input.addEventListener('change', () => { const v = parseFloat(input.value); if (!Number.isNaN(v)) send(p.key, fromDisp(v, p.unit)); });
    }
    form.row(p.label + (u ? ` (${u}):` : ':'), input);
    if (first && p.key === 'name') { form.full(el('div', { class: 'bold', style: { paddingTop: '8px' } }, node ? node.type : '')); first = false; }
  }
  if (node && node.className === 'Rocket') form.row('', W.hint('This is the rocket root. Select it and click "Add Component" to add one or more Stages, then build out each stage.'));
  if (node && node.className === 'AxialStage') form.row('', W.hint('A stage groups the components of one rocket stage (nose/body/fins/recovery/internals). Select it and click "Add Component" to build it out.'));
  const f = d.facts; const lib = await library();
  if (f.printThicknessM) form.row('3D print profile:', catalogRow(lib.printProfiles.map((x) => ({ value: x.id, label: x.name })), 'Apply to this part', (id) => comp('print', { profile: id })));
  if (node && node.className === 'Parachute') form.row('Catalog:', catalogRow(lib.parachutes.map((x) => ({ value: x.id, label: x.label + (x.massKg ? ` ${fmt(x.massKg * 1000, 1)} g` : '') })), 'Apply', (id) => comp('parachute', { id })));
  if (node && node.className === 'ShockCord') form.row('Catalog:', catalogRow(lib.cords.map((x) => ({ value: x.id, label: `${x.name} (${fmt(x.gramsPerMetre, 2)} g/m)` })), 'Apply', (id) => comp('cord', { id })));
  if (node && ['BodyTube', 'InnerTube'].includes(node.className)) {
    const cur = f.motor ? `${f.motor.manufacturer} ${f.motor.designation}-${fmt(f.motor.delayS, 1)}` : 'none';
    const delay = W.tf(4, '');
    form.row('Motor:', el('div', { class: 'flow g4' }, el('span', {}, cur), W.button('Select Motor...', async () => {
      const m = await pickMotor(''); if (!m) return;
      setRocket(await api(`/api/rockets/${r.id}/components/${S.sel}/motor`, { body: { motor: m.key, delayS: delay.value === '' ? null : parseFloat(delay.value) } }));
    }), 'delay (s):', delay, W.button('Clear Motor', async () => setRocket(await api(`/api/rockets/${r.id}/components/${S.sel}/motor`, { body: { motor: '' } })))));
  }
  if (f.componentMassKg !== undefined && node && !['Rocket', 'AxialStage'].includes(node.className)) form.row('', el('span', { class: 'gray' }, `Component mass: ${fmt(f.componentMassKg * 1000, 1)} g`));
  box.append(form);
}
function catalogRow(items, text, apply) {
  const c = W.combo(items); c.style.width = '100%';
  return el('div', { class: 'row' }, el('span', { class: 'grow' }, c), W.button(text, () => apply(c.value)));
}
function materialCombo(p, onPick) {
  const list = (S.lib && S.lib.materials[p.materialType]) || [];
  const cur = p.value ? p.value.name : '';
  const items = list.map((m) => ({ value: m.name, label: `${m.name} (${+m.density.toPrecision(4)} ${m.unit})` }));
  if (p.value && !list.some((m) => m.name === cur)) items.unshift({ value: cur, label: `${cur} (${+p.value.density.toPrecision(4)}) [in file]` });
  const c = W.combo(items, cur); c.style.width = '100%';
  c.addEventListener('change', () => { const m = list.find((x) => x.name === c.value) || p.value; onPick({ name: m.name, density: m.density }); });
  return c;
}
async function library(force = false) { if (!S.lib || force) S.lib = await api('/api/library'); return S.lib; }

// ================================================================== motor library (MotorPickerDialog.browserPanel)
const CLASSES = ['1/8A', '1/4A', '1/2A', 'A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'I', 'J', 'K', 'L', 'M', 'N', 'O'];
function delaysText(d) { return (d || []).filter((x) => typeof x === 'number').map((x) => x === Math.round(x) ? String(Math.round(x)) : x.toFixed(1)).join(','); }
function motorBrowser(initial = '', onPick) {
  const query = W.tf(14, initial);
  const cls = W.combo(['any', ...CLASSES], 'any'), dia = W.combo(['any', '6', '10.5', '13', '18', '24', '29', '38', '54', '75', '98'], 'any');
  const current = W.cb('in production only');
  const count = el('span', {}, ' ');
  const curve = el('canvas', { width: 320, height: 200 });
  const curveBox = el('div', { style: { width: '320px', flex: 'none', background: '#151519' } }, curve);
  const r1 = (v, d) => Math.round(v * 10 ** d) / 10 ** d;
  const table = W.table(['Manufacturer', 'Designation', 'Class', 'Dia (mm)', 'Len (mm)', 'Impulse (Ns)', 'Avg (N)', 'Burn (s)', 'Mass (g)', 'Delays', { name: 'In prod.', bool: true }, 'Points', { name: 'Curve source', align: 'left' }], {
    onSelect: (m) => drawCurve(curve, m), onDblClick: (m) => onPick && onPick(m),
  });
  const search = async () => {
    const r = await api('/api/motors?' + q({ q: query.value, class: cls.value === 'any' ? '' : cls.value, dia: dia.value === 'any' ? '' : dia.value, current: current.checked ? 1 : 0, limit: 5000 }));
    table.setRows(r.motors.map((m) => ({ item: m, key: m.key, cells: [m.manufacturer, m.designation, m.impulseClass, r1(m.diameterMm, 1), r1(m.lengthMm, 1), r1(m.totalImpulseNs, 2), r1(m.avgThrustN, 1), r1(m.burnTimeS, 2), r1(m.launchMassG, 1), delaysText(m.delays), m.available, m.samples, m.description || ''] })));
    count.textContent = `${r.motors.length} of ${r.total} motors`;
  };
  query.addEventListener('keydown', (e) => { if (e.key === 'Enter') search(); });
  [cls, dia].forEach((x) => x.addEventListener('change', search)); current.addEventListener('toggle', search);
  const top = el('div', { class: 'flow', style: { padding: '5px 4px' } }, 'Search:', query, 'Class:', cls, 'Diameter (mm):', dia, current, W.button('Search', search), count);
  const center = el('div', { class: 'fill', style: { flexDirection: 'row', gap: '6px' } }, table, curveBox);
  new ResizeObserver(() => { curve.width = curveBox.clientWidth; curve.height = curveBox.clientHeight; drawCurve(curve, curve.motor); }).observe(curveBox);
  setTimeout(search, 0);
  const box = el('div', { class: 'fill', style: { gap: '6px' } }, top, center);
  box.table = table; box.search = search;
  return box;
}
async function drawCurve(cv, m) {
  cv.motor = m;
  const g = cv.getContext('2d'); const w = cv.width, h = cv.height, l = 46, b = 28, t = 18, r = 12;
  g.fillStyle = '#151519'; g.fillRect(0, 0, w, h);
  g.font = '12px ' + getComputedStyle(document.body).fontFamily;
  g.strokeStyle = '#606070'; g.strokeRect(l + 0.5, t + 0.5, w - l - r, h - t - b);
  if (!m) { g.fillStyle = '#606070'; g.fillText('Select a motor', l + 10, t + 20); return; }
  const c = m.curve ? m : await api('/api/motors/curve?' + q({ key: m.key }));
  if (cv.motor !== m) return;
  m.curve = c.curve;
  const ts = c.curve.map((p) => p[0]), fs = c.curve.map((p) => p[1]);
  const tMax = ts[ts.length - 1], fMax = Math.max(...fs);
  if (!(tMax > 0 && fMax > 0)) return;
  g.fillStyle = '#a0a0b0';
  g.fillText(`${fMax.toFixed(0)} N`, 4, t + 10); g.fillText('0', l - 12, h - b); g.fillText(`${tMax.toFixed(2)} s`, w - r - 46, h - 8);
  g.fillText(`${m.manufacturerShort} ${m.designation}`, l + 6, t - 4);
  g.strokeStyle = '#ff7a3d'; g.lineWidth = 2; g.beginPath();
  ts.forEach((tt, i) => { const x = l + Math.round(tt / tMax * (w - l - r)), y = h - b - Math.round(fs[i] / fMax * (h - t - b)); if (i) g.lineTo(x, y); else g.moveTo(x, y); });
  g.stroke();
}
async function pickMotor(initial) {
  let chosen = null, okNow = () => {};
  const br = motorBrowser(initial, (m) => { chosen = m; okNow(); });
  br.style.width = '1060px'; br.style.height = '540px';
  const p = D.show('Motor library', br, ['Cancel', 'Use selected motor']);
  okNow = () => { const b = document.querySelectorAll('.dlg .buttons .btn'); b[b.length - 1].click(); };
  const i = await p;
  return i === 1 ? (chosen || br.table.selected()) : null;
}

// ================================================================== Component Library (LibraryPanel)
function withButtons(center, ...buttons) {
  return el('div', { class: 'fill', style: { gap: '6px' } }, center, el('div', { class: 'buttonrow', style: { padding: '5px' } }, ...buttons));
}
async function askNum(title, prompt, def) {
  const s = await D.input(title, prompt, String(def));
  if (s === null) throw new Error('cancelled');
  const v = parseFloat(s.trim()); if (Number.isNaN(v)) throw new Error('For input string: "' + s + '"');
  return v;
}
function libError(e) { if (e.message !== 'cancelled' && !e.shown) D.message('Library', e.message, 'warn'); }
/** Java's Double.toString for table cells: 1 shows as 1.0. */
const jd = (v) => (typeof v === 'number' && Number.isInteger(v)) ? v.toFixed(1) : String(v);
const S3 = (v, d) => (v === null || v === undefined || Number.isNaN(v)) ? '' : Number(v).toFixed(d);

function libraryTab() {
  const L = {};
  // ---- Motors
  const browser = motorBrowser('');
  const status = el('span', {}, ' ');
  const cert = W.cb('also certification curves', false, { tip: 'For motors OpenRocket already has, also download the NAR/TMT certification curve as another curve choice.' });
  const importIn = el('input', { type: 'file', multiple: true, accept: '.eng,.rse,.zip', style: { display: 'none' } });
  importIn.addEventListener('change', async () => {
    let n = 0;
    for (const f of importIn.files) { try { const r = await api('/api/motors/import?' + q({ name: f.name }), { body: await f.arrayBuffer(), raw: true }); n += r.imported.length; } catch (e) { /* shown */ } }
    importIn.value = '';
    await D.message('Message', n + ' motor(s) imported and copied into the motors folder.');
    browser.search();
  });
  const sync = W.button('Sync from ThrustCurve.org...', async () => {
    const ok = await D.confirm('Motor sync', 'Download every ThrustCurve.org motor missing from the local\ndatabase into the motors folder? This makes a few dozen requests to thrustcurve.org.', ['Cancel', 'OK']);
    if (ok !== 1) return;
    sync.disabled = true;
    Jobs.start('/api/jobs/motorsync', { certCurves: cert.checked }, (j) => { if (j.state === 'running' && j.total) status.textContent = `${j.processed}/${j.total}`; },
      (j) => { sync.disabled = false; const r = j.result; status.textContent = r ? `Listed ${r.listed}, already had ${r.skippedKnown}, added ${r.added} motor(s)${r.errors && r.errors.length ? ', ' + r.errors.length + ' error(s)' : ''}` : 'Sync failed: ' + (j.error || j.state); browser.search(); });
  }, { tip: "Downloads thrust curves for every ThrustCurve.org motor that OpenRocket's database lacks." });
  const motors = withButtons(browser, W.button('Import .eng / .rse / .zip...', () => importIn.click()), sync, cert, status, importIn);

  // ---- 3D Print
  const ft = W.table(['Filament', 'Density (g/cm³)', 'Foam factor', 'Printed solid (g/cm³)', 'Source']);
  const pt = W.table(['Profile', 'Walls', 'Line (mm)', 'Infill', 'Skin/face (mm)', 'Calibration', 'Default']);
  const filBox = W.combo([]);
  const walls = W.spin(2, 1, 10, 1, { decimals: 0, width: 48 }), line = W.spin(0.42, 0.2, 1.2, 0.01, { width: 56 }), infill = W.spin(15, 0, 100, 1, { decimals: 0, width: 56 }),
    calib = W.spin(1.0, 0.5, 1.5, 0.005, { width: 66 }), thick = W.spin(2.66, 0.2, 50, 0.05, { width: 56 });
  const result = el('div', {}, ' ');
  const calc = async () => {
    if (!filBox.value) return;
    const r = await api('/api/library/print-calc?' + q({ filament: filBox.value, walls: walls.value, line: line.value, infill: infill.value, calibration: calib.value, thicknessMm: thick.value }));
    result.textContent = `Skin ${r.skinMm.toFixed(3)} mm/face, solid fraction ${r.solidFraction.toFixed(3)} -> ${r.densityKgM3.toFixed(0)} kg/m³ (${(r.densityKgM3 / 1000).toFixed(3)} g/cm³) at ${thick.value.toFixed(2)} mm`;
  };
  [walls, line, infill, calib, thick, filBox].forEach((x) => x.addEventListener('change', calc));
  const saveProf = W.button('Save as profile', async () => { await api('/api/library/printProfiles', { body: { filament: filBox.value, walls: walls.value, lineWidthMm: line.value, infill: infill.value / 100, calibration: calib.value } }); L.reload(); });
  const calibBtn = W.button('Calibrate from a weighed part...', async () => {
    try {
      const cad = await askNum('Input', 'Part volume from CAD (cm³):', 10.0), tt = await askNum('Input', 'Its wall thickness (mm):', 1.26), weighed = await askNum('Input', 'Weighed mass of the print (g):', 12.0);
      const r = await api('/api/library/print-calc?' + q({ filament: filBox.value, walls: walls.value, line: line.value, infill: infill.value, calibration: 1, thicknessMm: tt }));
      calib.setValue(weighed / (cad * r.densityKgM3 / 1000));
    } catch (e) { libError(e); }
  });
  const calcForm = W.titled('Print density calculator', el('div', { class: 'flow', style: { padding: '2px 0 4px' } }, 'Filament', filBox, 'walls', walls, 'line mm', line, 'infill %', infill, 'calibration', calib, 'part thickness mm', thick, saveProf, calibBtn));
  const addFil = W.button('Add filament...', async () => {
    try {
      const name = await D.input('Input', 'Filament name:'); if (!name || !name.trim()) return;
      const rho = await askNum('Input', 'Solid density from the data sheet (g/cm³):', 1.24), foam = await askNum('Input', 'Foam factor (1 for normal filament, below 1 for foaming ones):', 1.0);
      await api('/api/library/filaments', { body: { name: name.trim(), densityGcm3: rho, foamFactor: foam, source: 'User defined' } }); L.reload();
    } catch (e) { libError(e); }
  });
  const makeDefault = W.button('Make selected profile the default', async () => { const p = pt.selected(); if (!p) return; await api('/api/library/defaultPrintProfile', { body: { id: p.id } }); L.reload(); });
  const note = el('div', { style: { color: '#808080' } }, 'Density = filament x foam factor x solid fraction x calibration. Solid fraction: walls thinner than two skins print solid; thicker parts get two skins plus infill. The default skin (walls x line width x 1.112) reproduces the ARC V2 fin and airframe weigh-ins. Apply a profile to a rocket from the Rocket Builder or an engine\'s Rocket options.');
  const print = el('div', { class: 'fill', style: { gap: '6px' } }, W.split(withButtons(ft, addFil), withButtons(pt, makeDefault), { weight: 0.5, key: 'lp' }), el('div', {}, calcForm, result), note);

  // ---- Materials
  const mt = W.table(['Type', 'Name', 'Density', 'Unit', 'Source']);
  const materials = withButtons(mt,
    W.button('Add custom material...', async () => {
      try {
        const sel = W.combo(['BULK', 'SURFACE', 'LINE'], 'BULK');
        if (await D.show('Custom material', el('div', { class: 'flow' }, 'Type:', sel), ['Cancel', 'OK'], { icon: 'q' }) !== 1) return;
        const name = await D.input('Input', 'Name:'); if (!name || !name.trim()) return;
        const unit = { BULK: 'kg/m³', SURFACE: 'kg/m²', LINE: 'kg/m' }[sel.value];
        const d = await askNum('Input', `Density (${unit}):`, sel.value === 'BULK' ? 1000 : 0.05);
        await api('/api/library/materials', { body: { type: sel.value, name: name.trim(), density: d } }); L.reload();
      } catch (e) { libError(e); }
    }),
    W.button('Remove selected custom material', async () => {
      const m = mt.selected(); if (!m) return;
      const r = await api('/api/library/materials/' + encodeURIComponent(m.name) + '?type=' + m.type, { method: 'DELETE' });
      if (!r.removed) await D.message('Message', 'Only custom materials can be removed.');
      L.reload();
    }));

  // ---- Parachutes, cords, payloads, designs
  const ct = W.table(['Parachute', 'Diameter (in)', 'Cd', 'Mass (g)', 'Canopy', 'Lines', 'Spill hole (in)', 'Source']);
  const chutes = withButtons(ct, W.button('Add parachute...', async () => {
    try {
      const brand = await D.input('Input', 'Brand:', 'Custom'); if (brand === null) return;
      const name = await D.input('Input', 'Model name:'); if (!name || !name.trim()) return;
      const d = await askNum('Input', 'Nominal diameter (in):', 18);
      const cd = await D.input('Input', 'Cd (blank = OpenRocket automatic 0.8):', '');
      const mass = await D.input('Input', 'Weighed or published mass in g (blank = compute from canopy):', '');
      const spill = await askNum('Input', 'Spill hole diameter (in, 0 for none):', 0);
      await api('/api/library/parachutes', { body: { brand: brand.trim(), name: name.trim(), diameterM: d * 0.0254, cd: cd && cd.trim() ? parseFloat(cd) : null,
        massKg: mass && mass.trim() ? parseFloat(mass) / 1000 : null, canopyMaterial: 'Ripstop nylon', lineCount: 6, spillHoleDiameterM: spill * 0.0254, source: 'User defined' } });
      L.reload();
    } catch (e) { libError(e); }
  }));
  const kt = W.table(['Shock cord', 'g/m', 'Rated (lb)', 'Source']);
  const cords = withButtons(kt, W.button('Add shock cord...', async () => {
    try {
      const name = await D.input('Input', 'Name:'); if (!name || !name.trim()) return;
      const len = await askNum('Input', 'Length of a weighed sample (m):', 1.0), mass = await askNum('Input', 'Its mass (g):', 5.0);
      await api('/api/library/cords', { body: { name: name.trim(), linearDensityKgM: mass / 1000 / len, source: 'User weighed sample' } }); L.reload();
    } catch (e) { libError(e); }
  }));
  const yt = W.table(['Payload preset', 'Items', 'Total (g)', 'Description']);
  const payloads = withButtons(yt, W.button('New payload preset...', async () => {
    try {
      const name = await D.input('Input', 'Preset name:'); if (!name || !name.trim()) return;
      const spec = await D.input('Input', 'Items as <i>name=grams</i>, comma separated<br>e.g. Egg 1=61, Egg 2=61, Foam cradle=9', 'Egg 1=59, Egg 2=59'); if (spec === null) return;
      const items = spec.split(',').map((s) => s.split('=')).filter((kv) => kv.length === 2).map(([n, g]) => ({ name: n.trim(), massKg: parseFloat(g) / 1000, lengthM: 0.045, radiusM: 0.0225 }));
      if (!items.length) throw new Error('No items understood.');
      await api('/api/library/payloads', { body: { name: name.trim(), description: 'User defined', items } }); L.reload();
    } catch (e) { libError(e); }
  }));
  const dt = W.table(['Design', 'Title', 'Date', 'Motors', 'Mass model', 'Layout', 'Notes']);
  const designs = withButtons(dt,
    W.button('Open in Rocket Builder', async () => { const d = dt.selected(); if (!d) return; if (!await discardOk()) return; await openRocket({ source: 'design', id: d.id }); MainTabs.selectTitle('Rocket Builder'); }),
    W.button('Copy to OpenRocket/Designs', async () => { const d = dt.selected(); if (!d) return; const r = await api('/api/designs/' + d.id); D.message('Message', 'Written to ' + r.path); }));

  L.reload = async () => {
    const lib = await library(true);
    ft.setRows(lib.filaments.map((f) => ({ item: f, cells: [f.name, jd(f.densityGcm3), jd(f.foamFactor), (f.densityGcm3 * f.foamFactor).toFixed(3), f.source] })));
    pt.setRows(lib.printProfiles.map((p) => ({ item: p, key: p.id, cells: [p.name, String(p.walls), jd(p.lineWidthMm), Math.round(p.infill * 100) + '%', S3(p.skinMm, 3), jd(p.calibration), p.id === lib.defaultPrintProfile ? 'yes' : ''] })));
    const cur = filBox.value;
    filBox.setItems(lib.filaments.map((f) => ({ value: f.id, label: `${f.name} (${f.densityGcm3} g/cm³)` })), cur || (lib.filaments[0] && lib.filaments[0].id));
    filBox.style.width = '320px';
    calc();
    const rows = [];
    for (const [type, list] of Object.entries(lib.materials)) for (const m of list) rows.push({ item: { ...m, type }, cells: [type, m.name, jd(m.density), m.unit, m.source] });
    mt.setRows(rows);
    ct.setRows(lib.parachutes.map((p) => ({ item: p, cells: [p.label, (p.diameterM / 0.0254).toFixed(1), p.cd === null || p.cd === undefined ? 'auto (0.8)' : jd(p.cd), p.massKg ? (p.massKg * 1000).toFixed(1) : 'computed', p.canopyMaterial, String(p.lineCount), (p.spillHoleDiameterM / 0.0254).toFixed(1), p.source] })));
    kt.setRows(lib.cords.map((c) => ({ item: c, cells: [c.name, S3(c.gramsPerMetre, 2), c.ratedLb === null || c.ratedLb === undefined ? '' : c.ratedLb.toFixed(0), c.source] })));
    yt.setRows(lib.payloads.map((p) => ({ item: p, cells: [p.name, p.items.map((i) => `${i.name} ${(i.massKg * 1000).toFixed(0)} g`).join(', '), (p.totalMassKg * 1000).toFixed(1), p.description] })));
    const ds = await api('/api/designs');
    dt.setRows(ds.map((d) => ({ item: d, cells: [d.id, d.title, d.date, d.motors, d.massModel, d.layout, d.summary] })));
    OptionPanels.forEach((o) => o.fill());
  };
  const tabs = W.tabs([['Motors', motors], ['3D Print', print], ['Materials', materials], ['Parachutes', chutes], ['Shock Cords', cords], ['Payloads', payloads], ['ARC Designs', designs]], { key: 'libtab' });
  const foot = el('div', { class: 'gray', style: { paddingTop: '2px', whiteSpace: 'pre' } }, `Library file: ${S.info.libraryFile}   |   motor folder: ${S.info.motorFolder}`);
  L.reload();
  return el('div', { class: 'fill', style: { padding: '8px' } }, tabs, foot);
}

// ================================================================== Data Viewer (DataViewerPanel)
function dataViewerTab() {
  const path = W.tf(0, ''); path.style.width = '100%';
  const sheet = W.combo([]); sheet.setEnabled(false); sheet.style.width = '100%';
  const cap = W.spin(20000, 100, 5000000, 1000, { decimals: 0, width: 130 });
  const filter = W.tf(0, ''); filter.style.width = '100%';
  const highlight = W.cb('Highlight rows meeting both targets', true);
  const info = el('div', { class: 'gray', style: { paddingTop: '6px' } }, 'Pick a .xlsx, .csv, or .parquet file above and click Open.');
  let col = -1;
  const table = W.table([], {
    highlight: (r) => highlight.checked && col >= 0 && String(r.cells[col]).toLowerCase() === 'true',
    filter: (r) => { const t = filter.value.trim().toLowerCase(); return !t || r.cells.some((c) => String(c).toLowerCase().includes(t)); },
  });
  table.style.border = '1px solid #b8cfe5';
  let DATA = null;
  const load = async (sh) => {
    const p = path.value.trim();
    if (!p) { info.textContent = 'Choose a file first.'; return; }
    try { DATA = await api('/api/data?' + q({ path: p, cap: cap.value, sheet: sh }), { quiet: true }); }
    catch (e) { table.setColumns([]); table.setRows([]); info.textContent = /not found|No file/i.test(e.message) ? 'File not found: ' + p : /reads/.test(e.message) ? 'Unsupported file type -- expected .xlsx, .csv, or .parquet.' : 'Error opening ' + p.split('/').pop(); return; }
    const cols = DATA.columns.map((c, i) => c === '' ? 'col' + i : c);
    col = cols.findIndex((c) => c.toLowerCase() === 'meets_both');
    table.setColumns(cols);
    table.setRows(DATA.rows.map((r) => ({ cells: r.map((c) => c === null || c === undefined ? '' : String(c)) })));
    const shown = DATA.rows.length, total = DATA.total, more = shown < total ? ' (raise the row cap to see more)' : '';
    const n = p.toLowerCase();
    if (DATA.sheets) {
      sheet.setItems(DATA.sheets, DATA.sheet); sheet.setEnabled(true);
      info.textContent = `Sheet '${DATA.sheet}': showing ${grp(shown)} of ${grp(total)} row(s)${more}`;
    } else {
      sheet.setItems([]); sheet.setEnabled(false);
      info.textContent = n.endsWith('.parquet') ? `Parquet: showing ${grp(shown)} of ${grp(total)} row(s)${more} -- columns: ${DATA.columns.join(', ')}` : `CSV: showing ${grp(shown)} of ${grp(total)} row(s)${more}`;
    }
  };
  sheet.addEventListener('change', () => load(sheet.value));
  filter.addEventListener('input', () => table.refresh());
  highlight.addEventListener('toggle', () => table.refresh());
  const browse = W.button('Browse...', async () => { const f = await chooseFile('Open', ['xlsx', 'csv', 'parquet'], { current: path.value }); if (f) path.value = f; });
  const open = W.button('Open', () => load()); open.style.width = '134px';
  const grid = el('div', { style: { display: 'grid', gridTemplateColumns: 'max-content minmax(0,1fr) max-content max-content', gap: '8px', alignItems: 'center', padding: '4px 4px 8px' } },
    'File (.xlsx / .csv / .parquet):', path, browse, open,
    'Sheet (xlsx only):', sheet, 'Row cap:', cap,
    'Filter (any column contains):', filter, el('span', { style: { gridColumn: 'span 2' } }, highlight));
  DataViewer.open = (p) => { path.value = p; load(); MainTabs.selectTitle('Data Viewer'); };
  return el('div', { class: 'pad fill' }, grid, table, info);
}
const DataViewer = {};

// ================================================================== CFD and Fin Lab: the window's own panels, drawn on the server
/**
 * A panel of the desktop app (CfdPanel, LaunchPanel, FinLabPanel) shown as a picture the size of its box. Clicks,
 * drags and the wheel go to the real Swing controls; combo boxes and text fields get the page's own editors on top,
 * because their pop-ups and typing need a window the server doesn't have.
 */
function remotePanel(kind) {
  const id = Previews.id();
  const img = el('img', { draggable: 'false', alt: '', style: { position: 'absolute', left: 0, top: 0, width: '100%', height: '100%' } });
  const layer = el('div', { style: { position: 'absolute', inset: '0' } });
  const box = el('div', { style: { position: 'relative', flex: '1', minHeight: '0', overflow: 'hidden', background: 'var(--bg)' } }, img, layer);
  let hash = '0', controls = [], busy = false, again = false, fastUntil = 0, editing = null;
  const visible = () => box.isConnected && box.offsetParent !== null;
  async function refresh() {
    if (!visible()) return;
    if (busy) { again = true; return; }
    const w = box.clientWidth, h = box.clientHeight; if (w < 50 || h < 50) return;
    busy = true;
    try {
      const r = await fetch(`/api/view/${id}.png?` + q({ kind, w, h, s: Math.min(2, window.devicePixelRatio || 1), have: hash }));
      if (r.status === 200) {
        hash = r.headers.get('X-Frame-Hash') || '0';
        const url = URL.createObjectURL(await r.blob());
        const old = img.src; img.src = url; if (old.startsWith('blob:')) setTimeout(() => URL.revokeObjectURL(old), 1000);
      } else if (r.status !== 204) { busy = false; return; }
      // The controls only move when the picture changes; messages only follow a click. Skip the map otherwise.
      if (r.status === 200 || Date.now() < fastUntil || !controls.length) {
        const m = await api(`/api/view/${id}/map`, { quiet: true });
        controls = m.controls;
        for (const ev of m.events) handleEvent(ev);
      }
    } catch { /* next poll */ }
    busy = false;
    if (again) { again = false; refresh(); }
  }
  function handleEvent(ev) {
    if (ev.type === 'message') D.message(ev.title, ev.text, ev.kind);
    else if (ev.type === 'choose') {
      chooseFile(ev.dirs ? 'Choose a folder' : 'Open', ev.dirs ? null : (ev.ext ? [ev.ext] : null), { dirs: ev.dirs }).then((f) => api(`/api/view/${id}/choose`, { body: { path: f || '' } }).then(refresh));
    } else if (ev.type === 'audio') Speech.add(ev.data);
    else if (ev.type === 'hush') Speech.stop();
    else if (ev.type === 'tab') {
      if (!openMainTab(ev.title)) D.message('Ask', `${ev.title} isn't on this page${S.info.remote ? '' : '. It is in the Arc-Sim app'}.`, 'info');
    } else if (ev.type === 'opened' && S.info.remote && !ev.dir) {
      D.show('File written', el('a', { href: '/api/files/download?' + q({ path: ev.path }) }, ev.path), ['OK'], { icon: 'info' });
    }
  }
  const at = (x, y) => controls.find((c) => x >= c.x && x < c.x + c.w && y >= c.y && y < c.y + c.h);
  const pos = (e) => { const r = box.getBoundingClientRect(); return { x: Math.round(e.clientX - r.left), y: Math.round(e.clientY - r.top) }; };
  // Events go one at a time, in order: a release must never overtake its press.
  let chain = Promise.resolve();
  const send = (type, e, extra = {}) => {
    const p = pos(e);
    const body = JSON.stringify({ type, x: p.x, y: p.y, button: e.button, shift: e.shiftKey, alt: e.altKey, ctrl: e.ctrlKey, meta: e.metaKey, clicks: e.detail || 1, ...extra });
    chain = chain.then(() => fetch(`/api/view/${id}/event`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body })).catch(() => {});
    return chain;
  };
  const soon = () => { fastUntil = Date.now() + 4000; refresh(); setTimeout(refresh, 120); };
  function closeEditor(commit, enter = false) {
    if (!editing) return;
    const ed = editing; editing = null;
    // In line with the clicks, so a button pressed straight after typing sees the new text. Enter in a prompt box runs it again.
    if (commit && (ed.input.value !== ed.control.value || (enter && ed.control.prose))) {
      const body = { path: ed.control.path, text: ed.input.value, enter };
      ed.control.value = ed.input.value;
      chain = chain.then(() => api(`/api/view/${id}/set`, { body })).catch(() => {}).then(soon);
    }
    ed.input.remove();
  }
  function editText(c) {
    closeEditor(true);
    const input = el('input', { class: 'tf', spellcheck: 'false', style: { position: 'absolute', left: c.x + 'px', top: c.y + 'px', width: c.w + 'px', height: c.h + 'px', textAlign: c.align, zIndex: 2 } });
    input.value = c.value;
    layer.append(input);
    editing = { input, control: c };
    input.addEventListener('keydown', (e) => { if (e.key === 'Enter') closeEditor(true, true); if (e.key === 'Escape') closeEditor(false); if (e.key === 'Tab') { e.preventDefault(); closeEditor(true); } });
    input.addEventListener('blur', () => setTimeout(() => closeEditor(true), 0));
    setTimeout(() => { input.focus(); input.select(); }, 0);
  }
  layer.addEventListener('mousedown', (e) => {
    if (e.target.tagName === 'INPUT') return;
    e.preventDefault();
    closeEditor(true);
    const p = pos(e);
    const c = at(p.x, p.y);
    if (c && c.enabled && c.kind === 'combo') {
      const r = box.getBoundingClientRect();
      Menu.show(r.left + c.fx, r.top + c.fy + c.fh, c.items.map((label, i) => ({ label: (i === c.index ? '\u2713 ' : '') + label, action: () => api(`/api/view/${id}/set`, { body: { path: c.path, index: i } }).then(soon) })));
      const pop = document.querySelector('.popup'); if (pop) pop.style.minWidth = c.fw + 'px';
      return;
    }
    if (c && c.kind === 'text' && c.editable && e.button === 0) { editText(c); return; }
    const start = { x: e.clientX, y: e.clientY }; let moved = false, last = 0;
    send('press', e).then(soon);
    const move = (ev) => { if (Math.abs(ev.clientX - start.x) + Math.abs(ev.clientY - start.y) > 2) moved = true; const now = Date.now(); if (now - last < 40) return; last = now; send('drag', ev, { button: e.button }).then(refresh); };
    const up = (ev) => {
      window.removeEventListener('mousemove', move); window.removeEventListener('mouseup', up);
      send('release', ev).then(() => (moved ? null : send('click', ev))).then(soon);
    };
    window.addEventListener('mousemove', move); window.addEventListener('mouseup', up);
  });
  layer.addEventListener('dblclick', (e) => { const p = pos(e); const c = at(p.x, p.y); if (!c) send('click', e, { clicks: 2 }).then(soon); });
  layer.addEventListener('contextmenu', (e) => e.preventDefault());
  layer.addEventListener('wheel', (e) => { e.preventDefault(); closeEditor(true); send('wheel', e, { delta: Math.sign(e.deltaY) * Math.max(1, Math.round(Math.abs(e.deltaY) / 40)) }).then(soon); }, { passive: false });
  new ResizeObserver(() => refresh()).observe(box);
  setInterval(() => { if (visible() && !editing && (Date.now() < fastUntil || !document.hidden)) refresh(); }, 1000);
  setInterval(() => { if (visible() && !editing && Date.now() < fastUntil) refresh(); }, 250);
  box.refresh = refresh;
  return box;
}

function cfdTab() {
  const rocket = remotePanel('cfd');
  // Live Launch runs for hours, so a shared link gets the Rocket page only (finite volume is off there too).
  if (S.info.remote) return W.tabs([['Rocket', rocket, () => rocket.refresh()]], { key: 'cfdtab.remote' });
  const launch = remotePanel('launch');
  return W.tabs([['Rocket', rocket, () => rocket.refresh()], ['Live Launch', launch, () => launch.refresh()]], { key: 'cfdtab' });
}
function finLabTab() {
  const p = remotePanel('finlab');
  return p;
}

// ================================================================== menu bar (buildMenuBar)
function menuBar() {
  const bar = $('menubar');
  const file = el('div', { class: 'menu' }, 'File'), help = el('div', { class: 'menu' }, 'Help');
  bar.append(file, help);
  const local = () => !S.info.remote;
  const onlyHere = (what) => D.message(what, 'Only the computer running Arc-Sim can do this. Open the window there, or browser mode at http://127.0.0.1:' + location.port + '/ on that computer.', 'info');
  const fileItems = () => [
    { label: 'Preferences...', action: () => local() ? preferences() : onlyHere('Preferences') },
    { label: 'Open Browser Mode', tip: 'Serves the full app and opens it', action: () => window.open(location.origin + '/', '_blank') },
    { label: 'Share Browser Mode on Network...', tip: 'Lets other computers on your network open the app with a link that carries an access key', action: () => sharingInfo('Share on network') },
    { label: 'Public Fixed Address...', tip: 'Same https address every time, password protected; through ngrok (free account) or Tailscale Funnel', action: () => sharingInfo('Public fixed address') },
    { label: 'Share Publicly with Cloudflare...', tip: 'A public https link through a Cloudflare tunnel; needs cloudflared (brew install cloudflared)', action: () => sharingInfo('Share publicly') },
    { label: 'Set Access Password...', action: () => local() ? passwordDialog() : onlyHere('Arc-Sim access password') },
    '-',
    { label: 'Exit', action: () => { window.close(); setTimeout(() => D.message('Exit', 'Close this browser tab to leave browser mode. Arc-Sim keeps running on the host computer.'), 200); } },
  ];
  const helpItems = () => [
    { label: 'Open Quickstart Guide', action: quickstart }, '-', { label: 'About Arc-Sim', action: about },
  ];
  let armed = false;
  const open = (m, items) => { Menu.below(m, items()); armed = true; };
  file.addEventListener('mousedown', () => Menu.open && Menu.open.owner === file ? (Menu.close(), armed = false) : open(file, fileItems));
  help.addEventListener('mousedown', () => Menu.open && Menu.open.owner === help ? (Menu.close(), armed = false) : open(help, helpItems));
  file.addEventListener('mouseenter', () => { if (armed && Menu.open && Menu.open.owner !== file) open(file, fileItems); });
  help.addEventListener('mouseenter', () => { if (armed && Menu.open && Menu.open.owner !== help) open(help, helpItems); });
  document.addEventListener('mousedown', (e) => { if (!e.target.closest('#menubar') && !e.target.closest('.popup')) armed = false; });
}

async function preferences() {
  const p = await api('/api/prefs');
  const key = W.tf(28, p.weatherApiKey || ''); key.style.width = '100%';
  const body = el('div', { style: { display: 'flex', flexDirection: 'column', gap: '8px', width: '420px' } }, 'Weather API key (optional):', key,
    el('div', { style: { color: 'gray' }, html: 'Used by Weather-Driven Design (live weather) and "Use Current Location". Get a free key at weatherapi.com &mdash; you can skip this and set it later via File &gt; Preferences.' }));
  if (await D.show('Preferences', body, ['Cancel', 'OK']) === 1) {
    await api('/api/prefs', { body: { weatherApiKey: key.value.trim() } });
    S.info.weatherKeySet = !!key.value.trim();
  }
}
async function passwordDialog() {
  const p1 = W.tf(20, '', { type: 'password' }), p2 = W.tf(20, '', { type: 'password' });
  const f = W.form(); f.row('New password:', p1); f.row('Again:', p2);
  f.row('', el('small', {}, 'At least 8 characters. Leave both blank to remove the password.', el('br'), 'Changing it signs everyone out.'));
  for (;;) {
    if (await D.show('Arc-Sim access password', f, ['Cancel', 'OK']) !== 1) return;
    if (p1.value !== p2.value) { await D.message('Arc-Sim access password', 'The two entries differ.', 'warn'); continue; }
    try { await api('/api/config', { body: { accessPassword: p1.value }, quiet: true }); logLine(p1.value ? 'Access password set.' : 'Access password removed.'); return; }
    catch (e) { await D.message('Arc-Sim access password', e.message, 'warn'); }
  }
}
async function sharingInfo(title) {
  S.info = await api('/api/info');
  const lines = [S.info.publicUrl ? 'Public address: ' + S.info.publicUrl : 'No public link is on.', S.info.shared ? 'Shared on the local network.' : 'Not shared on the local network.',
    'Access password: ' + (S.info.passwordSet ? 'set' : 'not set'), '',
    'Sharing is switched on from the File menu of the Arc-Sim window on the host computer, or from Terminal there, e.g.', '  java -jar ArcSim.jar web --ngrok'];
  D.message(title, lines.join('\n'), 'info');
}
async function quickstart() {
  let r; try { r = await api('/api/quickstart', { quiet: true }); } catch (e) { return D.message('Quickstart guide not found', e.message, 'warn'); }
  const ta = el('textarea', { class: 'tf', readonly: true, style: { width: '760px', height: '480px', whiteSpace: 'pre-wrap', resize: 'both', fontSize: '12px' } });
  ta.value = r.text;
  D.show('Arc-Sim Quickstart', ta, ['OK']);
}
function about() {
  const body = el('div', { style: { display: 'flex', gap: '14px', width: '440px' } }, el('img', { src: '/icon.png', width: 64, height: 64, style: { flex: 'none' } }),
    el('div', { html: `<h2 style="margin:0 0 0">Arc-Sim</h2><p style="margin-top:2px">Version ${S.info.version}</p><p>Rocket flight simulation and design toolkit built on the OpenRocket core simulation engine (RK4 integration, Barrowman aerodynamics). Three engines: Full Factorial Sweep, Design Solver, and Weather-Driven Design. Plus a Rocket Builder, Geometry Exporter, and Data Viewer.</p><p style="color:gray">OpenRocket core is used under its own open-source license; see the project README for third-party notices.</p>` }));
  D.show('About Arc-Sim', body, ['OK']);
}

// ================================================================== status bar
function statusBar() {
  const spin = W.spin(S.info.atOnce, 1, S.info.maxAtOnce, 1, { decimals: 0, width: 46 });
  spin.dataset.tip = 'How many jobs run at the same time. Each heavy job (a sweep, a 3D CFD run) already uses several cores, so running many at once mostly shares the CPU between them.';
  if (S.info.admin && S.info.user) {
    // Signed in on /admin from another computer: the host.
    $('status').before(el('span', { class: 'flow g4', id: 'whoami' }, 'Host (admin)', el('a', { href: '/logout', title: 'Sign out of this browser' }, 'Sign Out')));
  }
  if (S.info.remote) {
    spin.setEnabled(false);
    spin.dataset.tip = 'How many web jobs run at once. The person hosting Arc-Sim sets this.';
    // Who this browser is signed in as, and a way out.
    if (S.info.user) {
      const out = el('a', { href: '/logout', title: 'Sign out of this browser' }, 'Sign Out');
      $('status').before(el('span', { class: 'flow g4', id: 'whoami' }, 'Signed in as', el('b', {}, S.info.user), out));
    }
  }
  spin.addEventListener('change', () => api('/api/jobs/atonce', { body: { n: spin.value } }).then(Jobs.poll));
  $('atonce').append(spin);
  Jobs.atOnce = spin;
  $('cpuBtn').textContent = S.info.cpu;
  $('cpuBtn').addEventListener('click', () => S.info.remote ? D.message('CPU Limit', 'Only the computer running Arc-Sim can change its CPU limit.') : cpuDialog());
  $('cancelAll').addEventListener('click', () => api('/api/jobs/cancel', { body: {} }).then(Jobs.poll));
}
async function cpuDialog() {
  const c = await api('/api/cpu');
  const on = W.cb('Limit how much CPU Arc-Sim uses', c.on);
  const count = W.spin(Math.min(c.count, c.total), 1, c.total, 1, { decimals: 0, width: 56 });
  const low = W.cb('Run at lower priority', c.lowPriority);
  const eff = W.cb('Efficiency cores only', c.efficiency); if (!c.efficiencyCores) eff.setEnabled(false);
  const body = el('div', { style: { display: 'flex', flexDirection: 'column', gap: '8px', width: '380px' } }, on, el('div', { class: 'flow' }, 'Use at most', count, `of ${c.total} cores`), low, eff);
  if (await D.show('CPU Limit', body, ['Cancel', 'OK']) !== 1) return;
  const r = await api('/api/cpu', { body: { on: on.checked, count: count.value, lowPriority: low.checked, efficiency: eff.checked } });
  $('cpuBtn').textContent = r.text;
}

// ================================================================== the main split (tabs above, log below)
function mainSplit() {
  const top = $('toppane'), bottom = $('bottompane'), div = $('maindiv'), box = $('mainsplit');
  if (!div) return; // no Log panel to split off: the job rows and status bar take what they need
  let frac = store.get('split.main', null);
  const apply = () => {
    const total = box.clientHeight - 9;
    if (frac === null) frac = Math.max(0.3, Math.min(0.85, (total - 300) / total));
    bottom.style.height = Math.max(0, Math.round(total * (1 - frac))) + 'px';
  };
  new ResizeObserver(apply).observe(box);
  div.addEventListener('mousedown', (e) => {
    if (e.target.tagName === 'I') return;
    e.preventDefault();
    const r0 = box.getBoundingClientRect();
    const move = (ev) => { frac = Math.max(0.1, Math.min(1, (ev.clientY - r0.top) / (box.clientHeight - 9))); apply(); };
    const up = () => { window.removeEventListener('mousemove', move); window.removeEventListener('mouseup', up); store.set('split.main', frac); };
    window.addEventListener('mousemove', move); window.addEventListener('mouseup', up);
  });
  const [a, b] = div.querySelectorAll('i');
  a.addEventListener('click', () => { frac = frac <= 0.12 ? 0.6 : 0.1; apply(); });
  b.addEventListener('click', () => { frac = frac >= 0.99 ? 0.6 : 1; apply(); });
  apply();
}


// ================================================================== Hosting (HostingPanel; host only)
/**
 * The window's Hosting tab, for the host: on the Mac's own browser, or signed in on <address>/admin. Address,
 * web cores and memory, everyone signed in (kick, block), and every visitor's job (raise, lower, run next, cancel).
 */
function hostingTab() {
  const post = (act, body) => api('/api/hosting/' + act, { body: body || {} }).then(render).catch(() => {});
  const status = el('span', {}, ' '), link = W.tf(0, '', { grow: true }); link.readOnly = true;
  const link2 = W.tf(0, '', { grow: true }); link2.readOnly = true; link2.style.display = 'none';
  const startStop = W.button('Start Hosting', async () => { await post(H && H.hosting ? 'stop' : 'start'); });
  const copy = W.button('Copy Link', () => { if (H && H.address) navigator.clipboard.writeText(H.address).catch(() => {}); });
  const openB = W.button('Open', () => { if (H && H.address) window.open(H.address, '_blank'); });
  const addrNote = W.hint('');
  const restart = W.button('Restart Arc-Sim', async () => {
    if ((await D.confirm('Restart Arc-Sim', 'Quit Arc-Sim on the Mac and open it again? Everyone is signed out, you included, and the site is down for about half a minute. Then sign in on /admin again.', ['Cancel', 'Restart'])) !== 1) return;
    try {
      await api('/api/hosting/restart', { body: {} });
      D.message('Restarting', 'Arc-Sim is restarting on the Mac. Reload this page in about 30 seconds and sign in on /admin again.', 'info');
    } catch { /* shown */ }
  }, { tip: 'Quits and reopens Arc-Sim on the Mac, e.g. after putting a new ArcSim.jar there. Hosting comes back by itself.' });
  const cores = W.spin(1, 1, 64, 1, { width: 60 }), mem = W.spin(4, 0.5, 64, 0.5, { width: 70, decimals: 1 });
  cores.addEventListener('change', () => post('cores', { n: cores.value }));
  mem.addEventListener('change', () => post('memory', { gb: mem.value }));
  const memNote = W.hint(''), coresOf = el('span', {}, '');
  const converge = W.cb('Web runs stop when converged', true, { tip: 'Finite volume runs from the web stop once Cd is projected within 0.5% of its final value.' });
  converge.addEventListener('toggle', () => post('converge', { on: converge.checked }));
  const convergeNote = W.hint('Finite volume runs from the web stop once Cd is projected within 0.5% of its final value (continuity residual below 1e-4) instead of running to the full criterion. Runs in the window always go to the full criterion.');
  const usersTitle = el('div', { class: 'tblhead' }, 'Users');
  const users = W.table([{ name: 'User ID', w: 130 }, { name: 'Status', w: 80 }, { name: 'Looking at', w: 170 }, { name: 'Address', w: 120 }, { name: 'Via', w: 90 }, { name: 'Signed in', w: 80 }, { name: 'Last seen', w: 80 }, { name: 'Browsers', w: 60 }, { name: 'Jobs' }], { sortable: false });
  const jobsTitle = el('div', { class: 'tblhead' }, 'Web jobs');
  const jobs = W.table([{ name: '#', w: 40 }, { name: 'User', w: 100 }, { name: 'Job', w: 240 }, { name: 'Priority', w: 60 }, { name: 'State', w: 80 }, { name: 'Progress', w: 140 }, { name: 'Threads', w: 60 }, { name: 'Memory (MB)', w: 90 }, { name: 'Time' }], { sortable: false });
  const selUser = () => users.selected(), selJob = () => jobs.selected();
  const ub = el('div', { class: 'buttonrow left' },
    W.button('Kick', () => { const u = selUser(); if (u) post('kick', { id: u.id }); }, { tip: 'Signs the user out and stops their jobs. They can sign back in.' }),
    W.button('Block', async () => { const u = selUser(); if (u && (await D.confirm('Block', `Block ${u.id}? They are kicked, and the ID and its address stay out until you unblock or restart Arc-Sim.`, ['Cancel', 'Block'])) === 1) post('block', { id: u.id }); }),
    W.button('Unblock All', () => post('unblock')));
  const jb = el('div', { class: 'buttonrow left' },
    W.button('Raise Priority', () => { const j = selJob(); if (j) post('job', { id: j.id, do: 'up' }); }),
    W.button('Lower Priority', () => { const j = selJob(); if (j) post('job', { id: j.id, do: 'down' }); }),
    W.button('Run Next', () => { const j = selJob(); if (j) post('job', { id: j.id, do: 'top' }); }, { tip: 'Puts the job ahead of everything else in the queue.' }),
    W.button('Cancel Job', () => { const j = selJob(); if (j) post('job', { id: j.id, do: 'cancel' }); }),
    W.button('Kick Its User', () => { const j = selJob(); if (j && j.owner) post('kick', { id: j.owner }); }));
  let H = null;
  const time = (ms) => ms ? new Date(ms).toLocaleTimeString([], { hour12: false }) : '';
  const ago = (ms) => { if (!ms) return ''; const s = (Date.now() - ms) / 1000; return s < 5 ? 'now' : s < 120 ? `${s.toFixed(0)} s ago` : `${(s / 60).toFixed(0)} min ago`; };
  function render(h) {
    if (!h) return;
    H = h;
    status.textContent = h.starting ? `Starting ${h.provider}...` : h.hosting ? `Hosting through ${h.provider}. ${h.connected} connected.` : (h.error ? 'Not hosting. ' + h.error : 'Not hosting.');
    link.value = h.address || '';
    restart.style.display = h.canRestart ? '' : 'none';
    link2.value = h.address2 || ''; link2.style.display = h.address2 ? '' : 'none';
    startStop.textContent = h.hosting ? 'Stop Hosting' : 'Start Hosting';
    startStop.disabled = !!h.starting || (!h.hosting && !h.ready);
    copy.disabled = openB.disabled = !h.address;
    addrNote.innerHTML = 'Visitors pick a user ID on the sign-in page and enter your password. Each ID gets its own folder (OpenRocket/Web Users/&lt;ID&gt;), rockets, jobs and log. Change how it hosts (ngrok, Cloudflare or both) on the window\'s Hosting tab. From another computer, sign in at &lt;address&gt;/admin with the admin password.';
    cores.setEnabled(true); cores.value = h.cores; coresOf.textContent = `of ${h.maxCores}`;
    mem.value = Math.round(h.memoryMb / 512) / 2;
    converge.checked = h.stopWhenConverged !== false;
    memNote.innerHTML = `Java can use ${(h.heapMb / 1024).toFixed(1)} GB in all (${(h.heapUsedMb / 1024).toFixed(1)} GB in use). Web jobs together use at most this many threads, so this many cores at full load. Jobs wait in the queue (highest priority first) until cores and memory free up; each user may have 3 going.`;
    const jobsOf = (id) => { let r = 0, q = 0; for (const j of h.jobs) if (String(j.owner).toLowerCase() === String(id).toLowerCase()) { if (j.state === 'running') r++; else if (j.state === 'queued') q++; } return r + q === 0 ? '' : r === 0 ? `${q} queued` : `${r} running${q ? `, ${q} queued` : ''}`; };
    users.setRows(h.users.map((u) => ({ key: u.id, item: u, cells: [u.id + (u.admin ? ' (host)' : ''), u.connected ? 'Connected' : 'Away', u.tab || '', u.address || '', u.via || (u.admin ? '' : 'this Mac'), time(u.signedIn), ago(u.lastSeen), u.sessions, jobsOf(u.id)] })));
    usersTitle.textContent = `Users: ${h.users.length} signed in, ${h.connected} connected${h.blocked.length ? ', blocked: ' + h.blocked.join(', ') : ''}`;
    const rank = (j) => j.state === 'running' ? 0 : j.state === 'queued' ? 1 : 2;
    const js = h.jobs.slice().sort((a, b) => rank(a) - rank(b) || b.priority - a.priority || a.id - b.id);
    jobs.setRows(js.map((j) => ({ key: j.id, item: j, cells: [j.id, j.owner, j.name, j.priority, j.stopping ? 'stopping' : j.state,
      j.total > 0 ? `${grp(j.processed)} / ${grp(j.total)} (${(100 * j.processed / j.total).toFixed(0)}%)` : '', j.state === 'running' ? j.threads : '', j.memMb,
      j.state === 'queued' ? 'waiting ' + fmtDuration(j.waiting || 0) : (j.elapsed || '') + (j.eta ? ', ' + j.eta + ' left' : '')] })));
    jobsTitle.textContent = `Web jobs: ${grp(h.memoryInUseMb)} MB of the ${grp(h.memoryMb)} MB memory budget in use, ${h.cores} ${h.cores === 1 ? 'core' : 'cores'}`;
  }
  const top = el('div', { class: 'hostgrid' },
    W.titled('Public Address', el('div', { class: 'pad6 col' }, status, link, link2, el('div', { class: 'flow' }, startStop, copy, openB, restart), addrNote)),
    W.titled('Web Limits', el('div', { class: 'pad6 col' }, el('div', { class: 'flow' }, 'CPU cores for the web:', cores, coresOf), el('div', { class: 'flow' }, 'Memory for the web (GB):', mem), memNote, converge, convergeNote)));
  const box = el('div', { class: 'pad fill col hosting' }, top,
    W.split(el('div', { class: 'fill col' }, usersTitle, users, ub), el('div', { class: 'fill col' }, jobsTitle, jobs, jb), { weight: 0.4, key: 'hosting' }));
  const poll = () => { if (box.isConnected && box.offsetParent) api('/api/hosting', { quiet: true }).then(render).catch(() => {}); };
  setInterval(poll, 1500); setTimeout(poll, 300);
  return box;
}
function fmtDuration(s) { s = Math.round(s); return s < 60 ? `${s} s` : s < 3600 ? `${Math.floor(s / 60)} min ${s % 60} s` : `${Math.floor(s / 3600)} h ${Math.floor(s % 3600 / 60)} min`; }

// ================================================================== Launch Day (phone layout, onsite)
/**
 * One column with big touch targets, for a phone at the field: pick the rocket, weigh it, pull the weather here,
 * and get the ballast for the altitude target, the ARC score to expect (+/-) and the go/no-go checks.
 * Phones open straight into this (phone mode); on a computer it's the Launch Day tab.
 */
// ================================================================== Flight Logs (calibrate against a real flight)
/**
 * Reads an altimeter log, flies the rocket in the same conditions, and fits two factors: OpenRocket's drag during
 * boost and coast (to the logged apogee) and the parachute's Cd (to the logged descent rate). Saved beside the rocket
 * as <name>.flightcal.json, every engine and Launch Day then flies it calibrated. Each fit goes in the flight notebook.
 */
function flightLogTab() {
  const ork = P.ork('flightlog.orkFile');
  const opts = rocketOptions('flightlog');
  const mass = P.spin('flightlog.massG', W.spin(0, 0, 100000, 0.1, { decimals: 1, width: 100 }));
  const calLine = el('span', { class: 'hintline' }, '');
  const clearCal = W.button('Remove Calibration', async () => {
    if (!ork.value.trim()) return;
    if ((await D.confirm('Remove calibration', 'Delete this rocket\'s flight-log calibration? Engines and Launch Day then fly it as drawn.', ['Cancel', 'Remove'])) !== 1) return;
    await api('/api/flightlog/clear', { body: { path: ork.value.trim() } }); showCal();
  }, { disabled: true });
  const showCal = async () => {
    clearCal.disabled = true;
    const p = ork.value.trim();
    if (!p) { calLine.textContent = ''; return; }
    try {
      const c = await api('/api/flightlog/calibration?' + q({ path: p }), { quiet: true });
      if (c.calibration) { calLine.textContent = `Calibrated: ${c.text} (${c.file}${c.calibration.info && c.calibration.info.fitted ? ', fitted ' + c.calibration.info.fitted : ''})`; clearCal.disabled = false; }
      else calLine.textContent = 'Not calibrated: engines fly it as drawn.';
    } catch { calLine.textContent = ''; }
  };
  ork.addEventListener('change', showCal);

  const site = siteSelector('flightlog');
  const sp = (key, v, mn, mx, st, w) => P.spin('flightlog.' + key, W.spin(v, mn, mx, st, { width: w || 90 }));
  const wAvg = sp('windAvg', 2, 0, 30, 0.1), wGust = sp('windGust', 3, 0, 40, 0.1), wDir = sp('windDir', 270, 0, 360, 1),
    tempC = sp('tempC', 15, -40, 50, 0.5), press = sp('pressureMbar', 1013.25, 800, 1100, 0.5), rod = sp('rodAngleDeg', 0, 0, 30, 1);
  const pull = W.button('Pull Weather Now', async () => {
    const c = site.coords(); if (!c) return;
    try { const r = await api('/api/weather?' + q({ lat: c.lat, lon: c.lon, alt: c.altM || 0 })); wAvg.setValue(+r.windAvg.toFixed(1)); wGust.setValue(+r.windGust.toFixed(1)); wDir.setValue(Math.round(r.windDir)); tempC.setValue(+r.tempC.toFixed(1)); press.setValue(+r.pressureMbar.toFixed(1)); } catch { /* shown */ }
  }, { tip: 'Fills in the weather at the site right now. For an older flight, type in what it was that day.' });

  // The log and how to read its columns.
  const logPath = P.text('flightlog.logPath', W.tf(0, ''));
  const logRow = el('div', { class: 'row' }, el('span', { class: 'grow' }, logPath),
    el('div', { class: 'flow g4 nowrap' }, W.button('Browse...', async () => {
      const f = await chooseFile('Open a flight log', ['csv', 'txt'], { current: logPath.value, uploadFolder: 'OpenRocket/Flight Logs' });
      if (f) { logPath.value = f; logPath.dispatchEvent(new Event('change')); }
    })));
  logPath.style.width = '100%';
  const colCombo = () => { const c = W.combo([], ''); c.style.width = '210px'; return c; };
  const tCol = colCombo(), aCol = colCombo(), pCol = colCombo(), vCol = colCombo();
  const tUnit = W.combo([{ value: 'auto', label: 'auto' }, 's', 'ms', 'us'], 'auto', { width: 70 });
  const aUnit = W.combo([{ value: 'auto', label: 'auto (fit decides)' }, { value: 'ft', label: 'ft' }, { value: 'm', label: 'm' }], 'auto', { width: 140 });
  const pUnit = W.combo([{ value: 'auto', label: 'auto' }, 'Pa', 'mbar', 'kPa', 'inHg', 'psi'], 'auto', { width: 70 });
  const logInfo = el('div', { class: 'hint wide' }, 'Pick a log: CSV or text from any altimeter (Jolly Logic, Eggtimer, PerfectFlite, Featherweight, Altus Metrum, your own logger). Altitude or pressure against time.');
  let parsed = null;
  const mappingNow = () => ({ timeCol: +tCol.value, altCol: +aCol.value, pressureCol: +pCol.value, velocityCol: +vCol.value, timeUnit: tUnit.value, altUnit: aUnit.value, pressureUnit: pUnit.value });
  const parse = async (useMapping) => {
    const p = logPath.value.trim();
    if (!p) return;
    try {
      parsed = await api('/api/flightlog/parse', { body: { path: p, mapping: useMapping ? mappingNow() : undefined } });
    } catch { parsed = null; return; }
    const cols = (none) => [{ value: -1, label: none }, ...parsed.headers.map((h, i) => ({ value: i, label: `${i + 1}: ${h}` }))];
    const m = parsed.mapping;
    tCol.setItems(cols('(pick one)'), m.timeCol); aCol.setItems(cols('(none: use pressure)'), m.altCol); pCol.setItems(cols('(none)'), m.pressureCol); vCol.setItems(cols('(none)'), m.velocityCol);
    tUnit.value = m.timeUnit; aUnit.value = m.altUnit; pUnit.value = m.pressureUnit;
    if (parsed.error) { logInfo.textContent = `${parsed.rows} rows. ${parsed.error}`; chart.draw({ log: null }); return; }
    const ft = (v, d = 0) => v === null || v === undefined ? '-' : v.toFixed(d);
    logInfo.textContent = `${parsed.rows} rows. Apogee ${ft(parsed.apogeeFt)} ft at ${ft(parsed.apogeeTimeS, 1)} s, descent ${ft(parsed.descentFps, 1)} ft/s, `
      + (parsed.flightTimeS !== null ? `flight time ${ft(parsed.flightTimeS, 1)} s` : `flight time about ${ft(parsed.flightTimeEstimatedS, 1)} s (extrapolated)`)
      + (parsed.maxVelocityFps !== null ? `, top speed ${ft(parsed.maxVelocityFps)} ft/s` : '') + '. ' + (parsed.notes || []).join(' ');
    chart.draw({ log: parsed.curve });
  };
  logPath.addEventListener('change', () => parse(false));
  [tCol, aCol, pCol, vCol, tUnit, aUnit, pUnit].forEach((c) => c.addEventListener('change', () => parse(true)));

  // Chart: the log, the simulation as drawn, and calibrated.
  const chart = flightChart();

  // Results
  const res = W.table([{ name: '', w: 150 }, { name: 'Logged' }, { name: 'As drawn' }, { name: 'Calibrated' }], { sortable: false });
  res.style.height = '112px'; res.style.flex = 'none';
  const fitLine = el('div', { class: 'hint wide' }, '');
  const notes = W.tf(0, ''); notes.style.width = '100%'; notes.placeholder = 'Notes: field, launch conditions, what went right or wrong...';
  const flightDate = W.tf(10, new Date().toISOString().slice(0, 10));
  const apply = W.cb('Use it for this rocket (engines and Launch Day fly it calibrated)', true);
  let fitKey = null;
  const save = W.button('Save to Notebook', async () => {
    if (!fitKey) return;
    const r = await api('/api/flightlog/save', { body: { key: fitKey, notes: notes.value, flightDate: flightDate.value, apply: apply.checked } });
    D.message('Saved', r.applied ? `Calibration saved as ${r.saved}.` + (r.copied ? ` The rocket is a shared design, so a copy of it went to your folder (${r.rocket}) with the calibration; use that copy, or the original, which picks the calibration up from there.` : '') : 'Saved to the notebook (not applied to the rocket).');
    fitKey = null; save.disabled = true; showCal(); loadBook();
  }, { primary: true, disabled: true });

  const run = W.button('Fit Drag + Parachute', async () => {
    if (!ork.value.trim()) return D.message('No rocket', 'Pick the .ork of the rocket that flew.', 'warn');
    if (!logPath.value.trim()) return D.message('No log', 'Pick the flight log.', 'warn');
    fitKey = null; save.disabled = true; res.setRows([]); fitLine.textContent = 'Fitting...';
    Jobs.start('/api/jobs/calibrate', {
      path: ork.value.trim(), options: opts.read(), massG: mass.value > 0 ? mass.value : undefined, logPath: logPath.value.trim(), mapping: parsed ? mappingNow() : undefined,
      rodAngleDeg: rod.value, weather: { site: site.site(), windAvg: wAvg.value, windGust: wGust.value, windDir: wDir.value, tempC: tempC.value, pressureMbar: press.value },
    }, (j) => { if (j.total > 0) fitLine.textContent = `Fitting... ${Math.round(100 * j.processed / j.total)}%`; }, (j) => {
      if (j.state !== 'done' || !j.result) { fitLine.textContent = j.state === 'stopped' ? 'Stopped.' : 'The fit failed.'; return; }
      const r = j.result, f = (v, d = 0) => v === null || v === undefined ? '-' : v.toFixed(d);
      res.setRows([
        { cells: ['Apogee (ft)', f(r.log.apogeeFt), f(r.before.apogeeFt), f(r.after.apogeeFt)] },
        { cells: ['Descent (ft/s)', f(r.log.descentFps, 1), f(r.before.descentFps, 1), f(r.after.descentFps, 1)] },
        { cells: ['Flight time (s)', f(r.log.timeS, 1) + (r.log.timeMeasured ? '' : ' (est.)'), f(r.before.timeS, 1), f(r.after.timeS, 1)] },
        { cells: ['RMS altitude error (ft)', '', f(r.before.rmsFt, 1), f(r.after.rmsFt, 1)] },
        { cells: ['ARC score', f(r.log.arcScore, 1), '', ''] },
      ]);
      fitLine.textContent = `Drag x${r.dragFactor.toFixed(3)}${r.dragPlusMinusPct !== null ? ` (+/- ${r.dragPlusMinusPct.toFixed(1)}% per 1% of altimeter error)` : ''}, parachute Cd x${r.chuteFactor.toFixed(3)}. `
        + `Motor ${r.motor || 'as in the file'}, launch mass ${r.flownMassG.toFixed(1)} g (file ${r.modelMassG.toFixed(1)} g), altitude read as ${r.altUnit === 'ft' ? 'feet' : 'metres'}. ` + (r.notes || []).join(' ');
      chart.draw({ log: r.curves.log, before: r.curves.before, after: r.curves.after });
      fitKey = r.key; save.disabled = false;
    });
  }, { primary: true });

  // Notebook
  const book = W.table([{ name: 'Saved', w: 130 }, { name: 'Flight', w: 85 }, { name: 'Rocket', w: 130 }, { name: 'Motor', w: 130 }, { name: 'Mass (g)', w: 70 }, { name: 'Apogee (ft)', w: 75 },
    { name: 'Time (s)', w: 60 }, { name: 'ARC score', w: 70 }, { name: 'Sim before (ft)', w: 95 }, { name: 'Drag x', w: 60 }, { name: 'Chute x', w: 60 }, { name: 'Used', w: 40, bool: true }, { name: 'Notes' }]);
  const loadBook = async () => {
    let list = [];
    try { list = await api('/api/flightlog/notebook', { quiet: true }); } catch { return; }
    book.setRows(list.map((e) => ({ key: e.id, item: e, cells: [(e.saved || '').replace('T', ' '), e.flightDate || '', e.rocket, e.motor || '', e.massG ?? null,
      e.logApogeeFt === null ? null : Math.round(e.logApogeeFt), e.logTimeS === null ? null : +e.logTimeS.toFixed(1), e.arcScore === null || e.arcScore === undefined ? null : +e.arcScore.toFixed(1),
      e.simApogeeBeforeFt === null ? null : Math.round(e.simApogeeBeforeFt), +e.dragFactor.toFixed(3), +e.chuteFactor.toFixed(3), !!e.applied, e.notes || ''] })));
  };
  const bookButtons = el('div', { class: 'buttonrow left' },
    W.button('Edit Notes...', async () => { const e = book.selected(); if (!e) return; const t = await D.input('Notes', 'Notes for this flight:', e.notes || ''); if (t !== null) { await api('/api/flightlog/notebook', { body: { id: e.id, notes: t } }); loadBook(); } }),
    W.button('Download Log', () => { const e = book.selected(); if (e && e.log) download('/api/files/download?' + q({ path: e.log })); }),
    W.button('Use This Log', () => { const e = book.selected(); if (!e) return; if (e.log) { logPath.value = e.log; parse(false); } if (e.rocketPath) { ork.value = e.rocketPath; showCal(); } }),
    W.button('Delete', async () => { const e = book.selected(); if (!e) return; if ((await D.confirm('Delete', `Delete the ${e.rocket} flight from the notebook? The calibration file stays.`, ['Cancel', 'Delete'])) === 1) { await api('/api/flightlog/notebook', { body: { id: e.id, delete: true } }); loadBook(); } }),
    W.button('Refresh', loadBook));

  const rf = W.form();
  rf.row('Rocket (.ork) file:', fileRow(ork, 'ork'));
  rf.row('', opts);
  rf.row('Weighed launch mass (g):', el('div', { class: 'flow g4' }, mass, W.label('0 = trust the file; the difference goes into the ballast')));
  rf.row('', el('div', { class: 'flow g4' }, calLine, clearCal));
  const cf = W.form();
  cf.row('Launch site:', site);
  cf.row('Wind (m/s):', el('div', { class: 'flow g4' }, wAvg, 'gusts:', wGust, 'from (deg):', wDir, pull));
  cf.row('Temperature (C):', el('div', { class: 'flow g4' }, tempC, 'pressure (mbar):', press, 'rail tilt (deg):', rod));
  const lf = W.form();
  lf.row('Flight log:', logRow);
  lf.row('Time column:', el('div', { class: 'flow g4' }, tCol, 'unit:', tUnit));
  lf.row('Altitude column:', el('div', { class: 'flow g4' }, aCol, 'unit:', aUnit));
  lf.row('Pressure column:', el('div', { class: 'flow g4' }, pCol, 'unit:', pUnit));
  lf.row('Velocity column:', vCol);
  lf.full(logInfo);
  const left = el('div', { class: 'scroll fill' }, W.group('Rocket as flown', rf), W.group('Conditions that day', cf), W.group('Altimeter log', lf),
    el('div', { class: 'buttonrow left' }, run));
  const sf = W.form();
  sf.row('Flight date:', flightDate);
  sf.row('Notes:', notes);
  sf.row('', apply);
  const right = el('div', { class: 'fill' }, W.titled('Log against simulation', chart), res, fitLine, W.titled('Save', sf, el('div', { class: 'buttonrow left' }, save)));
  const top = el('div', { class: 'flgrid fill' }, left, right);
  const bottom = el('div', { class: 'fill' }, el('div', { class: 'tblhead' }, 'Flight notebook'), book, bookButtons);
  showCal(); loadBook();
  if (logPath.value.trim()) parse(false);
  return el('div', { class: 'pad fill' }, W.split(top, bottom, { weight: 0.68, key: 'fl' }));
}

/** Altitude (ft) against time (s): the log as dots, the simulation as drawn (grey) and calibrated (red). */
function flightChart(names) {
  const N = { log: 'Altimeter', before: 'As drawn', after: 'Calibrated', ...(names || {}) };
  const cv = el('canvas', { class: 'flchart' });
  let data = {};
  const draw = (d) => {
    if (d) data = d;
    const dpr = window.devicePixelRatio || 1, w = cv.clientWidth || 600, h = cv.clientHeight || 260;
    cv.width = w * dpr; cv.height = h * dpr;
    const g = cv.getContext('2d'); g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.fillStyle = '#fff'; g.fillRect(0, 0, w, h);
    const series = [data.log, data.before, data.after].filter(Boolean);
    const L = 52, R = 10, T = 22, B = 30;
    g.strokeStyle = '#7a8a99'; g.strokeRect(L, T, w - L - R, h - T - B);
    if (!series.length) { g.fillStyle = '#666'; g.font = '12px sans-serif'; g.fillText('Pick a log to see it here.', L + 12, T + 22); return; }
    let tMax = 1, aMax = 10;
    for (const s of series) { tMax = Math.max(tMax, s.t[s.t.length - 1]); aMax = Math.max(aMax, ...s.ft); }
    const nice = (v) => { const p = Math.pow(10, Math.floor(Math.log10(v))); const m = v / p; return (m <= 1 ? 1 : m <= 2 ? 2 : m <= 5 ? 5 : 10) * p; };
    tMax = Math.ceil(tMax / nice(tMax / 8)) * nice(tMax / 8); aMax = Math.ceil(aMax * 1.05 / nice(aMax / 6)) * nice(aMax / 6);
    const X = (t) => L + (w - L - R) * t / tMax, Y = (a) => T + (h - T - B) * (1 - a / aMax);
    g.font = '11px sans-serif'; g.fillStyle = '#333'; g.strokeStyle = '#e3e8ee';
    for (let t = 0, s = nice(tMax / 8); t <= tMax + 1e-9; t += s) { g.beginPath(); g.moveTo(X(t), T); g.lineTo(X(t), h - B); g.stroke(); g.fillText(String(+t.toFixed(1)), X(t) - 6, h - B + 14); }
    for (let a = 0, s = nice(aMax / 6); a <= aMax + 1e-9; a += s) { g.beginPath(); g.moveTo(L, Y(a)); g.lineTo(w - R, Y(a)); g.stroke(); g.fillText(String(Math.round(a)), 6, Y(a) + 4); }
    g.fillText('ft', 6, 13); g.fillText('s', w - R - 8, h - 6);
    const line = (s, color, dash) => { if (!s) return; g.strokeStyle = color; g.lineWidth = 2; g.setLineDash(dash || []); g.beginPath(); s.t.forEach((t, i) => { const x = X(t), y = Y(Math.max(0, s.ft[i])); if (i) g.lineTo(x, y); else g.moveTo(x, y); }); g.stroke(); g.setLineDash([]); g.lineWidth = 1; };
    // Log first, so the calibrated line, which should sit right on it, stays visible.
    if (data.log) { g.fillStyle = 'rgba(31,95,168,0.55)'; data.log.t.forEach((t, i) => { g.fillRect(X(t) - 1.5, Y(Math.max(0, data.log.ft[i])) - 1.5, 3, 3); }); }
    line(data.before, '#9aa5b1', [6, 4]);
    line(data.after, '#d0342c');
    let lx = w - R - 300; const key = (c, label, dots) => { g.fillStyle = c; g.strokeStyle = c; if (dots) g.fillRect(lx, 6, 6, 6); else { g.lineWidth = 2; g.beginPath(); g.moveTo(lx - 4, 9); g.lineTo(lx + 10, 9); g.stroke(); g.lineWidth = 1; } g.fillStyle = '#222'; g.fillText(label, lx + 14, 13); lx += 100; };
    if (data.log) key('#1f5fa8', N.log, true);
    if (data.before) key('#9aa5b1', N.before);
    if (data.after) key('#d0342c', N.after);
  };
  cv.draw = draw;
  new ResizeObserver(() => draw()).observe(cv);
  return cv;
}

function launchDayTab() {
  const saved = store.get('ld', {});
  const field = (label, input, hint) => el('label', { class: 'ld-field' }, el('span', { class: 'ld-label' }, label), input, hint ? el('span', { class: 'ld-hint' }, hint) : null);
  const num = (v, step, ph) => { const i = el('input', { type: 'number', inputmode: 'decimal', step: String(step), placeholder: ph || '' }); if (v !== undefined && v !== null && v !== '') i.value = v; return i; };
  const mph = (ms) => (ms / 0.44704).toFixed(0);

  // Rocket
  const rocket = el('select', { class: 'ld-input' }, el('option', { value: '' }, 'Loading rockets...'));
  const mass = num(saved.massG, 0.1, 'e.g. 612.4');
  const useCal = el('input', { type: 'checkbox' }); useCal.checked = saved.useCal !== false;
  // ARC eggs weigh 55-63 g each; the slider sets every egg mass component in the file to the eggs actually flying.
  const eggOn = el('input', { type: 'checkbox' }); eggOn.checked = saved.eggOn !== false;
  const egg = el('input', { type: 'range', min: 55, max: 63, step: 0.5, value: saved.eggG ?? 59, class: 'ld-range', style: { width: '100%' } });
  const eggVal = el('b', {}, '');
  const showEgg = () => { eggVal.textContent = eggOn.checked ? `${(+egg.value).toFixed(1)} g each (${(2 * egg.value).toFixed(0)} g for two)` : 'as in the file'; egg.disabled = !eggOn.checked; };
  egg.addEventListener('input', showEgg); eggOn.addEventListener('change', showEgg);
  // Egg survival: what an egg can take and how far its padding can crush at landing.
  const eggLimit = num(saved.eggLimit ?? 49, 1, 'N'); eggLimit.style.width = '80px';
  const padding = num(saved.padding ?? '', 1, 'mm'); padding.style.width = '80px';
  const calHint = el('span', { class: 'ld-hint' }, '');
  const calRow = el('label', { class: 'ld-checkrow', style: { display: 'none' } }, useCal, ' Use the flight-log calibration ', calHint);
  const checkCal = async () => {
    calRow.style.display = 'none';
    let path = rocket.value;
    if (!path) return;
    try {
      if (path.startsWith('design:')) path = (await api('/api/designs/' + path.slice(7), { quiet: true })).path;
      const c = await api('/api/flightlog/calibration?' + q({ path }), { quiet: true });
      if (c.calibration) { calHint.textContent = '(' + c.text + ')'; calRow.style.display = ''; }
    } catch { /* none */ }
  };
  rocket.addEventListener('change', checkCal);
  const loadRockets = async () => {
    let files = [];
    try { files = await api('/api/files?' + q({ dir: '.' }), { quiet: true }); } catch { /* offline */ }
    let designs = [];
    try { designs = await api('/api/designs', { quiet: true }); } catch { /* none */ }
    const orks = files.filter((f) => f.name.toLowerCase().endsWith('.ork'));
    rocket.innerHTML = '';
    rocket.append(el('option', { value: '' }, 'Choose a rocket...'));
    if (orks.length) rocket.append(el('optgroup', { label: 'Your files' }, ...orks.map((f) => el('option', { value: f.path }, f.name.replace(/\.ork$/i, '') + (f.folder ? '  (' + f.folder + ')' : '')))));
    if (designs.length) rocket.append(el('optgroup', { label: 'ARC designs' }, ...defaultFirst(designs).map((d) => el('option', { value: 'design:' + d.id }, d.label || d.id + ' - ' + d.title))));
    if (saved.rocket && ![...rocket.options].some((o) => o.value === saved.rocket)) rocket.append(el('option', { value: saved.rocket }, saved.rocketLabel || saved.rocket));
    rocket.value = saved.rocket || 'design:' + S.info.defaultRocket.id;
    if (rocket.selectedIndex < 0) rocket.value = '';
    checkCal();
  };

  // Motor: search the library (tap a row), or keep the file's motor; delay from that motor's standard delays.
  let motor = saved.motor || null; // { spec, label, delays }
  const motorBtn = el('button', { type: 'button', class: 'ld-input ld-pick' });
  const delay = el('select', { class: 'ld-input' });
  const motorPanel = el('div', { class: 'ld-motors', style: { display: 'none' } });
  const mq = el('input', { type: 'search', class: 'ld-input', placeholder: 'Search: F42, AeroTech F, 24 mm...', autocomplete: 'off' });
  const diaSeg = el('div', { class: 'ld-seg' });
  let dia = saved.motorDia || '';
  const mlist = el('div', { class: 'ld-mlist' });
  const showMotor = () => {
    motorBtn.textContent = motor ? motor.label : 'As in the rocket file';
    const keep = saved.delayS ?? '';
    delay.innerHTML = '';
    delay.append(el('option', { value: '' }, motor ? `Motor's first delay (${motor.delays && motor.delays.length ? motor.delays[0] + ' s' : 'none listed'})` : "As in the rocket file"));
    for (const d of (motor && motor.delays) || []) delay.append(el('option', { value: String(d) }, `${d} s`));
    if ([...delay.options].some((o) => o.value === String(keep))) delay.value = String(keep);
  };
  const drawDia = () => {
    diaSeg.innerHTML = '';
    for (const [v, l] of [['', 'Any size'], ['18', '18 mm'], ['24', '24 mm'], ['29', '29 mm']]) {
      diaSeg.append(el('button', { type: 'button', class: 'ld-segbtn' + (dia === v ? ' on' : ''), onclick: () => { dia = v; drawDia(); search(); save(); } }, l));
    }
  };
  let searchTimer = null, searchSeq = 0;
  const search = () => {
    clearTimeout(searchTimer);
    searchTimer = setTimeout(async () => {
      const seq = ++searchSeq;
      let r;
      try { r = await api('/api/motors?' + q({ q: mq.value.trim(), dia: dia || undefined, current: 1, limit: 40 }), { quiet: true }); } catch { return; }
      if (seq !== searchSeq) return;
      mlist.innerHTML = '';
      mlist.append(el('button', { type: 'button', class: 'ld-mrow' + (!motor ? ' on' : ''), onclick: () => pick(null) }, el('b', {}, 'As in the rocket file'), el('span', { class: 'ld-hint' }, 'Fly the motor saved in the .ork')));
      const seen = new Set();
      for (const m of r.motors) {
        // A motor with several thrust curves is one choice: the run uses the certification curve when there is one.
        const spec = m.manufacturerShort + '|' + m.designation;
        if (seen.has(spec)) continue;
        seen.add(spec);
        const label = `${m.manufacturerShort} ${m.designation}`;
        const sub = `${m.impulseClass} · ${m.diameterMm.toFixed(0)} mm · ${m.totalImpulseNs.toFixed(1)} Ns · ${m.avgThrustN.toFixed(0)} N avg · ${m.burnTimeS.toFixed(2)} s burn${m.delays && m.delays.length ? ' · delays ' + m.delays.join('/') : ''}`;
        mlist.append(el('button', { type: 'button', class: 'ld-mrow' + (motor && motor.spec === m.manufacturerShort + '|' + m.designation ? ' on' : ''), onclick: () => pick({ spec: m.manufacturerShort + '|' + m.designation, label, delays: m.delays || [] }) }, el('b', {}, label), el('span', { class: 'ld-hint' }, sub)));
      }
      if (!r.motors.length) mlist.append(el('div', { class: 'ld-hint' }, 'No motors match.'));
    }, 200);
  };
  const pick = (m) => { motor = m; saved.delayS = ''; showMotor(); motorPanel.style.display = 'none'; save(); };
  motorBtn.addEventListener('click', () => { const open = motorPanel.style.display === 'none'; motorPanel.style.display = open ? '' : 'none'; if (open) { search(); mq.focus(); } });
  mq.addEventListener('input', search);
  motorPanel.append(mq, diaSeg, mlist);
  drawDia(); showMotor();

  // Conditions
  const sites = S.info.sites || [];
  let site = saved.site || (sites[0] && sites[0].id) || 'SPAAR_LANCASTER';
  let here = saved.here || null;
  const siteBtns = el('div', { class: 'ld-seg' });
  const wAvg = num(saved.windAvg ?? 0, 0.1), wGust = num(saved.windGust ?? 0, 0.1), wDir = num(saved.windDir ?? 0, 1), temp = num(saved.tempC ?? 15, 0.5), press = num(saved.pressureMbar ?? 1013.25, 0.1), rod = num(saved.rodAngleDeg ?? 0, 1);
  const wxStatus = el('div', { class: 'ld-hint' }, saved.wx || 'Weather not pulled yet.');
  const windLine = el('div', { class: 'ld-hint' });
  const showWind = () => { windLine.textContent = `${mph(+wAvg.value || 0)} mph, gusts ${mph(+wGust.value || 0)} mph, from ${compass(+wDir.value || 0)}`; };
  [wAvg, wGust, wDir].forEach((i) => i.addEventListener('input', showWind));
  const clubSel = el('select', { class: 'ld-input', title: S.info.sitesNote || '' }, el('option', { value: '' }, 'Other NAR club...'), ...sites.slice(2).map((x) => el('option', { value: x.id }, x.label)));
  clubSel.addEventListener('change', () => { if (clubSel.value) { site = clubSel.value; drawSites(); save(); } });
  const drawSites = () => {
    siteBtns.innerHTML = '';
    const opts = [...sites.slice(0, 2).map((x) => ({ id: x.id, label: x.label.split(/[\/(]/)[0].trim() })), { id: 'HERE', label: here ? 'Here (GPS)' : 'Here (use GPS)' }];
    for (const o of opts) siteBtns.append(el('button', { type: 'button', class: 'ld-segbtn' + (site === o.id ? ' on' : ''), onclick: () => { if (o.id === 'HERE') locate(); else { site = o.id; drawSites(); save(); } } }, o.label));
    clubSel.value = sites.slice(2).some((x) => x.id === site) ? site : '';
  };
  const coords = () => site === 'HERE' && here ? { lat: here.lat, lon: here.lon, altM: here.altM } : (sites.find((x) => x.id === site) || sites[0]);
  const siteSpec = () => site === 'HERE' && here ? { id: 'CUSTOM', label: 'Here (GPS)', lat: here.lat, lon: here.lon, altM: here.altM } : site;
  const locate = () => {
    if (!navigator.geolocation) return D.message('No GPS', 'This browser has no location access. Pick a field instead.', 'warn');
    wxStatus.textContent = 'Finding you...';
    navigator.geolocation.getCurrentPosition((p) => {
      here = { lat: +p.coords.latitude.toFixed(5), lon: +p.coords.longitude.toFixed(5), altM: p.coords.altitude ? Math.round(p.coords.altitude) : 0 };
      site = 'HERE'; drawSites(); save(); pullWeather();
    }, (e) => { wxStatus.textContent = 'Location failed: ' + e.message + ' (allow location for this site, or pick a field).'; }, { enableHighAccuracy: true, timeout: 15000 });
  };
  const pullWeather = async () => {
    const c = coords();
    if (!c) return;
    wxStatus.textContent = 'Pulling weather...';
    try {
      const r = await api('/api/weather?' + q({ lat: c.lat, lon: c.lon, alt: c.altM || 0 }), { quiet: true });
      wAvg.value = r.windAvg.toFixed(1); wGust.value = r.windGust.toFixed(1); wDir.value = Math.round(r.windDir); temp.value = r.tempC.toFixed(1); press.value = r.pressureMbar.toFixed(1);
      wxStatus.textContent = `${r.location}: "${r.condition}", fetched ${r.fetched}`;
      showWind(); save();
    } catch (e) { wxStatus.textContent = 'Weather failed: ' + e.message; }
  };

  // Targets
  const tFt = num(saved.apogeeFt ?? 800, 1), tMin = num(saved.timeMinS ?? 37, 0.5), tMax = num(saved.timeMaxS ?? 40, 0.5);
  const solve = el('input', { type: 'checkbox' }); solve.checked = saved.solve !== false;
  const flights = el('select', { class: 'ld-input' }, ...[8, 12, 20].map((n) => el('option', { value: n }, `${n} flights${n === 12 ? ' (default)' : n === 8 ? ' (faster)' : ' (tighter +/-)'}`)));
  flights.value = saved.flights || 12;

  const save = () => store.set('ld', { rocket: rocket.value, rocketLabel: rocket.selectedOptions[0] ? rocket.selectedOptions[0].textContent : '', massG: mass.value, motor, motorDia: dia, delayS: delay.value, site, here, windAvg: wAvg.value, windGust: wGust.value, windDir: wDir.value,
    tempC: temp.value, pressureMbar: press.value, rodAngleDeg: rod.value, apogeeFt: tFt.value, timeMinS: tMin.value, timeMaxS: tMax.value,
    solve: solve.checked, flights: flights.value, wx: wxStatus.textContent, useCal: useCal.checked, eggOn: eggOn.checked, eggG: egg.value, eggLimit: eggLimit.value, padding: padding.value });
  [rocket, mass, egg, eggOn, eggLimit, padding, useCal, delay, wAvg, wGust, wDir, temp, press, rod, tFt, tMin, tMax, solve, flights].forEach((i) => i.addEventListener('change', save));

  /** What the server needs to fly this rocket here. */
  const request = (path) => ({
    path, options: { ...(motor ? { motor: motor.spec } : {}), ...(delay.value !== '' ? { delayS: +delay.value } : {}) }, calibrated: useCal.checked, solveBallast: solve.checked, flights: +flights.value, rodAngleDeg: +rod.value || 0,
    massG: mass.value.trim() ? +mass.value : undefined, eggMassG: eggOn.checked ? +egg.value : undefined,
    eggLimitN: eggLimit.value.trim() ? +eggLimit.value : undefined, paddingMm: padding.value.trim() ? +padding.value : undefined,
    weather: { site: siteSpec(), windAvg: +wAvg.value || 0, windGust: +wGust.value || 0, windDir: +wDir.value || 0, tempC: +temp.value, pressureMbar: +press.value },
    targets: { apogeeFt: +tFt.value || 800, timeMinS: +tMin.value || 37, timeMaxS: +tMax.value || 40 },
  });

  // Run
  const out = el('div', { class: 'ld-out' });
  const prog = el('div', { class: 'ld-prog', style: { display: 'none' } }, el('i'), el('span', {}, ''));
  const go = el('button', { type: 'button', class: 'ld-go' }, 'Check this flight');
  let running = null;
  go.addEventListener('click', async () => {
    if (running !== null) { await api('/api/jobs/cancel', { body: { id: running } }); return; }
    if (!rocket.value) return D.message('Pick a rocket', 'Choose the .ork file of the rocket you are flying.', 'warn');
    save();
    const qkey = 'quick.' + [rocket.value, motor ? motor.spec : '', delay.value, useCal.checked ? 'cal' : 'raw'].join('|');
    const { weather, targets } = request('');
    const offline = (why) => {
      running = null; go.textContent = 'Check this flight'; prog.style.display = 'none';
      const model = store.get(qkey, null);
      out.innerHTML = '';
      if (!model) { out.append(el('div', { class: 'ld-card' }, el('div', { class: 'ld-title' }, 'No connection'), el('div', { class: 'ld-hint' }, why + ' Check this rocket once while online and this phone keeps a quick model of it for the field.'))); return; }
      out.append(quickCard(model, { weather, targets, massG: mass.value.trim() ? +mass.value : null, delays: motor && motor.delays, offline: why }));
      out.scrollIntoView({ behavior: 'smooth', block: 'start' });
    };
    let path = rocket.value;
    if (!navigator.onLine) return offline('This phone is offline.');
    if (path.startsWith('design:')) { try { path = (await api('/api/designs/' + path.slice(7), { quiet: true })).path; } catch { return offline('The server could not be reached.'); } }
    out.innerHTML = '';
    prog.style.display = ''; prog.lastChild.textContent = 'Starting...'; prog.firstChild.style.width = '0%';
    go.textContent = 'Cancel';
    const body = request(path);
    try {
      const j = await Jobs.start('/api/jobs/launchday', body, (u) => {
        if (u.state === 'queued') prog.lastChild.textContent = 'Waiting for a free core...';
        else if (u.total > 0) { const pct = 100 * u.processed / u.total; prog.firstChild.style.width = pct.toFixed(0) + '%'; prog.lastChild.textContent = `Flying it... ${pct.toFixed(0)}%`; }
      }, async (u) => {
        running = null; go.textContent = 'Check this flight'; prog.style.display = 'none';
        if (u.state === 'done' && u.result) {
          showResult(u.result);
          // A quick model of this rocket for instant what-ifs here, and for the field with no signal.
          try {
            const model = await api('/api/quick', { body: { path: body.path, options: body.options, calibrated: body.calibrated, env: { ...weather, rodAngleDeg: body.rodAngleDeg } }, quiet: true });
            const keys = store.get('quick.keys', []).filter((k) => k !== qkey); keys.push(qkey);
            while (keys.length > 6) { try { localStorage.removeItem('arcsim.' + keys.shift()); } catch { /* */ } }
            store.set('quick.keys', keys); store.set(qkey, model);
            out.append(quickCard(model, { weather, targets, massG: body.massG ?? null, delays: motor && motor.delays, ballastG: u.result.withBallast ? u.result.ballastSolvedG - u.result.ballastMatchedG : 0 }));
          } catch { /* the full answer is already on screen */ }
        } else if (u.state === 'stopped') out.append(el('div', { class: 'ld-card' }, 'Stopped.'));
      });
      running = j.id;
    } catch (e) { offline('The server could not be reached.'); }
  });

  const showResult = (r) => {
    const p = r.withBallast || r.asWeighed;
    const fx = (v, d = 1) => (v === null || v === undefined ? '-' : v.toFixed(d));
    const big = [];
    if (r.withBallast && r.hasBallast) {
      const d = r.ballastSolvedG - r.ballastMatchedG;
      const verb = Math.abs(d) < 0.5 ? 'Ballast is right' : d > 0 ? `Add ${d.toFixed(1)} g ballast` : `Remove ${(-d).toFixed(1)} g ballast`;
      big.push(el('div', { class: 'ld-big' }, verb), el('div', { class: 'ld-hint' }, `${r.ballastMatchedG.toFixed(1)} g now -> ${r.ballastSolvedG.toFixed(1)} g total${r.cannotReach ? ' (limit reached)' : ''}`));
    } else if (!r.hasBallast) big.push(el('div', { class: 'ld-big small' }, 'No ballast component in this rocket'));
    const stat = (label, val, sub) => el('div', { class: 'ld-stat' }, el('span', { class: 'ld-label' }, label), el('b', {}, val), sub ? el('span', { class: 'ld-hint' }, sub) : null);
    const grid = el('div', { class: 'ld-grid' },
      stat('ARC score', `${fx(p.score)} +/- ${fx(p.scoreSd)}`, `10-90%: ${fx(p.scoreP10)} to ${fx(p.scoreP90)}`),
      stat('Apogee', `${fx(p.apogeeFt, 0)} +/- ${fx(p.apogeeSdFt, 0)} ft`, `target ${r.targets.apogeeFt} ft`),
      stat('Flight time', `${fx(p.timeS)} +/- ${fx(p.timeSdS)} s`, `${(100 * (p.inWindow || 0)).toFixed(0)}% inside ${r.targets.timeMinS}-${r.targets.timeMaxS} s`),
      stat('Lands', p.driftM === null ? '-' : `${p.driftM.toFixed(0)} m ${p.driftBearing === null ? '' : compass(p.driftBearing)}`, p.driftM === null ? '' : `${(p.driftM / 0.3048).toFixed(0)} ft +/- ${(p.driftSdM / 0.3048).toFixed(0)}, bearing ${fx(p.driftBearing, 0)} deg`),
      stat('Off the rail', `${fx(p.railSpeed)} m/s`, `${p.railSpeed === null ? '' : (p.railSpeed / 0.3048).toFixed(0) + ' ft/s'}`),
      stat('Stability', `${fx(p.stability, 2)} cal`, 'at rail exit'));
    const card = el('div', { class: 'ld-card' }, el('div', { class: 'ld-title' }, `${r.rocket} at ${r.site}`),
      r.motor ? el('div', { class: 'ld-hint' }, 'Motor: ' + r.motor) : null,
      el('div', { class: 'ld-hint' }, r.calibration ? 'Calibrated from a flight log: ' + r.calibration : 'Flown as drawn (no flight-log calibration).'),
      r.eggs ? el('div', { class: 'ld-hint' }, `Eggs: ${r.eggs}`) : null,
      el('div', { class: 'ld-hint' }, r.windsAloft ? r.windsAloft : 'Winds above 10 m: power law (no winds-aloft forecast).'), ...big, grid, driftArrow(p.driftBearing, r.windDir));
    const checks = el('div', { class: 'ld-card' }, el('div', { class: 'ld-title' }, 'Go / no-go'),
      ...r.checks.map((c) => el('div', { class: 'ld-check ' + c.level }, el('i'), el('span', {}, c.text))));
    const a = r.asWeighed;
    const asIs = el('div', { class: 'ld-card' }, el('div', { class: 'ld-title' }, 'As weighed (no ballast change)'),
      el('div', { class: 'ld-hint' }, `ARC score ${fx(a.score)} +/- ${fx(a.scoreSd)}, apogee ${fx(a.apogeeFt, 0)} +/- ${fx(a.apogeeSdFt, 0)} ft, time ${fx(a.timeS)} +/- ${fx(a.timeSdS)} s`),
      el('div', { class: 'ld-hint' }, `Model mass ${r.modelMassG.toFixed(1)} g${r.measuredMassG ? `, weighed ${r.measuredMassG.toFixed(1)} g` : ''}. Wind ${r.windAvg.toFixed(1)} m/s (gust ${r.windGust.toFixed(1)}) from ${compass(r.windDir)}, ${r.tempC.toFixed(1)} C. ${r.flights} flights each; +/- is one sd over gust draws and +/-10% wind.`));
    const skip = new Set(['Rail exit', 'Stability', 'Landing', 'Deployment', 'Top speed', 'Launch guide']);
    const rules = r.safety ? el('div', { class: 'ld-card' }, el('div', { class: 'ld-title' }, 'Rules and structure'),
      ...r.safety.items.filter((c) => !skip.has(c.title)).map((c) => el('div', { class: 'ld-check ' + c.level }, el('i'), el('span', {}, el('b', {}, c.title + ': '), c.text)))) : null;
    // Save this prediction; once it flies, the real apogee and time go next to it in the scorecard below.
    const saveBtn = el('button', { type: 'button', class: 'ld-btn' }, 'Save to scorecard');
    saveBtn.addEventListener('click', async () => {
      const d = r.withBallast && r.hasBallast ? r.ballastSolvedG - r.ballastMatchedG : 0;
      try {
        await api('/api/scorecard/add', { body: { prediction: { rocket: r.rocket, motor: r.motor || '', site: r.site, apogeeFt: p.apogeeFt, apogeeSdFt: p.apogeeSdFt, timeS: p.timeS, timeSdS: p.timeSdS, score: p.score, targetFt: r.targets.apogeeFt,
          ballast: r.withBallast && r.hasBallast ? (Math.abs(d) < 0.5 ? 'as weighed' : `${d > 0 ? '+' : ''}${d.toFixed(1)} g`) : '',
          conditions: `${r.windAvg.toFixed(1)} m/s from ${compass(r.windDir)}, ${r.tempC.toFixed(1)} C` } } });
        saveBtn.textContent = 'Saved: enter the flight below after it lands'; saveBtn.disabled = true;
        drawScore();
      } catch (e) { /* api shows the error */ }
    });
    card.append(el('div', { class: 'buttonrow left' }, saveBtn));
    out.append(card, checks, ...(rules ? [rules] : []), asIs);
    out.scrollIntoView({ behavior: 'smooth', block: 'start' });
  };

  // Windy-day card: worked out once on the server, kept on this phone, then only looked up at the pad.
  const wcBox = el('div', { class: 'ld-out' }), wcMph = num('', 1, 'mph'), wcMake = el('button', { type: 'button', class: 'ld-btn' }, 'Work out the card'), wcNote = el('div', { class: 'ld-hint' });
  const drawCard = () => {
    const c = store.get('windcard', null);
    wcBox.innerHTML = '';
    if (!c) { wcNote.textContent = 'Not made yet. Do it with a connection (tonight, or in the car); after that it works with no signal.'; return; }
    wcMake.textContent = 'Work it out again';
    wcNote.textContent = `For ${c.rocket}, ${c.motor}, ${c.liftoffG.toFixed(0)} g ready to fly with ${c.nowG.toFixed(0)} g in "${c.ballast}". Made ${c.made.replace('T', ' ')} for ${c.tempC.toFixed(0)} C, gusts ${(2.5 * c.turbulencePct).toFixed(0)}% over the mean.`;
    if (wcMph.value.trim() === '') return;
    wcBox.append(windCardAt(c, +wcMph.value));
  };
  wcMph.addEventListener('input', drawCard);
  wcMake.addEventListener('click', async () => {
    if (!rocket.value) return D.message('Pick a rocket', 'Choose the .ork file of the rocket you are flying.', 'warn');
    save();
    const label = wcMake.textContent;
    wcMake.disabled = true; wcMake.textContent = 'Starting...';
    const back = (why) => { wcMake.disabled = false; wcMake.textContent = label; if (why) wcNote.textContent = why; };
    try {
      let path = rocket.value;
      if (path.startsWith('design:')) path = (await api('/api/designs/' + path.slice(7), { quiet: true })).path;
      await Jobs.start('/api/jobs/windcard', request(path), (u) => {
        wcMake.textContent = u.state === 'queued' ? 'Waiting for a free core...' : u.total > 0 ? `Flying it... ${(100 * u.processed / u.total).toFixed(0)}%` : 'Flying it...';
      }, (u) => {
        back();
        if (u.state !== 'done' || !u.result) { wcNote.textContent = 'The card was not finished.'; return; }
        store.set('windcard', u.result);
        if (wcMph.value.trim() === '') wcMph.value = mph(+wAvg.value || 0);
        drawCard();
      });
    } catch (e) { back('The server could not be reached.'); }
  });

  // Model scorecard: predictions against what flew, and the model's bias per rocket over the season.
  const scoreBox = el('div', {}, el('div', { class: 'ld-hint' }, 'Loading...'));
  const signed = (v, d, u) => (v === null || v === undefined ? '-' : `${v >= 0 ? '+' : ''}${v.toFixed(d)}${u}`);
  const drawScore = async () => {
    let sc;
    try { sc = await api('/api/scorecard', { quiet: true }); } catch { scoreBox.innerHTML = ''; scoreBox.append(el('div', { class: 'ld-hint' }, 'Scorecard needs the server.')); return; }
    scoreBox.innerHTML = '';
    if (!sc.entries.length) { scoreBox.append(el('div', { class: 'ld-hint' }, 'Nothing yet. After a check, press "Save to scorecard"; after the flight, enter what the altimeter read.')); return; }
    for (const k of sc.rockets) {
      scoreBox.append(el('div', { class: 'ld-stat' }, el('span', { class: 'ld-label' }, `${k.rocket}: ${k.flights} flight${k.flights === 1 ? '' : 's'} scored`),
        el('b', {}, `Apogee bias ${signed(k.apogeeBiasFt, 0, ' ft')} (${signed(k.apogeeBiasPct, 1, '%')}), time bias ${signed(k.timeBiasS, 1, ' s')}`),
        el('span', { class: 'ld-hint' }, `Miss spread: ${k.apogeeSpreadFt === null ? '-' : '+/- ' + k.apogeeSpreadFt.toFixed(0) + ' ft'}, ${k.timeSpreadS === null ? '-' : '+/- ' + k.timeSpreadS.toFixed(1) + ' s'}.`
          + (k.withinSdShare === null ? '' : ` ${(100 * k.withinSdShare).toFixed(0)}% of flights landed inside the predicted +/- (about 68% if the spread is honest).`)
          + (k.flights >= 3 && k.apogeeBiasPct !== null && Math.abs(k.apogeeBiasPct) > 5 ? ' A steady bias like this is worth a flight-log calibration.' : ''))));
    }
    const rows = sc.entries.map((e) => {
      const ap = num(e.actualApogeeFt ?? '', 1, 'ft'), tt = num(e.actualTimeS ?? '', 0.01, 's');
      ap.style.width = tt.style.width = '70px';
      const logIn = el('input', { type: 'file', accept: '.csv,.txt,.tsv,.pf2,.log', style: { display: 'none' } });
      const send = async (body) => { try { await api('/api/scorecard/actual', { body: { id: e.id, ...body } }); drawScore(); } catch { /* shown */ } };
      logIn.addEventListener('change', () => { const f = logIn.files[0]; if (!f) return; const rd = new FileReader(); rd.onload = () => send({ logName: f.name, logText: rd.result }); rd.readAsText(f); });
      const pred = `${e.apogeeFt === null ? '-' : e.apogeeFt.toFixed(0)} +/- ${e.apogeeSdFt === null ? '-' : e.apogeeSdFt.toFixed(0)} ft, ${e.timeS === null ? '-' : e.timeS.toFixed(1)} s`;
      const miss = e.apogeeErrFt !== undefined || e.timeErrS !== undefined ? `${signed(e.apogeeErrFt, 0, ' ft')} / ${signed(e.timeErrS, 1, ' s')}` : '-';
      return el('tr', {}, el('td', {}, e.when), el('td', {}, e.rocket + (e.motor ? ' · ' + e.motor : '') + (e.ballast ? ' · ballast ' + e.ballast : '')), el('td', {}, pred),
        el('td', {}, ap, ' ft ', tt, ' s'), el('td', {}, miss),
        el('td', {}, el('button', { type: 'button', class: 'ld-btn', onclick: () => send({ apogeeFt: ap.value, timeS: tt.value }) }, 'Save'),
          el('button', { type: 'button', class: 'ld-btn', title: 'Read apogee and flight time from an altimeter log', onclick: () => logIn.click() }, 'Log...'), logIn,
          el('button', { type: 'button', class: 'ld-btn', title: 'Delete this entry', onclick: async () => { await api('/api/scorecard/delete', { body: { id: e.id } }); drawScore(); } }, 'x')));
    });
    scoreBox.append(el('div', { style: { overflowX: 'auto' } }, el('table', { class: 'grid' },
      el('tr', {}, ...['When', 'Rocket', 'Predicted', 'Flew', 'Miss (flew - predicted)', ''].map((h) => el('th', {}, h))), ...rows)));
  };

  drawSites(); showWind(); showEgg(); loadRockets(); drawScore();
  const card = (title, ...kids) => el('div', { class: 'ld-card' }, el('div', { class: 'ld-title' }, title), ...kids);
  return el('div', { class: 'ld' },
    card('Rocket', field('Rocket file', rocket),
      field('Motor', motorBtn), motorPanel, field('Ejection delay', delay),
      field('Weighed mass (g)', mass, 'Ready to fly with this motor, eggs, wadding, everything. Leave blank to trust the file.'),
      field('Egg mass', el('div', {}, egg, el('label', { class: 'ld-checkrow' }, eggOn, ' Set the eggs: ', eggVal)), 'Weigh the eggs you are flying (ARC: 55-63 g each). Sets each egg mass in the file, so the CG and, with no weighed mass, the total follow.'),
      field('Egg survival', el('div', { class: 'ld-row' }, el('label', {}, 'Breaks at ', eggLimit, ' N'), el('label', {}, ' Padding crush ', padding, ' mm')),
        '49 N is the average that cracked eggs pressed between flat plates (a hard contact); padding that spreads the load lets an egg take far more, so use your own number if you have tested your mount. Padding crush: how far the foam under an egg can squash at landing.'), calRow),
    card('Conditions', siteBtns, clubSel, el('button', { type: 'button', class: 'ld-btn', onclick: pullWeather }, 'Pull weather here'), wxStatus,
      el('div', { class: 'ld-row' }, field('Wind (m/s)', wAvg), field('Gust (m/s)', wGust), field('From (deg)', wDir)), windLine,
      el('div', { class: 'ld-row' }, field('Temp (C)', temp), field('Pressure (mbar)', press), field('Rail tilt (deg)', rod))),
    card('Targets', el('div', { class: 'ld-row' }, field('Altitude (ft)', tFt), field('Time min (s)', tMin), field('Time max (s)', tMax)),
      el('label', { class: 'ld-checkrow' }, solve, ' Find the ballast for the altitude target'), field('Accuracy', flights)),
    go, prog, out,
    card('Windy-day card', field('Wind at the pad now (mph)', wcMph, 'Average over a minute or so, held up at arm\'s length.'), wcBox, wcMake, wcNote),
    card('Model scorecard', scoreBox));
}

/** The windy-day card read at one wind: numbers go straight between the two winds either side, the worse go/no-go of the two counts. */
function windCardAt(c, mph) {
  const rows = c.rows, rank = { go: 0, caution: 1, nogo: 2 };
  if (!(mph >= 0)) return el('div', { class: 'ld-hint' }, 'Type the wind in mph.');
  if (mph > rows[rows.length - 1].mph) return el('div', {}, el('div', { class: 'ld-big wc-nogo' }, 'No-go'), el('div', { class: 'ld-hint' }, `${mph} mph is over the NAR safety code's 20 mph limit. Wait for it to drop.`));
  let i = 1;
  while (i < rows.length - 1 && rows[i].mph < mph) i++;
  const a = rows[i - 1], b = rows[i], f = (mph - a.mph) / (b.mph - a.mph);
  const mix = (g) => { const x = g(a), y = g(b); return x === null || x === undefined || y === null || y === undefined ? null : x + f * (y - x); };
  const change = 5 * Math.round(mix((r) => r.changeG) / 5), nickels = Math.abs(change) / 5;
  const fx = (v, d = 0) => (v === null ? '-' : v.toFixed(d));
  const used = f <= 0 ? [a] : f >= 1 ? [b] : [a, b], worst = used.reduce((m, r) => (rank[r.level] >= rank[m.level] ? r : m));
  const stat = (label, val, sub) => el('div', { class: 'ld-stat' }, el('span', { class: 'ld-label' }, label), el('b', {}, val), sub ? el('span', { class: 'ld-hint' }, sub) : null);
  return el('div', { class: 'ld-out' },
    el('div', { class: 'ld-big wc-' + worst.level }, { go: 'Go', caution: 'Go, with care', nogo: 'No-go' }[worst.level]),
    el('div', { class: 'ld-big' }, change === 0 ? 'Leave the nose weight as it is' : `${change > 0 ? 'Add' : 'Take out'} ${Math.abs(change)} g (${nickels} nickel${nickels === 1 ? '' : 's'})`),
    el('div', { class: 'ld-hint' }, `${(c.nowG + change).toFixed(0)} g in the nose, ${(c.liftoffG + change).toFixed(0)} g ready to fly.`),
    el('div', { class: 'ld-grid' },
      stat('Height', `${fx(mix((r) => r.p.apogeeFt))} +/- ${fx(mix((r) => r.p.apogeeSdFt))} ft`),
      stat('Flight time', `${fx(mix((r) => r.p.timeS), 1)} +/- ${fx(mix((r) => r.p.timeSdS), 1)} s`, `${fx(100 * mix((r) => r.p.inWindow))}% inside the window`),
      stat('ARC score', fx(mix((r) => r.p.score)), change === 0 ? '' : `${fx(mix((r) => r.asIsScore))} if you change nothing`),
      stat('Drift', `${fx(mix((r) => r.p.driftM))} m`, 'downwind')),
    ...worst.why.map((w) => el('div', { class: 'ld-check ' + w.level }, el('i'),
      el('span', {}, w.text.startsWith('Gusts may') ? `Gusts may reach ${(mph * (1 + c.turbulencePct / 50)).toFixed(0)} mph; the NAR limit is 20 mph. Launch in a lull.` : w.text))),
    c.always && c.always.length ? el('details', { class: 'ld-hint' }, el('summary', {}, `${c.always.length} cautions about the rocket itself, in any wind`), ...c.always.map((w) => el('div', { class: 'ld-check info' }, el('i'), el('span', {}, w.text)))) : null);
}

/**
 * Launch Day's quick card: this phone flies the rocket itself (quick.js) from a model the server sent once, so ballast,
 * wind and delay answer instantly, and it still works at the field with no signal.
 */
function quickCard(model, o) {
  const FT = 0.3048, t = o.targets;
  const baseKg = o.massG ? o.massG / 1000 - model.launchMassKg : 0;
  const num = (v, step) => { const i = el('input', { type: 'number', inputmode: 'decimal', step: String(step), class: 'ld-input' }); i.value = v; return i; };
  const ballast = num(Math.round((o.ballastG || 0) * 10) / 10, 1), wind = num(o.weather.windAvg, 0.5), delaySel = el('select', { class: 'ld-input' });
  delaySel.append(el('option', { value: '' }, model.deployAtApogee ? 'At apogee (as in the file)' : `As in the file (${model.deployDelayS === null ? '-' : model.deployDelayS.toFixed(1) + ' s'})`));
  for (const d of o.delays || []) delaySel.append(el('option', { value: String(d) }, d + ' s'));
  const outBox = el('div', { class: 'ld-grid' });
  const stat = (label, val, sub) => el('div', { class: 'ld-stat' }, el('span', { class: 'ld-label' }, label), el('b', {}, val), sub ? el('span', { class: 'ld-hint' }, sub) : null);
  const opts = () => ({ windAvg: +wind.value || 0, windDir: o.weather.windDir, tempC: o.weather.tempC, pressureMbar: o.weather.pressureMbar,
    massDeltaKg: baseKg + (+ballast.value || 0) / 1000, ...(delaySel.value !== '' ? { delayS: +delaySel.value } : {}) });
  const score = (r) => Math.abs(r.apogeeM / FT - t.apogeeFt) + 4 * Math.max(0, t.timeMinS - r.timeS, r.timeS - t.timeMaxS);
  const run = () => {
    const t0 = performance.now(), r = Quick.fly(model, opts()), ms = performance.now() - t0;
    outBox.innerHTML = '';
    outBox.append(stat('ARC score', score(r).toFixed(1)), stat('Apogee', `${(r.apogeeM / FT).toFixed(0)} ft`, `target ${t.apogeeFt}`),
      stat('Flight time', `${r.timeS.toFixed(1)} s`, `${t.timeMinS}-${t.timeMaxS} s`), stat('Lands', r.driftM < 1 ? 'at the pad' : `${r.driftM.toFixed(0)} m ${compass(r.driftBearing)}`, `${r.landingSpeed.toFixed(1)} m/s`),
      stat('Off the rail', `${r.railSpeed.toFixed(1)} m/s`), stat('Chute opens', `${r.deploySpeed.toFixed(1)} m/s`, `${r.deployS.toFixed(1)} s`));
    note.textContent = `Flown on this ${o.offline ? 'phone (offline)' : 'device'} in ${ms.toFixed(0)} ms: one flight, no gusts. Within about 1.5% of OpenRocket on the ARC designs in calm to 6 m/s wind.`;
  };
  const solveB = el('button', { type: 'button', class: 'ld-btn' }, 'Ballast for the target');
  solveB.addEventListener('click', () => {
    const o2 = opts(); const dm = Quick.ballastFor(model, t.apogeeFt * FT, { ...o2, massDeltaKg: baseKg });
    if (dm === null) { note.textContent = 'The target is out of reach with -150 to +300 g of ballast.'; return; }
    ballast.value = (dm * 1000).toFixed(1); run();
  });
  [ballast, wind, delaySel].forEach((i) => i.addEventListener('input', run));
  const note = el('div', { class: 'ld-hint' }, '');
  const field = (label, input) => el('label', { class: 'ld-field' }, el('span', { class: 'ld-label' }, label), input);
  const card = el('div', { class: 'ld-card' }, el('div', { class: 'ld-title' }, o.offline ? `Offline estimate: ${o.offline}` : 'Try changes (instant)'),
    el('div', { class: 'ld-hint' }, `${model.motor || 'Motor as in the file'}${model.calibration ? ', calibrated (' + model.calibration + ')' : ''}. Ballast is the change from the rocket as weighed.`),
    el('div', { class: 'ld-row' }, field('Ballast change (g)', ballast), field('Wind (m/s)', wind), field('Delay', delaySel)), solveB, outBox, note);
  run();
  return card;
}

function compass(deg) {
  const n = ['N', 'NNE', 'NE', 'ENE', 'E', 'ESE', 'SE', 'SSE', 'S', 'SSW', 'SW', 'WSW', 'W', 'WNW', 'NW', 'NNW'];
  return n[Math.round((((deg % 360) + 360) % 360) / 22.5) % 16];
}

/** Small compass: where it lands (blue) and where the wind comes from (grey). */
function driftArrow(bearing, windFrom) {
  if (bearing === null || bearing === undefined) return el('span');
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', '-60 -60 120 120'); svg.setAttribute('class', 'ld-compass');
  const add = (tag, a) => { const e = document.createElementNS(ns, tag); for (const k in a) e.setAttribute(k, a[k]); svg.append(e); return e; };
  add('circle', { r: 50, fill: 'none', stroke: '#b8cfe5', 'stroke-width': 2 });
  for (const [t, x, y] of [['N', 0, -38], ['E', 40, 4], ['S', 0, 46], ['W', -40, 4]]) { const tx = add('text', { x, y, 'text-anchor': 'middle', 'font-size': 11, fill: '#7a8a99' }); tx.textContent = t; }
  const line = (deg, len, color, w) => { const r = deg * Math.PI / 180; add('line', { x1: 0, y1: 0, x2: (len * Math.sin(r)).toFixed(1), y2: (-len * Math.cos(r)).toFixed(1), stroke: color, 'stroke-width': w, 'stroke-linecap': 'round' }); };
  if (windFrom !== null && windFrom !== undefined) line(windFrom, 26, '#a0a0a0', 3);
  line(bearing, 32, '#1f5fa8', 5);
  add('circle', { r: 4, fill: '#333' });
  return el('div', { class: 'ld-compasswrap' }, svg, el('span', { class: 'ld-hint' }, 'Blue: where it lands. Grey: wind from.'));
}

/**
 * A phone, folds and the Surface Duo included, but not an iPad or other tablet: the browser says it's mobile
 * (Client Hints, or "iPhone" / "Android ... Mobile" in the user agent), or it's a touch screen whose short side is under
 * 600 px. iPads report a Mac user agent and a short side of 744 px or more, so they stay out.
 */
function isPhoneDevice() {
  const ua = navigator.userAgent || '';
  if (/iPad/.test(ua)) return false;
  if (navigator.userAgentData && navigator.userAgentData.mobile) return true;
  if (/iPhone|iPod/.test(ua) || (/Android/.test(ua) && /Mobile/.test(ua))) return true;
  return window.matchMedia('(pointer: coarse)').matches && Math.min(screen.width, screen.height) < 600;
}
/** Phones get Launch Day only, with no way out, unless it's the host (a browser on the Mac itself, or signed in on /admin). */
function phoneLocked() {
  const host = S.info && (S.info.admin || (S.info.host && !S.info.remote));
  return isPhoneDevice() && !host;
}
/** Phone mode: a phone or narrow screen (or #launchday) gets just Launch Day, full width, without the desktop window around it. */
function phoneMode() {
  if (phoneLocked()) return true;
  if (store.get('phone.off', false) && location.hash !== '#launchday') return false;
  return location.hash === '#launchday' || window.matchMedia('(max-width: 760px)').matches;
}
function phoneShell() {
  document.body.classList.add('phone');
  document.documentElement.classList.add('phone');
  // Locked phones have no way to the full app; the host (signed in on /admin) keeps the link.
  const full = phoneLocked() ? null : el('a', { href: '#', onclick: (e) => { e.preventDefault(); store.set('phone.off', true); location.hash = ''; location.reload(); } }, 'Full app');
  const who = S.info.user ? el('span', {}, S.info.user, ' · ', el('a', { href: '/logout' }, 'Sign out')) : null;
  document.body.append(el('div', { id: 'phone' }, el('div', { class: 'ph-bar' }, el('img', { src: '/icon.png', alt: '' }), el('b', {}, 'Launch Day'), el('span', { class: 'ph-sp' }), who, full), launchDayTab()));
  setInterval(Jobs.poll, 1000);
}

let MainTabs = null;
/** The Ask tab opens tabs by title; false when this page doesn't have it. */
function openMainTab(title) {
  const has = MainTabs.tabs.some((t) => t.tab.textContent === title);
  if (has) MainTabs.selectTitle(title);
  return has;
}

/** The Ask tab's spoken answers: one sentence after another, as they come from the server. */
const Speech = {
  queue: [], playing: null,
  add(data) { this.queue.push(data); if (!this.playing) this.next(); },
  next() {
    const data = this.queue.shift();
    if (!data) { this.playing = null; return; }
    const a = this.playing = new Audio('data:audio/mpeg;base64,' + data);
    const done = () => { if (this.playing === a) this.next(); };
    a.onended = done; a.onerror = done;
    a.play().catch(done);
  },
  stop() { this.queue = []; if (this.playing) this.playing.pause(); this.playing = null; },
};

async function init() {
  // Offline at the field: the last /api/info this browser saw, so Launch Day can still open.
  try { S.info = await api('/api/info', { quiet: true }); store.set('info.cache', S.info); }
  catch (e) { S.info = store.get('info.cache', null); if (!S.info) throw e; S.offline = true; }
  moveToDefaultRocket();
  if ('serviceWorker' in navigator && (location.protocol === 'https:' || ['localhost', '127.0.0.1'].includes(location.hostname))) navigator.serviceWorker.register('/sw.js').catch(() => {});
  if (S.offline && !phoneMode()) { phoneShell(); return; }
  if (phoneMode()) { phoneShell(); return; }
  await library();
  menuBar();
  statusBar();
  mainSplit();
  // The Full Factorial Sweep (multi-hour) is only in the Arc-Sim app, not on the website.
  MainTabs = W.tabs([
    ['Ask', remotePanel('ask')],
    ['Design Solver', engine2Tab()],
    ['Weather-Driven Design', engine3Tab()],
    ['Setup Finder', remotePanel('setup')],
    ['Geometry Exporter', geometryTab()],
    ['Rocket Builder', builderTab()],
    ['Component Library', libraryTab()],
    ['Data Viewer', dataViewerTab()],
    ['CFD', cfdTab()],
    ['Fin Lab', finLabTab()],
    ['Wind Tunnel', remotePanel('tunnel')],
    ['Structural Loads', remotePanel('loads')],
    ['Dynamic Stability', remotePanel('stability')],
    ['Atmosphere', remotePanel('atmosphere')],
    ['Flight Logs', flightLogTab()],
    ['Launch Day', launchDayTab()],
    ...(S.info.host ? [['Hosting', hostingTab()]] : []),
  ], { key: S.info.remote ? 'maintab2.remote' : 'maintab2', id: 'maintabs' });
  $('toppane').append(MainTabs);
  Log.start();
  setInterval(Jobs.poll, 1000);
  Jobs.poll();
  // The builder starts on the default rocket like the window, or on this page's last rocket if the server still has it.
  const last = store.get('builder.session', null);
  let r = null;
  if (last) { try { r = await api('/api/rockets/' + last, { quiet: true }); } catch { r = null; } }
  if (r) setRocket(r); else openRocket({ source: 'template' });
}
init();

// Ask once, on a click (browsers only allow it from a user gesture), so finished jobs can notify.
document.addEventListener('click', function askNotify() {
  document.removeEventListener('click', askNotify, true);
  try { if (typeof Notification !== 'undefined' && Notification.permission === 'default') Notification.requestPermission(); } catch { /* ignore */ }
}, true);
