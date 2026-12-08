'use strict';
// Arc-Sim browser mode. Talks to the local JSON API in com.arc.sim.web.WebServer.

const $ = (id) => document.getElementById(id);
const el = (tag, attrs = {}, ...kids) => {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (k === 'class') e.className = v;
    else if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
    else if (k === 'html') e.innerHTML = v;
    else if (v !== undefined && v !== null && v !== false) e.setAttribute(k, v === true ? '' : v);
  }
  for (const k of kids.flat()) if (k !== null && k !== undefined) e.append(k.nodeType ? k : document.createTextNode(String(k)));
  return e;
};
// Motors with several thrust curves show one row per curve; this tells them apart.
const curveLabel = (m) => `${m.samples ?? '?'} pts${m.certData ? ', cert data' : ''}`;
// Rounds but stays a number, so sortable table columns still sort numerically.
const rnd = (v, d) => (typeof v === 'number' && Number.isFinite(v)) ? +v.toFixed(d) : v;
const fmt = (v, d = 2) => (v === null || v === undefined || Number.isNaN(v)) ? '-' : (typeof v === 'number' ? v.toFixed(d) : String(v));
const store = {
  get: (k, d) => { try { const v = localStorage.getItem('arcsim.' + k); return v === null ? d : JSON.parse(v); } catch { return d; } },
  set: (k, v) => { try { localStorage.setItem('arcsim.' + k, JSON.stringify(v)); } catch { /* private mode */ } },
};

function toast(msg, err = false) {
  const t = el('div', { class: 'toast' + (err ? ' err' : '') }, msg);
  document.body.append(t);
  setTimeout(() => t.remove(), err ? 7000 : 3500);
}

async function api(path, opts = {}) {
  const o = { method: opts.method || (opts.body !== undefined ? 'POST' : 'GET'), headers: {} };
  if (opts.body !== undefined) {
    if (opts.raw) { o.body = opts.body; o.headers['Content-Type'] = 'application/octet-stream'; }
    else { o.body = JSON.stringify(opts.body); o.headers['Content-Type'] = 'application/json'; }
  }
  const r = await fetch(path, o);
  const type = r.headers.get('Content-Type') || '';
  if (!type.includes('json')) {
    if (!r.ok) throw new Error('HTTP ' + r.status);
    return r;
  }
  const j = await r.json();
  if (!r.ok) { toast(j.error || ('HTTP ' + r.status), true); throw new Error(j.error); }
  return j;
}
const q = (o) => Object.entries(o).filter(([, v]) => v !== '' && v !== null && v !== undefined)
  .map(([k, v]) => encodeURIComponent(k) + '=' + encodeURIComponent(v)).join('&');

function download(path) {
  const a = el('a', { href: path, download: '' });
  document.body.append(a); a.click(); a.remove();
}

// ------------------------------------------------------------------ dialog
function dialog(title, body, okText = 'OK') {
  return new Promise((resolve) => {
    const d = $('dlg');
    $('dlgTitle').textContent = title;
    const b = $('dlgBody'); b.innerHTML = ''; b.append(body);
    $('dlgOk').textContent = okText;
    d.onclose = () => resolve(d.returnValue === 'ok');
    d.showModal();
  });
}

// ------------------------------------------------------------------ state
const S = { rocket: null, sel: null, lib: null, info: null, files: [], lastSweep: null, lastWeatherKey: null };

// ------------------------------------------------------------------ tabs
document.querySelectorAll('#tabs button').forEach((b) => b.addEventListener('click', () => {
  document.querySelectorAll('#tabs button').forEach((x) => x.classList.toggle('active', x === b));
  document.querySelectorAll('.tab').forEach((t) => t.classList.toggle('active', t.id === 'tab-' + b.dataset.tab));
  store.set('tab', b.dataset.tab);
  if (b.dataset.tab === 'data') refreshFiles();
}));
document.querySelectorAll('#libTabs button').forEach((b) => b.addEventListener('click', () => {
  document.querySelectorAll('#libTabs button').forEach((x) => x.classList.toggle('active', x === b));
  document.querySelectorAll('.lib').forEach((t) => t.classList.toggle('active', t.id === 'lib-' + b.dataset.lib));
}));

// ------------------------------------------------------------------ units
const UNIT = { m: ['mm', 1000], kg: ['g', 1000], rad: ['deg', 180 / Math.PI] };
const toDisp = (v, u) => (UNIT[u] && typeof v === 'number') ? v * UNIT[u][1] : v;
const fromDisp = (v, u) => UNIT[u] ? v / UNIT[u][1] : v;

// ================================================================== rockets
async function openRocket(body) {
  const r = await api('/api/rockets', { body });
  setRocket(r);
  toast('Opened ' + r.name);
  refreshRocketPicker();
}

function setRocket(r) {
  S.rocket = r;
  store.set('lastRocket', r && r.file ? { source: 'file', path: r.file } : null);
  if (r && r.selected !== undefined) S.sel = r.selected;
  if (r && (!S.sel || !findNode(r.tree, S.sel))) S.sel = r.tree.id;
  renderBuilder();
  refreshRocketPicker();
}

function findNode(n, id) {
  if (!n) return null;
  if (n.id === id) return n;
  for (const c of n.children) { const f = findNode(c, id); if (f) return f; }
  return null;
}

async function refreshRocketPicker() {
  const list = await api('/api/rockets');
  const p = $('rocketPicker'); p.innerHTML = '';
  const sel = el('select', { onchange: async (e) => { if (e.target.value) setRocket(await api('/api/rockets/' + e.target.value)); } });
  sel.append(el('option', { value: '' }, list.length ? 'Open rockets...' : 'No rocket open'));
  for (const r of list) sel.append(el('option', { value: r.id, selected: S.rocket && r.id === S.rocket.id }, (r.dirty ? '* ' : '') + r.name + (r.file ? ' (' + r.file.split('/').pop() + ')' : '')));
  p.append(sel, el('button', { onclick: openDialog }, 'Open...'));
  if (S.rocket) p.append(el('button', { onclick: async () => { await api('/api/rockets/' + S.rocket.id, { method: 'DELETE' }); S.rocket = null; renderBuilder(); refreshRocketPicker(); } }, 'Close'));
}

async function openDialog() {
  const [designs, files] = await Promise.all([api('/api/designs'), api('/api/files?' + q({ dir: '.' }))]);
  const orks = files.filter((f) => f.name.toLowerCase().endsWith('.ork'));
  let choice = null;
  const body = el('div', { class: 'form' },
    el('h4', {}, 'ARC designs (bundled)'),
    el('div', {}, designs.map((d) => el('div', {}, el('label', {}, el('input', { type: 'radio', name: 'src', onchange: () => { choice = { source: 'design', id: d.id }; } }), el('b', {}, d.id + ' '), d.title, el('span', { class: 'muted' }, ' ' + d.motors))))),
    el('h4', {}, 'Templates'),
    el('label', {}, el('input', { type: 'radio', name: 'src', onchange: () => { choice = { source: 'template', material: 'basic' }; } }), 'ARC V2 CAD template, PLA Basic'),
    el('label', {}, el('input', { type: 'radio', name: 'src', onchange: () => { choice = { source: 'template', material: 'aero' }; } }), 'ARC V2 CAD template, PLA Aero'),
    el('label', {}, el('input', { type: 'radio', name: 'src', onchange: () => { choice = { source: 'new' }; } }), 'Blank rocket'),
    el('h4', {}, 'Files in the Arc-Sim folder'),
    (() => { const s = el('select', { onchange: (e) => { choice = { source: 'file', path: e.target.value }; } }, el('option', { value: '' }, 'Pick an .ork...')); orks.forEach((f) => s.append(el('option', { value: f.path }, f.path))); return s; })(),
    el('h4', {}, 'Upload from this computer'),
    el('input', { type: 'file', accept: '.ork', onchange: async (e) => { const f = e.target.files[0]; if (!f) return; const up = await api('/api/files/upload?' + q({ name: f.name }), { body: await f.arrayBuffer(), raw: true }); choice = { source: 'file', path: up.path }; toast('Uploaded to ' + up.path); } }));
  if (await dialog('Open a rocket', body, 'Open') && choice) await openRocket(choice);
}

function renderBuilder() {
  const r = S.rocket;
  ['btnSave', 'btnSaveAs', 'btnDownload', 'btnUndo', 'btnRedo', 'btnAdd', 'btnRemove', 'btnUp', 'btnDown', 'btnApplyOptions', 'btnExportStl', 'btnExportObj']
    .forEach((id) => { $(id).disabled = !r; });
  if (!r) { $('tree').innerHTML = ''; $('props').innerHTML = ''; $('profile').innerHTML = ''; $('stability').textContent = 'Open a rocket to start.'; return; }
  $('btnUndo').disabled = !r.canUndo; $('btnUndo').title = r.undoLabel || '';
  $('btnRedo').disabled = !r.canRedo;
  const st = r.stability;
  const stab = $('stability');
  stab.className = 'stability ' + (st.ok ? st.rating : '');
  stab.textContent = st.ok
    ? `${r.name}${r.dirty ? ' (unsaved)' : ''}: mass ${fmt(st.massKg * 1000, 1)} g, CG ${fmt(st.cgM * 1000, 1)} mm, CP ${fmt(st.cpM * 1000, 1)} mm (Mach 0.3), stability ${fmt(st.calibers)} cal (${st.rating.toLowerCase()})`
    : r.name + ': ' + st.error;
  const cs = $('configSelect'); cs.innerHTML = '';
  for (const c of r.configs) cs.append(el('option', { value: c.id, selected: c.active }, c.name));
  $('tree').innerHTML = '';
  $('tree').append(treeNode(r.tree));
  drawProfile(r.geometry, st);
  loadProps();
}

function treeNode(n) {
  const li = el('li', {}, el('span', { class: 'node' + (n.id === S.sel ? ' sel' : ''), onclick: () => { S.sel = n.id; renderBuilder(); } },
    n.name, el('span', { class: 't' }, n.type + (n.massOverridden ? ' (mass override)' : ''))));
  if (n.children.length) li.append(el('ul', {}, n.children.map(treeNode)));
  return n === S.rocket.tree ? el('ul', {}, li) : li;
}

async function loadProps() {
  const r = S.rocket; if (!r || !S.sel) return;
  const node = findNode(r.tree, S.sel);
  $('propsTitle').textContent = node ? node.name + ' (' + node.type + ')' : 'Properties';
  const d = await api(`/api/rockets/${r.id}/components/${S.sel}`);
  const box = $('props'); box.innerHTML = '';
  const grid = el('div', { class: 'propgrid' });
  const pending = {};
  for (const p of d.props) {
    let input;
    const u = UNIT[p.unit] ? UNIT[p.unit][0] : p.unit;
    if (p.kind === 'bool') input = el('input', { type: 'checkbox', checked: !!p.value, onchange: (e) => { pending[p.key] = e.target.checked; } });
    else if (p.kind === 'enum') { input = el('select', { onchange: (e) => { pending[p.key] = e.target.value; } }); p.choices.forEach((c) => input.append(el('option', { selected: c === p.value }, c))); }
    else if (p.kind === 'material') input = materialSelect(p, (m) => { pending[p.key] = m; });
    else if (p.kind === 'text') input = el('input', { value: p.value ?? '', size: 30, onchange: (e) => { pending[p.key] = e.target.value; } });
    else input = el('input', { type: 'number', step: 'any', value: p.value === null ? '' : +toDisp(p.value, p.unit).toFixed(6), onchange: (e) => { pending[p.key] = fromDisp(parseFloat(e.target.value), p.unit); } });
    grid.append(el('label', {}, p.label), el('span', {}, input, el('span', { class: 'unit' }, u || '')));
  }
  box.append(grid, el('div', { class: 'toolbar' }, el('button', { class: 'primary', onclick: async () => {
    if (!Object.keys(pending).length) return;
    setRocket(await api(`/api/rockets/${r.id}/components/${S.sel}`, { body: { props: pending } }));
  } }, 'Apply changes')));
  // library shortcuts for this component
  const f = d.facts; const lib = await library();
  const extras = el('div', { class: 'form' });
  if (f.printThicknessM) extras.append(libRow('3D print profile', lib.printProfiles, (x) => x.id, (x) => x.name, 'Apply to this part', (id) => ({ action: 'print', body: { profile: id } }), `wall ${fmt(f.printThicknessM * 1000)} mm; clears any mass override`));
  if (node && node.className === 'Parachute') extras.append(libRow('Parachute from catalog', lib.parachutes, (x) => x.id, (x) => x.label + (x.massKg ? ` ${fmt(x.massKg * 1000, 1)} g` : ''), 'Apply', (id) => ({ action: 'parachute', body: { id } })));
  if (node && node.className === 'ShockCord') extras.append(libRow('Shock cord from catalog', lib.cords, (x) => x.id, (x) => `${x.name} (${fmt(x.gramsPerMetre)} g/m)`, 'Apply', (id) => ({ action: 'cord', body: { id } })));
  if (node && ['BodyTube', 'InnerTube'].includes(node.className)) {
    const cur = f.motor ? `${f.motor.manufacturer} ${f.motor.designation}-${fmt(f.motor.delayS, 1)}` : 'none';
    const delay = el('input', { type: 'number', step: 'any', placeholder: 'delay s', style: 'width:6em' });
    extras.append(el('label', {}, 'Motor (', cur, ')', el('button', { onclick: async () => {
      const m = await pickMotor(); if (!m) return;
      setRocket(await api(`/api/rockets/${r.id}/components/${S.sel}/motor`, { body: { motor: m.key, delayS: delay.value === '' ? null : parseFloat(delay.value) } }));
    } }, 'Pick motor...'), delay, el('button', { onclick: async () => setRocket(await api(`/api/rockets/${r.id}/components/${S.sel}/motor`, { body: { motor: '' } })) }, 'Clear')));
  }
  if (f.componentMassKg !== undefined) extras.append(el('div', { class: 'muted' }, `Component mass: ${fmt(f.componentMassKg * 1000, 1)} g`));
  box.append(extras);
}

function libRow(label, items, idOf, nameOf, btn, req, hint) {
  const s = el('select'); items.forEach((x) => s.append(el('option', { value: idOf(x) }, nameOf(x))));
  return el('label', {}, label, s, el('button', { onclick: async () => {
    const { action, body } = req(s.value);
    setRocket(await api(`/api/rockets/${S.rocket.id}/components/${S.sel}/${action}`, { body }));
  } }, btn), hint ? el('span', { class: 'muted' }, hint) : null);
}

function materialSelect(p, onPick) {
  const s = el('select');
  const list = (S.lib && S.lib.materials[p.materialType]) || [];
  const cur = p.value ? p.value.name : '';
  let found = false;
  for (const m of list) { const o = el('option', { value: m.name, selected: m.name === cur }, `${m.name} (${+m.density.toPrecision(4)} ${m.unit})`); if (m.name === cur) found = true; s.append(o); }
  if (!found && p.value) s.prepend(el('option', { value: cur, selected: true }, `${cur} (${+p.value.density.toPrecision(4)}) [in file]`));
  s.onchange = () => { const m = list.find((x) => x.name === s.value) || p.value; onPick({ name: m.name, density: m.density }); };
  return s;
}

async function library(force = false) {
  if (!S.lib || force) S.lib = await api('/api/library');
  return S.lib;
}

$('btnOpen').onclick = openDialog;
$('btnSave').onclick = async () => {
  if (!S.rocket.file) return $('btnSaveAs').onclick();
  const r = await api(`/api/rockets/${S.rocket.id}/save`, { body: {} }); toast('Saved ' + r.path); setRocket(await api('/api/rockets/' + S.rocket.id));
};
$('btnSaveAs').onclick = async () => {
  const inp = el('input', { size: 50, value: S.rocket.file || ('OpenRocket/Rocket Builder/' + S.rocket.name.replace(/[^A-Za-z0-9._-]+/g, '_') + '.ork') });
  if (!await dialog('Save as (path inside the Arc-Sim folder)', inp, 'Save')) return;
  const r = await api(`/api/rockets/${S.rocket.id}/save`, { body: { path: inp.value } }); toast('Saved ' + r.path); setRocket(await api('/api/rockets/' + S.rocket.id));
};
$('btnDownload').onclick = () => download(`/api/rockets/${S.rocket.id}/download`);
$('btnUndo').onclick = async () => setRocket(await api(`/api/rockets/${S.rocket.id}/undo`, { body: {} }));
$('btnRedo').onclick = async () => setRocket(await api(`/api/rockets/${S.rocket.id}/redo`, { body: {} }));
$('btnRemove').onclick = async () => { if (confirm('Remove the selected component?')) setRocket(await api(`/api/rockets/${S.rocket.id}/components/${S.sel}/remove`, { body: {} })); };
$('btnUp').onclick = async () => setRocket(await api(`/api/rockets/${S.rocket.id}/components/${S.sel}/move`, { body: { dir: 'up' } }));
$('btnDown').onclick = async () => setRocket(await api(`/api/rockets/${S.rocket.id}/components/${S.sel}/move`, { body: { dir: 'down' } }));
$('btnAdd').onclick = async () => {
  const node = findNode(S.rocket.tree, S.sel);
  if (!node.addable.length) return toast(node.type + " can't hold other components; select its parent.", true);
  const s = el('select'); node.addable.forEach((a) => s.append(el('option', { value: a.id }, a.label)));
  if (await dialog('Add to ' + node.name, s, 'Add')) setRocket(await api(`/api/rockets/${S.rocket.id}/components/${S.sel}/add`, { body: { type: s.value } }));
};
$('btnApplyOptions').onclick = async () => {
  const box = el('div', { class: 'form' }); await optionsForm(box, 'apply');
  if (!await dialog('Apply library options to this rocket (undoable)', box, 'Apply')) return;
  const r = await api(`/api/rockets/${S.rocket.id}/apply`, { body: readOptions('apply') });
  setRocket(r); toast(r.report.join(' | ') || 'Nothing to change');
};
$('btnExportStl').onclick = () => download(`/api/rockets/${S.rocket.id}/export?format=stl`);
$('btnExportObj').onclick = () => download(`/api/rockets/${S.rocket.id}/export?format=obj`);
$('btnExportParts').onclick = () => download(`/api/rockets/${S.rocket.id}/export?format=parts`);
$('configSelect').onchange = async (e) => setRocket(await api(`/api/rockets/${S.rocket.id}/config`, { body: { id: e.target.value } }));

// ------------------------------------------------------------------ profile drawing
function drawProfile(g, st) {
  const svg = $('profile'); svg.innerHTML = '';
  if (!g || !g.length) return;
  const W = 1000, H = 200, pad = 20;
  let maxR = g.maxRadius;
  for (const f of g.fins) maxR = Math.max(maxR, f.parentRadius + f.height);
  const sx = (W - 2 * pad) / g.length, sy = (H / 2 - 10) / maxR, s = Math.min(sx, sy);
  const X = (x) => pad + x * s, Y = (r) => H / 2 - r * s;
  const ns = 'http://www.w3.org/2000/svg';
  const add = (tag, a) => { const e = document.createElementNS(ns, tag); for (const [k, v] of Object.entries(a)) e.setAttribute(k, v); svg.append(e); return e; };
  add('line', { x1: X(0), y1: H / 2, x2: X(g.length), y2: H / 2, stroke: '#3c3c48', 'stroke-dasharray': '4 4' });
  for (const b of g.bodies) {
    const pr = b.profile && b.profile.length ? b.profile : [b.fore, b.aft];
    const n = pr.length; const top = []; const bot = [];
    pr.forEach((r, i) => { const x = b.x + b.length * i / (n - 1); top.push(`${X(x)},${Y(r)}`); bot.unshift(`${X(x)},${Y(-r)}`); });
    add('polygon', { points: top.concat(bot).join(' '), fill: '#2a2a36', stroke: '#c8c8d4', 'stroke-width': 1.2 });
  }
  for (const f of g.fins) {
    for (const sgn of [1, -1]) {
      const r0 = f.parentRadius * sgn, r1 = (f.parentRadius + f.height) * sgn;
      add('polygon', { points: `${X(f.x)},${Y(r0)} ${X(f.x + f.sweep)},${Y(r1)} ${X(f.x + f.sweep + f.tip)},${Y(r1)} ${X(f.x + f.root)},${Y(r0)}`, fill: '#2b3d63', stroke: '#7aa2ff' });
    }
  }
  for (const a of g.appendages) add('rect', { x: X(a.x - a.length / 2), y: Y(a.parentRadius + a.height), width: Math.max(2, a.length * s), height: Math.max(2, a.height * s), fill: '#666' });
  for (const m of g.masses) {
    const c = add('circle', { cx: X(m.x), cy: H / 2, r: 3 + Math.min(6, Math.sqrt(m.massKg * 1000) / 2), fill: '#ffb36b', opacity: 0.8 });
    const t = document.createElementNS(ns, 'title'); t.textContent = `${m.label}: ${fmt(m.massKg * 1000, 1)} g`; c.append(t);
  }
  if (st && st.ok) {
    add('circle', { cx: X(st.cgM), cy: H / 2, r: 7, fill: 'none', stroke: '#4fc37a', 'stroke-width': 2.5 });
    add('line', { x1: X(st.cpM) - 7, y1: H / 2 - 7, x2: X(st.cpM) + 7, y2: H / 2 + 7, stroke: '#ff6b6b', 'stroke-width': 2.5 });
    add('line', { x1: X(st.cpM) - 7, y1: H / 2 + 7, x2: X(st.cpM) + 7, y2: H / 2 - 7, stroke: '#ff6b6b', 'stroke-width': 2.5 });
  }
  const tx = add('text', { x: W - pad, y: H - 6, fill: '#9a9aa8', 'text-anchor': 'end', 'font-size': 12 });
  tx.textContent = `${fmt(g.length * 1000, 1)} mm long, max dia ${fmt(g.maxRadius * 2000, 1)} mm`;
}

// ================================================================== motor picker
async function pickMotor(initial = '') {
  const qIn = el('input', { value: initial, placeholder: 'search' });
  const cls = el('select', {}, el('option', { value: '' }, 'any class'), ...CLASSES.map((c) => el('option', {}, c)));
  const dia = el('select', {}, el('option', { value: '' }, 'any dia'), ...['13', '18', '24', '29', '38', '54', '75', '98'].map((c) => el('option', {}, c)));
  const table = el('table'); let picked = null;
  const run = async () => {
    const r = await api('/api/motors?' + q({ q: qIn.value, class: cls.value, dia: dia.value, limit: 300 }));
    table.innerHTML = '';
    table.append(el('tr', {}, ['Maker', 'Designation', 'Class', 'Dia', 'Ns', 'Avg N', 'Burn s', 'Mass g', 'Delays', 'Curve'].map((h) => el('th', {}, h))));
    for (const m of r.motors) {
      const tr = el('tr', { onclick: () => { picked = m; table.querySelectorAll('tr').forEach((x) => x.classList.remove('sel')); tr.classList.add('sel'); } },
        el('td', {}, m.manufacturerShort), el('td', {}, m.designation), el('td', {}, m.impulseClass), el('td', { class: 'num' }, fmt(m.diameterMm, 0)),
        el('td', { class: 'num' }, fmt(m.totalImpulseNs, 1)), el('td', { class: 'num' }, fmt(m.avgThrustN, 1)), el('td', { class: 'num' }, fmt(m.burnTimeS)),
        el('td', { class: 'num' }, fmt(m.launchMassG, 1)), el('td', {}, (m.delays || []).join(',')), el('td', { title: m.description || '' }, curveLabel(m)));
      table.append(tr);
    }
  };
  [qIn, cls, dia].forEach((x) => x.addEventListener('change', run));
  const body = el('div', {}, el('div', { class: 'form row' }, qIn, cls, dia, el('button', { type: 'button', onclick: run }, 'Search')), el('div', { class: 'tablewrap', style: 'max-height:420px;min-width:760px' }, table));
  run();
  return (await dialog('Pick a motor', body, 'Use motor')) ? picked : null;
}
const CLASSES = ['1/8A', '1/4A', '1/2A', 'A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'I', 'J', 'K', 'L', 'M', 'N', 'O'];

// ================================================================== reusable forms
async function optionsForm(box, prefix) {
  const lib = await library();
  const saved = store.get('opts.' + prefix, {});
  box.innerHTML = '';
  const sel = (key, items, idOf, nameOf) => {
    const s = el('select', { 'data-opt': key }, el('option', { value: '' }, '(as in the .ork)'));
    items.forEach((x) => s.append(el('option', { value: idOf(x), selected: saved[key] === idOf(x) }, nameOf(x))));
    return s;
  };
  const motor = el('input', { 'data-opt': 'motor', value: saved.motor || '', placeholder: 'e.g. F42T or AeroTech|F42T', size: 22 });
  const delay = el('input', { 'data-opt': 'delayS', type: 'number', step: 'any', value: saved.delayS ?? '', style: 'width:5em' });
  box.append(
    el('label', {}, 'Motor', motor, el('button', { type: 'button', onclick: async () => { const m = await pickMotor(motor.value); if (m) { motor.value = m.manufacturerShort + '|' + m.designation; if (delay.value === '' && m.delays && m.delays.length) delay.value = m.delays[0]; save(); } } }, 'Pick...'), 'delay (s)', delay),
    el('label', {}, 'Payload', sel('payload', lib.payloads, (x) => x.id, (x) => `${x.name} (${fmt(x.totalMassKg * 1000, 0)} g)`)),
    el('label', {}, 'Parachute', sel('parachute', lib.parachutes, (x) => x.id, (x) => x.label + (x.massKg ? `, ${fmt(x.massKg * 1000, 1)} g` : '') + (x.cd ? `, Cd ${x.cd}` : ''))),
    el('label', {}, 'Shock cord', sel('cord', lib.cords, (x) => x.id, (x) => `${x.name} (${fmt(x.gramsPerMetre)} g/m)`), 'length (m)',
      el('input', { 'data-opt': 'cordLengthM', type: 'number', step: 'any', value: saved.cordLengthM ?? '', style: 'width:5em' })),
    el('label', {}, 'Ballast (g)', el('input', { 'data-opt': 'ballastG', type: 'number', step: 'any', value: saved.ballastG ?? '' })),
    el('label', {}, 'Print profile', sel('printProfile', lib.printProfiles, (x) => x.id, (x) => x.name),
      el('label', {}, el('input', { 'data-opt': 'printReplacesOverrides', type: 'checkbox', checked: !!saved.printReplacesOverrides }), 'replace mass overrides')));
  const save = () => store.set('opts.' + prefix, readOptions(prefix, box));
  box.dataset.prefix = prefix;
  box.querySelectorAll('[data-opt]').forEach((x) => x.addEventListener('change', save));
}

function readOptions(prefix, box) {
  box = box || document.querySelector(`[data-prefix="${prefix}"]`);
  const o = {};
  if (!box) return o;
  box.querySelectorAll('[data-opt]').forEach((x) => {
    const k = x.dataset.opt;
    if (x.type === 'checkbox') o[k] = x.checked;
    else if (x.value !== '') o[k] = x.type === 'number' ? parseFloat(x.value) : x.value;
  });
  return o;
}

function fieldsForm(box, prefix, fields) {
  const saved = store.get('form.' + prefix, {});
  box.innerHTML = '';
  const grid = el('div', { class: 'grid' });
  for (const [key, label, def, type] of fields) {
    let input;
    if (Array.isArray(type)) { input = el('select', { 'data-f': key }); type.forEach(([v, t]) => input.append(el('option', { value: v, selected: String(saved[key] ?? def) === String(v) }, t))); }
    else input = el('input', { 'data-f': key, type: type || 'number', step: 'any', value: saved[key] ?? def });
    input.addEventListener('change', () => store.set('form.' + prefix, readFields(box)));
    grid.append(el('label', {}, label), input);
  }
  box.append(grid);
}
function readFields(box) {
  const o = {};
  box.querySelectorAll('[data-f]').forEach((x) => { o[x.dataset.f] = x.type === 'number' ? parseFloat(x.value) : x.value; });
  return o;
}

function siteOptions() {
  return (S.info ? S.info.sites : []).map((s) => [s.id, s.label]).concat([['CUSTOM', 'Custom (lat/lon below)']]);
}
function siteFrom(v) {
  if (v.site !== 'CUSTOM') return v.site;
  return { id: 'CUSTOM', label: 'Custom site', lat: v.lat, lon: v.lon, altM: v.altM };
}

function rocketSourceForm(box, prefix) {
  const saved = store.get('src.' + prefix, { kind: 'open' });
  box.innerHTML = '';
  const kind = el('select', { 'data-src': 'kind' }, el('option', { value: 'open', selected: saved.kind === 'open' }, 'The rocket open in the builder'),
    el('option', { value: 'path', selected: saved.kind === 'path' }, 'A file in the Arc-Sim folder'));
  const path = el('select', { 'data-src': 'path' });
  const fill = async () => {
    const files = (await api('/api/files?' + q({ dir: '.' }))).filter((f) => f.name.toLowerCase().endsWith('.ork'));
    path.innerHTML = ''; files.forEach((f) => path.append(el('option', { value: f.path, selected: f.path === saved.path }, f.path)));
  };
  fill();
  const save = () => store.set('src.' + prefix, { kind: kind.value, path: path.value });
  kind.onchange = save; path.onchange = save;
  box.append(el('label', {}, 'Rocket', kind), el('label', {}, 'File', path, el('button', { type: 'button', onclick: fill }, 'Refresh')));
  box.dataset.src = prefix;
}
function readSource(prefix) {
  const box = document.querySelector(`[data-src="${prefix}"]`);
  const kind = box.querySelector('[data-src=kind]').value;
  if (kind === 'open') {
    if (!S.rocket) { toast('Open a rocket in the builder first, or pick a file.', true); throw new Error('no rocket'); }
    return { rocket: S.rocket.id };
  }
  return { path: box.querySelector('[data-src=path]').value };
}

// ================================================================== flight
const ENV_FIELDS = (p) => [
  ['site', 'Launch site', 'MDRA_SOD_FARM', siteOptions()],
  ['lat', 'Custom latitude', 39.0, 'number'], ['lon', 'Custom longitude', -76.1, 'number'], ['altM', 'Custom altitude (m)', 0, 'number'],
  ['windAvg', 'Wind average (m/s)', 0], ['windStdDev', 'Wind std dev (m/s)', 0], ['turbulencePct', 'Turbulence (%)', 0],
  ['windDir', 'Wind direction (deg)', 0], ['tempC', 'Temperature (C)', 15], ['pressureMbar', 'Pressure (mbar)', 1013.25],
  ...(p === 'flight' ? [['rodAngle', 'Rod angle (deg)', 10], ['seed', 'Gust seed', 1]] : [])];

let lastFlight = null;
$('btnFly').onclick = async () => {
  if (!S.rocket) return toast('Open a rocket first.', true);
  const v = readFields($('flightEnv'));
  const env = { ...v, site: siteFrom(v) };
  const r = await api(`/api/rockets/${S.rocket.id}/simulate`, { body: { env, seed: v.seed, options: readOptions('flight') } });
  lastFlight = r;
  const kv = $('flightResult'); kv.innerHTML = '';
  const rows = [['Apogee', `${fmt(r.apogeeM, 1)} m (${fmt(r.apogeeFt, 1)} ft)`], ['Flight time', fmt(r.flightTimeS, 2) + ' s'],
    ['Time to apogee', fmt(r.timeToApogeeS, 2) + ' s'], ['Max velocity', fmt(r.maxVelocityMs, 1) + ' m/s'], ['Max acceleration', fmt(r.maxAccelerationMs2, 1) + ' m/s²'],
    ['Rail exit velocity', fmt(r.railExitVelocityMs, 1) + ' m/s'], ['Deployment velocity', fmt(r.deploymentVelocityMs, 1) + ' m/s'],
    ['Ground hit velocity', fmt(r.groundHitVelocityMs, 1) + ' m/s'], ['Optimum delay', fmt(r.optimumDelayS, 2) + ' s'], ['Min stability (ascent)', fmt(r.minStabilityCal) + ' cal']];
  if (!r.ok) rows.unshift(['Error', r.error]);
  if (r.optionsApplied && r.optionsApplied.length) rows.push(['Options', r.optionsApplied.join('; ')]);
  rows.forEach(([k, v2]) => kv.append(el('b', {}, k), el('span', {}, v2)));
  drawFlight();
};
document.querySelectorAll('.chart-legend input').forEach((c) => c.addEventListener('change', drawFlight));
const COLORS = { altitude: '#ff7a3d', velocity: '#7aa2ff', acceleration: '#4fc37a', thrust: '#e6b450', stability: '#d88cff', mass: '#aaa' };
function drawFlight() {
  if (!lastFlight || !lastFlight.series) return;
  const keys = [...document.querySelectorAll('.chart-legend input:checked')].map((c) => c.dataset.series);
  lineChart($('flightChart'), lastFlight.series.t, keys.map((k) => ({ name: k, data: lastFlight.series[k], color: COLORS[k] })), 't (s)');
}

function lineChart(cv, xs, series, xLabel) {
  const g = cv.getContext('2d'); const W = cv.width, H = cv.height, L = 56, R = 14, T = 14, B = 34;
  g.clearRect(0, 0, W, H); g.font = '12px system-ui'; g.fillStyle = '#9a9aa8'; g.strokeStyle = '#3c3c48';
  g.strokeRect(L, T, W - L - R, H - T - B);
  if (!xs || !xs.length || !series.length) return;
  const x0 = Math.min(...xs), x1 = Math.max(...xs) || 1;
  const X = (x) => L + (x - x0) / (x1 - x0 || 1) * (W - L - R);
  for (let i = 0; i <= 5; i++) { const xv = x0 + (x1 - x0) * i / 5; g.fillText(fmt(xv, 1), X(xv) - 10, H - B + 16); }
  g.fillText(xLabel, W - R - 40, H - 6);
  series.forEach((s, si) => {
    const vals = s.data.filter((v) => v !== null && !Number.isNaN(v));
    if (!vals.length) return;
    let lo = Math.min(0, ...vals), hi = Math.max(...vals); if (hi === lo) hi = lo + 1;
    const Y = (v) => T + (1 - (v - lo) / (hi - lo)) * (H - T - B);
    g.strokeStyle = s.color || '#fff'; g.lineWidth = 2; g.beginPath(); let started = false;
    s.data.forEach((v, i) => { if (v === null || Number.isNaN(v)) return; const px = X(xs[i]), py = Y(v); if (!started) { g.moveTo(px, py); started = true; } else g.lineTo(px, py); });
    g.stroke();
    g.fillStyle = s.color || '#fff';
    g.fillText(`${s.name}: ${fmt(lo, 1)} to ${fmt(hi, 1)}`, L + 8, T + 16 + si * 15);
    if (si === 0) { for (let i = 0; i <= 4; i++) { const v = lo + (hi - lo) * i / 4; g.fillText(fmt(v, 0), 4, Y(v) + 4); } }
  });
}

// ================================================================== jobs
let jobFrom = -1; let polling = false;
async function pollJob(force) {
  if (polling && !force) return;
  polling = true;
  try {
    const s = await api('/api/jobs/status?' + q({ from: -1 }));
    const running = s.state === 'running';
    $('jobName').textContent = s.name ? `${s.name}: ${s.state}` : 'Idle';
    $('jobProgress').value = s.total > 0 ? Math.round(100 * s.processed / s.total) : (running ? 0 : 0);
    $('jobEta').textContent = (s.total > 0 ? `${s.processed} / ${s.total}` : '') + (s.eta ? ` ETA ${s.eta}` : '') + (s.elapsedSeconds ? ` (${fmt(s.elapsedSeconds, 0)} s)` : '');
    $('btnCancel').disabled = !running;
    document.querySelectorAll('.tab.active .jobview').forEach((v) => {
      v.innerHTML = '';
      v.append(el('div', { class: 'kv' }, el('b', {}, 'Job'), el('span', {}, s.name || '-'), el('b', {}, 'State'), el('span', {}, s.state),
        s.error ? el('b', {}, 'Error') : null, s.error ? el('span', {}, s.error) : null));
      if (s.result) v.append(resultView(s.result));
      v.append(el('pre', {}, s.log.slice(-20000)));
    });
    if (s.result && s.result.output) S.lastSweep = s.result.output;
    if (s.result && s.result.runKey) S.lastWeatherKey = s.result.runKey;
    if (running) setTimeout(() => { polling = false; pollJob(); }, 1000); else polling = false;
  } catch (e) { polling = false; }
}
function resultView(r) {
  const box = el('div', { class: 'kv' });
  const walk = (o, prefix = '') => {
    for (const [k, v] of Object.entries(o)) {
      if (v === null || v === undefined) continue;
      if (typeof v === 'object' && !Array.isArray(v)) { walk(v, prefix + k + '.'); continue; }
      let val = Array.isArray(v) ? (v.length && typeof v[0] === 'object' ? v.map((x) => JSON.stringify(x)).join('\n') : v.join(', ')) : (typeof v === 'number' ? fmt(v, 3) : String(v));
      const isFile = typeof v === 'string' && /\.(parquet|csv|xlsx|pdf|stl|obj|ork)$/i.test(v);
      box.append(el('b', {}, prefix + k), isFile ? el('a', { href: '/api/files/download?' + q({ path: v }), class: 'dl' }, v) : el('span', { style: 'white-space:pre-wrap' }, val));
    }
  };
  walk(r);
  return box;
}
$('btnCancel').onclick = () => api('/api/jobs/cancel', { body: {} }).then(() => pollJob(true));
$('btnToggleLog').onclick = async () => {
  const p = $('log'); p.classList.toggle('hidden');
  if (!p.classList.contains('hidden')) { const r = await api('/api/log?' + q({ from: Math.max(0, (await api('/api/log?from=0')).end - 60000) })); p.textContent = r.log; p.scrollTop = p.scrollHeight; }
};
async function startJob(path, body) { await api(path, { body }); toast('Started'); pollJob(true); }

// ================================================================== engine 1
const AXES = [['windAvg', 'Wind avg (m/s)', 0, 22], ['windStdDev', 'Wind std dev (m/s)', 0, 6], ['turbulencePct', 'Turbulence (%)', 0, 60],
  ['windDir', 'Wind direction (deg)', 0, 350], ['temp', 'Temperature (C)', -10, 40], ['pressure', 'Pressure (mbar)', 970, 1030], ['rodAngle', 'Rod angle (deg)', 0, 6]];
const PRESETS = [[5, 1, 3, 1, 5, 3, 3], [45, 1, 7, 1, 11, 7, 3], [90, 1, 13, 1, 21, 13, 5]];
function axesForm() {
  const saved = store.get('sweep.axes', null); const box = $('sweepAxes'); box.innerHTML = '';
  const grid = el('div', { class: 'grid' });
  AXES.forEach(([k, label, lo, hi], i) => {
    const s = saved && saved[k] ? saved[k] : { min: lo, max: hi, count: PRESETS[1][i] };
    grid.append(el('label', {}, label), el('span', { 'data-axis': k }, el('input', { type: 'number', step: 'any', value: s.min, 'data-a': 'min' }), ' to ',
      el('input', { type: 'number', step: 'any', value: s.max, 'data-a': 'max' }), ' at ', el('input', { type: 'number', value: s.count, 'data-a': 'count', style: 'width:5em' }), ' steps'));
  });
  box.append(grid);
  box.querySelectorAll('input').forEach((x) => x.addEventListener('change', () => store.set('sweep.axes', readAxes())));
}
function readAxes() {
  const o = {};
  document.querySelectorAll('[data-axis]').forEach((sp) => { o[sp.dataset.axis] = {}; sp.querySelectorAll('input').forEach((x) => { o[sp.dataset.axis][x.dataset.a] = parseFloat(x.value); }); });
  return o;
}
$('sweepPreset').onchange = (e) => {
  const p = PRESETS[+e.target.value];
  AXES.forEach(([k, , lo, hi], i) => { const sp = document.querySelector(`[data-axis="${k}"]`); sp.querySelector('[data-a=min]').value = lo; sp.querySelector('[data-a=max]').value = hi; sp.querySelector('[data-a=count]').value = p[i]; });
  store.set('sweep.axes', readAxes());
};
function sitesForm() {
  const saved = store.get('sweep.sites', ['MDRA_SOD_FARM', 'SPAAR_LANCASTER']);
  const box = $('sweepSites'); box.innerHTML = '';
  (S.info ? S.info.sites : []).forEach((s) => box.append(el('label', {}, el('input', { type: 'checkbox', 'data-site': s.id, checked: saved.includes(s.id), onchange: () => store.set('sweep.sites', [...box.querySelectorAll('[data-site]:checked')].map((x) => x.dataset.site)) }), s.label)));
}
function sweepBody(previewOnly) {
  return { ...readSource('sweep'), options: readOptions('sweep'), axes: readAxes(), sites: [...document.querySelectorAll('[data-site]:checked')].map((x) => x.dataset.site),
    targets: readFields($('sweepTargets')), force: $('sweepForce').checked, resume: parseFloat($('sweepResume').value) || 0, previewOnly };
}
$('btnSweepPreview').onclick = async () => { const r = await api('/api/jobs/sweep', { body: sweepBody(true) }); toast(`${r.totalCombos.toLocaleString()} combinations on ${r.threads} threads (cap ${r.maxCombosSafety.toLocaleString()})`); };
$('btnSweep').onclick = () => startJob('/api/jobs/sweep', sweepBody(false));
$('btnSweepReport').onclick = () => { if (!S.lastSweep) return toast('Run a sweep first (or open its parquet in the Data Viewer).', true); startJob('/api/jobs/report', { kind: 'sweep', path: S.lastSweep }); };

// ================================================================== engine 2
const BOUNDS = [['maxBallastKg', 'Max ballast (kg)', 5], ['maxFinHeightM', 'Max fin height (m)', 0.5], ['maxHoleRadiusIn', 'Max spill-hole radius (in)', 3.5], ['maxPasses', 'Max solver passes', 1000]];
const TARGETS = [['apogeeM', 'Target apogee (m)', 243.84], ['timeMinS', 'Flight time min (s)', 37.5], ['timeMaxS', 'Flight time max (s)', 39.5]];
$('btnDesign').onclick = () => {
  const env = readFields($('designEnv'));
  startJob('/api/jobs/design', { ...readSource('design'), options: readOptions('design'), env: { ...env, site: siteFrom(env) }, targets: readFields($('designTargets')), bounds: readFields($('designBounds')) });
};

// ================================================================== engine 3
const WX = [['site', 'Launch site', 'MDRA_SOD_FARM', null], ['lat', 'Custom latitude', 39.0], ['lon', 'Custom longitude', -76.1], ['altM', 'Custom altitude (m)', 0],
  ['windAvg', 'Wind average (m/s)', 3], ['windGust', 'Wind gust (m/s)', 5], ['windStdDev', 'Wind std dev (m/s)', 1], ['turbulencePct', 'Turbulence (%)', 10],
  ['windDir', 'Wind direction (deg)', 270], ['tempC', 'Temperature (C)', 10], ['pressureMbar', 'Pressure (mbar)', 1013]];
async function fetchWeather(forecast) {
  const v = readFields($('weatherVals'));
  const site = S.info.sites.find((s) => s.id === v.site) || { lat: v.lat, lon: v.lon };
  const w = await api('/api/weather?' + q({ lat: site.lat, lon: site.lon, date: forecast ? $('wxDate').value : '', hour: $('wxHour').value }));
  const set = (k, val) => { const x = $('weatherVals').querySelector(`[data-f="${k}"]`); if (x) x.value = +(+val).toFixed(2); };
  set('windAvg', w.windAvg); set('windGust', w.windGust); set('windDir', w.windDir); set('tempC', w.tempC); set('pressureMbar', w.pressureMbar); set('windStdDev', w.windStdDevEstimate);
  store.set('form.weather', readFields($('weatherVals')));
  toast(`${w.location}: ${w.condition}, fetched ${w.fetched}`);
}
$('btnFetchWeather').onclick = () => fetchWeather(false);
$('btnFetchForecast').onclick = () => fetchWeather(true);
$('btnWeather').onclick = () => {
  const w = readFields($('weatherVals'));
  const t = readFields($('weatherTargets'));
  startJob('/api/jobs/weather', { ...readSource('weather'), options: readOptions('weather'), weather: { ...w, site: siteFrom(w) },
    targets: t, bounds: readFields($('weatherBounds')), localSweepSamples: t.localSweepSamples });
};
$('btnWeatherReport').onclick = () => { if (!S.lastWeatherKey) return toast('Run a weather design first.', true); startJob('/api/jobs/report', { kind: 'weather', runKey: S.lastWeatherKey }); };

// ================================================================== library
function tableFill(t, cols, rows, onClick) {
  t.innerHTML = '';
  let sortCol = -1, asc = true;
  const head = el('tr', {}, cols.map((c, i) => el('th', { onclick: () => { asc = sortCol === i ? !asc : true; sortCol = i; body(); } }, c)));
  const body = () => {
    t.querySelectorAll('tr.row').forEach((r) => r.remove());
    const rs = rows.slice();
    if (sortCol >= 0) rs.sort((a, b) => { const x = a.cells[sortCol], y = b.cells[sortCol]; const c = (typeof x === 'number' && typeof y === 'number') ? x - y : String(x).localeCompare(String(y)); return asc ? c : -c; });
    for (const r of rs) {
      const tr = el('tr', { class: 'row', onclick: () => { t.querySelectorAll('tr').forEach((x) => x.classList.remove('sel')); tr.classList.add('sel'); if (onClick) onClick(r.item); } },
        r.cells.map((c) => el('td', { class: typeof c === 'number' ? 'num' : '' }, c && c.nodeType ? c : (typeof c === 'number' ? +c.toPrecision(6) : (c ?? '')))));
      t.append(tr);
    }
  };
  t.append(head); body();
}

async function motorSearch() {
  const r = await api('/api/motors?' + q({ q: $('mq').value, class: $('mclass').value, dia: $('mdia').value, current: $('mcurrent').checked ? 1 : 0, limit: 2000 }));
  $('motorCount').textContent = `${r.motors.length} shown of ${r.total} motors`;
  tableFill($('motorTable'), ['Maker', 'Designation', 'Class', 'Dia mm', 'Len mm', 'Impulse Ns', 'Avg N', 'Max N', 'Burn s', 'Mass g', 'Delays', 'In prod.', 'Curve'],
    r.motors.map((m) => ({ item: m, cells: [m.manufacturerShort, m.designation, m.impulseClass, rnd(m.diameterMm, 1), rnd(m.lengthMm, 1), rnd(m.totalImpulseNs, 2), rnd(m.avgThrustN, 1), rnd(m.maxThrustN, 1), rnd(m.burnTimeS, 2), rnd(m.launchMassG, 1), (m.delays || []).join(','), m.available ? 'yes' : 'no', curveLabel(m)] })),
    async (m) => {
      const c = await api('/api/motors/curve?' + q({ key: m.key }));
      lineChart($('motorCurve'), c.curve.map((p) => p[0]), [{ name: 'thrust N', data: c.curve.map((p) => p[1]), color: '#ff7a3d' }], 't (s)');
      const kv = $('motorInfo'); kv.innerHTML = '';
      [['Motor', `${c.manufacturer} ${c.designation}`], ['Total impulse', fmt(c.totalImpulseNs, 2) + ' Ns'], ['Average / max thrust', `${fmt(c.avgThrustN, 1)} / ${fmt(c.maxThrustN, 1)} N`],
        ['Burn', fmt(c.burnTimeS, 2) + ' s'], ['Launch / burnout mass', `${fmt(c.launchMassG, 1)} / ${fmt(c.burnoutMassG, 1)} g`], ['Curve', curveLabel(c)],
        ['Source', c.description || 'no description in the file'], ['Key', c.key]]
        .forEach(([k, v]) => kv.append(el('b', {}, k), el('span', {}, v)));
    });
}
$('btnMotorSearch').onclick = motorSearch;
['mq', 'mclass', 'mdia', 'mcurrent'].forEach((id) => $(id).addEventListener('change', motorSearch));
CLASSES.forEach((c) => $('mclass').append(el('option', {}, c)));
$('motorFile').onchange = async (e) => {
  let n = 0;
  for (const f of e.target.files) { const r = await api('/api/motors/import?' + q({ name: f.name }), { body: await f.arrayBuffer(), raw: true }); n += r.imported.length; }
  toast(n + ' motor(s) imported and saved in the motors folder'); motorSearch();
};
$('btnMotorSync').onclick = () => { if (confirm('Download every ThrustCurve.org motor missing from the local database into the motors folder?')) startJob('/api/jobs/motorsync', { certCurves: $('mcert').checked }); };

async function renderLibrary() {
  const lib = await library(true);
  tableFill($('filamentTable'), ['Filament', 'Density g/cm³', 'Foam factor', 'Printed solid g/cm³', 'Source', ''], lib.filaments.map((f) => ({ item: f, cells: [f.name, f.densityGcm3, f.foamFactor, f.densityGcm3 * f.foamFactor, f.source,
    f.builtIn ? '' : el('button', { onclick: async () => { await api('/api/library/filaments/' + f.id, { method: 'DELETE' }); renderLibrary(); } }, 'Remove')] })));
  tableFill($('profileTable'), ['Profile', 'Walls', 'Line mm', 'Infill', 'Skin/face mm', 'Calibration', 'Default', ''], lib.printProfiles.map((p) => ({ item: p, cells: [p.name, p.walls, p.lineWidthMm, Math.round(p.infill * 100) + '%', p.skinMm, p.calibration,
    p.id === lib.defaultPrintProfile ? 'yes' : el('button', { onclick: async () => { await api('/api/library/defaultPrintProfile', { body: { id: p.id } }); renderLibrary(); } }, 'Make default'),
    el('button', { onclick: async () => { await api('/api/library/printProfiles/' + p.id, { method: 'DELETE' }); renderLibrary(); } }, 'Remove')] })));
  // calculator
  const calc = $('printCalc');
  if (!calc.dataset.ready) {
    calc.dataset.ready = 1;
    const fs = el('select', { id: 'pcFil' }); lib.filaments.forEach((f) => fs.append(el('option', { value: f.id }, f.name)));
    calc.append(el('label', {}, 'Filament', fs), el('label', {}, 'Walls', el('input', { id: 'pcWalls', type: 'number', value: 2 })),
      el('label', {}, 'Line width (mm)', el('input', { id: 'pcLine', type: 'number', step: 0.01, value: 0.42 })), el('label', {}, 'Infill (%)', el('input', { id: 'pcInfill', type: 'number', value: 15 })),
      el('label', {}, 'Calibration', el('input', { id: 'pcCal', type: 'number', step: 0.005, value: 1 })), el('label', {}, 'Part thickness (mm)', el('input', { id: 'pcT', type: 'number', step: 0.05, value: 2.66 })));
    calc.querySelectorAll('input,select').forEach((x) => x.addEventListener('input', runCalc));
  } else {
    const fs = $('pcFil'); const cur = fs.value; fs.innerHTML = ''; lib.filaments.forEach((f) => fs.append(el('option', { value: f.id, selected: f.id === cur }, f.name)));
  }
  runCalc();
  renderMaterials();
  tableFill($('chuteTable'), ['Parachute', 'Dia in', 'Cd', 'Mass g', 'Canopy', 'Lines', 'Spill in', 'Source', ''], lib.parachutes.map((p) => ({ item: p, cells: [p.label, p.diameterIn, p.cd ?? 'auto (0.8)', p.massKg ? p.massKg * 1000 : 'computed', p.canopyMaterial, p.lineCount, p.spillHoleDiameterM / 0.0254, p.source,
    p.builtIn ? '' : el('button', { onclick: async () => { await api('/api/library/parachutes/' + p.id, { method: 'DELETE' }); renderLibrary(); } }, 'Remove')] })));
  renderCords();
  tableFill($('payloadTable'), ['Payload preset', 'Items', 'Total g', 'Description', ''], lib.payloads.map((p) => ({ item: p, cells: [p.name, p.items.map((i) => `${i.name} ${fmt(i.massKg * 1000, 0)} g`).join(', '), p.totalMassKg * 1000, p.description,
    p.builtIn ? '' : el('button', { onclick: async () => { await api('/api/library/payloads/' + p.id, { method: 'DELETE' }); renderLibrary(); } }, 'Remove')] })));
  const designs = await api('/api/designs');
  tableFill($('designTable'), ['Design', 'Title', 'Date', 'Motors', 'Mass model', 'Layout', 'Notes', ''], designs.map((d) => ({ item: d, cells: [d.id, d.title, d.date, d.motors, d.massModel, d.layout, d.summary,
    el('button', { onclick: async () => { await openRocket({ source: 'design', id: d.id }); document.querySelector('#tabs [data-tab=builder]').click(); } }, 'Open in builder')] })));
}
async function runCalc() {
  const r = await api('/api/library/print-calc?' + q({ filament: $('pcFil').value, walls: $('pcWalls').value, line: $('pcLine').value, infill: $('pcInfill').value, calibration: $('pcCal').value, thicknessMm: $('pcT').value }));
  const kv = $('printCalcOut'); kv.innerHTML = '';
  [['Skin per face', fmt(r.skinMm, 3) + ' mm'], ['Solid fraction', fmt(r.solidFraction, 3)], ['Density for OpenRocket', `${fmt(r.densityKgM3, 0)} kg/m³ (${fmt(r.densityKgM3 / 1000, 3)} g/cm³)`]]
    .forEach(([k, v]) => kv.append(el('b', {}, k), el('span', {}, v)));
}
$('btnSaveProfile').onclick = async () => {
  await api('/api/library/printProfiles', { body: { filament: $('pcFil').value, walls: +$('pcWalls').value, lineWidthMm: +$('pcLine').value, infill: $('pcInfill').value / 100, calibration: +$('pcCal').value } });
  toast('Profile saved'); renderLibrary();
};
$('btnCalibrate').onclick = async () => {
  $('pcCal').value = 1;
  const r = await api('/api/library/print-calc?' + q({ filament: $('pcFil').value, walls: $('pcWalls').value, line: $('pcLine').value, infill: $('pcInfill').value, calibration: 1, thicknessMm: $('calT').value }));
  const predicted = +$('calVol').value * r.densityKgM3 / 1000;
  $('pcCal').value = (+$('calMass').value / predicted).toFixed(4); runCalc();
  toast(`Predicted ${fmt(predicted, 1)} g, weighed ${$('calMass').value} g: calibration ${$('pcCal').value}`);
};
$('btnAddFilament').onclick = async () => { await api('/api/library/filaments', { body: { name: $('filName').value, densityGcm3: +$('filDensity').value, foamFactor: +$('filFoam').value } }); toast('Filament added'); renderLibrary(); };
function renderMaterials() {
  const f = $('matFilter').value.toLowerCase(); const rows = [];
  for (const [type, list] of Object.entries(S.lib.materials)) for (const m of list) if (!f || m.name.toLowerCase().includes(f)) rows.push({ item: m, cells: [type, m.name, m.density, m.unit, m.source,
    m.custom ? el('button', { onclick: async () => { await api('/api/library/materials/' + encodeURIComponent(m.name) + '?type=' + type, { method: 'DELETE' }); renderLibrary(); } }, 'Remove') : ''] });
  tableFill($('materialTable'), ['Type', 'Name', 'Density', 'Unit', 'Source', ''], rows);
}
$('matFilter').oninput = renderMaterials;
$('btnAddMaterial').onclick = async () => { await api('/api/library/materials', { body: { type: $('matType').value, name: $('matName').value, density: +$('matDensity').value } }); toast('Material added'); renderLibrary(); };
$('btnAddChute').onclick = async () => {
  const cd = $('chCd').value, mass = $('chMass').value;
  await api('/api/library/parachutes', { body: { brand: $('chBrand').value, name: $('chName').value, diameterM: $('chDia').value * 0.0254, cd: cd === '' ? null : +cd, massKg: mass === '' ? null : mass / 1000, spillHoleDiameterM: $('chSpill').value * 0.0254 } });
  toast('Parachute added'); renderLibrary();
};
function renderCords() {
  const f = $('cordFilter').value.toLowerCase();
  tableFill($('cordTable'), ['Shock cord', 'g/m', 'Rated lb', 'Source', ''], S.lib.cords.filter((c) => !f || c.name.toLowerCase().includes(f)).map((c) => ({ item: c, cells: [c.name, c.gramsPerMetre, c.ratedLb ?? '', c.source,
    c.builtIn ? '' : el('button', { onclick: async () => { await api('/api/library/cords/' + c.id, { method: 'DELETE' }); renderLibrary(); } }, 'Remove')] })));
}
$('cordFilter').oninput = renderCords;
$('btnAddCord').onclick = async () => { await api('/api/library/cords', { body: { name: $('cordName').value, linearDensityKgM: $('cordMass').value / 1000 / $('cordLen').value } }); toast('Shock cord added'); renderLibrary(); };
$('btnAddPayload').onclick = async () => {
  const items = $('plItems').value.split(',').map((s) => s.split('=')).filter((kv) => kv.length === 2).map(([n, g]) => ({ name: n.trim(), massKg: parseFloat(g) / 1000, lengthM: 0.045, radiusM: 0.0225 }));
  await api('/api/library/payloads', { body: { name: $('plName').value, description: 'User defined', items } }); toast('Payload preset added'); renderLibrary();
};

// ================================================================== data viewer
async function refreshFiles() {
  S.files = await api('/api/files?' + q({ dir: '.' }));
  const box = $('fileList'); box.innerHTML = '';
  for (const f of S.files) {
    const viewable = /\.(parquet|csv|xlsx)$/i.test(f.name);
    box.append(el('div', { onclick: () => viewable ? loadData(f.path) : null, title: f.path },
      el('span', {}, f.path), el('a', { class: 'dl', href: '/api/files/download?' + q({ path: f.path }), onclick: (e) => e.stopPropagation() }, 'download')));
  }
}
$('btnRefreshFiles').onclick = refreshFiles;
$('uploadFile').onchange = async (e) => { const f = e.target.files[0]; if (!f) return; const r = await api('/api/files/upload?' + q({ name: f.name, folder: 'OpenRocket/Uploads' }), { body: await f.arrayBuffer(), raw: true }); toast('Uploaded ' + r.path); refreshFiles(); };
let DATA = null; let DATA_PATH = null;
async function loadData(path, sheet) {
  DATA_PATH = path;
  DATA = await api('/api/data?' + q({ path, cap: $('dataCap').value, sheet }));
  $('dataTitle').textContent = path;
  $('sheetWrap').style.display = DATA.sheets ? '' : 'none';
  if (DATA.sheets) { const s = $('dataSheet'); s.innerHTML = ''; DATA.sheets.forEach((n) => s.append(el('option', { selected: n === DATA.sheet }, n))); }
  ['plotX', 'plotY'].forEach((id, i) => { const s = $(id); s.innerHTML = ''; DATA.columns.forEach((c, j) => s.append(el('option', { value: j, selected: j === i }, c))); });
  renderData();
}
$('dataSheet').onchange = (e) => loadData(DATA_PATH, e.target.value);
function renderData() {
  if (!DATA) return;
  const f = $('dataFilter').value.toLowerCase();
  const rows = DATA.rows.filter((r) => !f || r.some((c) => String(c).toLowerCase().includes(f)));
  $('dataInfo').textContent = `Showing ${rows.length.toLocaleString()} of ${DATA.total.toLocaleString()} rows`;
  tableFill($('dataTable'), DATA.columns, rows.slice(0, 5000).map((r) => ({ item: r, cells: r.map((c) => (typeof c === 'string' && c !== '' && !Number.isNaN(+c)) ? +c : c) })));
}
$('dataFilter').oninput = renderData;
$('btnPlot').onclick = () => {
  if (!DATA) return;
  const xi = +$('plotX').value, yi = +$('plotY').value;
  const pts = DATA.rows.map((r) => [+r[xi], +r[yi]]).filter(([x, y]) => !Number.isNaN(x) && !Number.isNaN(y)).sort((a, b) => a[0] - b[0]);
  const cv = $('dataChart'); cv.style.display = '';
  lineChart(cv, pts.map((p) => p[0]), [{ name: DATA.columns[yi], data: pts.map((p) => p[1]), color: '#ff7a3d' }], DATA.columns[xi]);
};

// ================================================================== settings
$('btnSaveCfg').onclick = async () => {
  const body = { meshUsesCad: $('cfgCad').checked };
  if ($('cfgKey').value) body.weatherApiKey = $('cfgKey').value;
  if ($('cfgPw').value) body.accessPassword = $('cfgPw').value;
  await api('/api/config', { body }); $('cfgPw').value = ''; toast('Saved'); init();
};

// ================================================================== init
async function init() {
  S.info = await api('/api/info');
  $('version').textContent = 'v' + S.info.version + ' browser mode';
  $('cfgCad').checked = S.info.meshUsesCad;
  const ib = $('infoBox'); ib.innerHTML = '';
  [['App folder', S.info.appDir], ['Library file', S.info.libraryFile], ['Motors', `${S.info.motorCount} (folder ${S.info.motorFolder})`],
    ['Weather key', S.info.weatherKeySet ? 'set' : 'not set'], ['Access password', S.info.passwordSet ? 'set' : 'not set'],
    ['Public address', S.info.publicUrl || 'off'], ['Local motor files', (S.info.localMotors || []).join('; ') || 'none']]
    .forEach(([k, v]) => ib.append(el('b', {}, k), el('span', {}, v)));
  await library(true);
  fieldsForm($('flightEnv'), 'flight', ENV_FIELDS('flight'));
  await optionsForm($('flightOptions'), 'flight');
  rocketSourceForm($('sweepRocket'), 'sweep'); await optionsForm($('sweepOptions'), 'sweep'); axesForm(); sitesForm();
  fieldsForm($('sweepTargets'), 'sweepTargets', [['apogeeM', 'Target apogee (m)', 243.84], ['apogeeTolM', 'Apogee tolerance (m)', 0.25], ['timeS', 'Target time (s)', 38.5], ['timeTolS', 'Time tolerance (s)', 1.0]]);
  rocketSourceForm($('designRocket'), 'design'); await optionsForm($('designOptions'), 'design');
  fieldsForm($('designTargets'), 'designTargets', TARGETS); fieldsForm($('designEnv'), 'designEnv', ENV_FIELDS('design')); fieldsForm($('designBounds'), 'designBounds', BOUNDS);
  rocketSourceForm($('weatherRocket'), 'weather'); await optionsForm($('weatherOptions'), 'weather');
  fieldsForm($('weatherVals'), 'weather', WX.map((f) => f[0] === 'site' ? ['site', 'Launch site', 'MDRA_SOD_FARM', siteOptions()] : f));
  fieldsForm($('weatherTargets'), 'weatherTargets', [...TARGETS, ['localSweepSamples', 'Local sweep samples', 1000]]); fieldsForm($('weatherBounds'), 'weatherBounds', BOUNDS);
  renderLibrary(); motorSearch(); refreshRocketPicker(); pollJob(true);
  const tab = store.get('tab', 'builder'); const b = document.querySelector(`#tabs [data-tab="${tab}"]`); if (b) b.click();
  if (!S.rocket) {
    const last = store.get('lastRocket', null);
    const list = await api('/api/rockets');
    if (list.length) setRocket(await api('/api/rockets/' + list[0].id));
    else if (last) openRocket(last).catch(() => {});
    else renderBuilder();
  }
}
init();
