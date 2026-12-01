const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const html = fs.readFileSync(path.join(__dirname, '..', 'app', 'src', 'main', 'assets', 'dashboard.html'), 'utf8');
assert(html.includes('id="port-conflict-modal"'), 'port conflict modal markup missing');
assert(html.includes('id="port-card"'), 'gateway policy port card missing');
assert(html.includes('id="gateway-port-input"'), 'port policy input missing');
assert(html.includes("if (visible('port-conflict-modal')) { closePortConflictModal(true); return true; }"), 'back button must close port conflict modal');

const start = html.indexOf('// ============ 网关电源开关 ============');
const end = html.indexOf('// ================= 用量与治理 =================');
assert(start > 0 && end > start, 'gateway toggle block not found');
const code = html.slice(start, end);

function makeNode(id) {
  return {
    id,
    value: '',
    textContent: '',
    innerText: '',
    hidden: false,
    disabled: false,
    dataset: {},
    style: { display: 'none' },
    classList: {
      set: new Set(),
      add(c) { this.set.add(c); },
      remove(c) { this.set.delete(c); },
      contains(c) { return this.set.has(c); }
    },
    attrs: {},
    setAttribute(k, v) { this.attrs[k] = v; },
    getAttribute(k) { return this.attrs[k] || ''; },
    closest() { return null; },
    querySelector() { return null; },
    click() {}
  };
}

const nodes = {};
for (const id of [
  'gw-toggle', 'gw-toggle-text', 'insight-badge-port', 'gateway-port-input', 'gateway-port-reset-btn',
  'gateway-port-status', 'port-conflict-modal', 'port-conflict-title', 'port-conflict-detail',
  'port-conflict-retry-btn', 'port-conflict-input', 'port-conflict-error'
]) nodes[id] = makeNode(id);

let nativeDiag = { running: false, enabled: true, foreground: true, port: 3425, defaultPort: 3425, portConflict: true, fgRestricted: false, message: '⚠️ 端口 3425 已被其他应用（如 Magpie 或旧版网关）占用' };
let aliveNow = false;
let switchedPorts = [];
let toasts = [];
let refreshed = 0;

const ctx = {
  console,
  setTimeout: (fn) => { fn(); return 1; },
  clearTimeout() {},
  API_BASE: 'http://127.0.0.1:3425',
  location: { protocol: 'file:', hostname: '', port: '' },
  statusRevision: 0,
  clearGatewayEndpoints() {},
  renderGatewayConnectionState() {},
  loadStats() { refreshed++; },
  loadConfig() {},
  loadAuthKey() {},
  showToast(msg) { toasts.push(msg); },
  alert(msg) { toasts.push('ALERT:' + msg); },
  fetch: async () => ({ ok: aliveNow }),
  document: {
    activeElement: null,
    body: { appendChild() {}, removeChild() {} },
    createElement() { return { style: {}, click() {} }; },
    getElementById(id) { return nodes[id] || null; }
  },
  window: {
    matchMedia: () => ({ matches: true }),
    AllInNative: {
      gatewayStatusJson: () => JSON.stringify(nativeDiag),
      suggestFreePortJson: () => JSON.stringify({ port: 3426, currentPort: 3425, defaultPort: 3425 }),
      switchGatewayPortJson: (p) => {
        if (p === 3427) return JSON.stringify({ ok: false, error: '端口 3427 已被其他程序占用，请换一个端口' });
        switchedPorts.push(p);
        aliveNow = true;
        nativeDiag = { running: true, enabled: true, foreground: true, port: p, defaultPort: 3425, portConflict: false, fgRestricted: false, message: '' };
        return JSON.stringify({ ok: true, port: p, defaultPort: 3425 });
      }
    }
  }
};
vm.createContext(ctx);
vm.runInContext(code, ctx);

(async () => {
  // 1) Background state push with portConflict opens modal and suggests 3426
  ctx.window.__setGatewayState(false, 3425, nativeDiag.message);
  assert.strictEqual(nodes['port-conflict-modal'].style.display, 'flex', 'conflict modal should open on portConflict');
  assert.strictEqual(nodes['port-conflict-input'].value, '3426', 'conflict modal should pre-fill suggested port 3426');
  assert(nodes['port-conflict-title'].textContent.includes('3425'), 'modal title names conflicted port');

  // 2) Dismissing modal prevents duplicate popups on subsequent pushes for the same port
  ctx.closePortConflictModal(true);
  assert.strictEqual(nodes['port-conflict-modal'].style.display, 'none');
  ctx.window.__setGatewayState(false, 3425, nativeDiag.message);
  assert.strictEqual(nodes['port-conflict-modal'].style.display, 'none', 'dismissed conflict modal must not spam');

  // 3) Invalid port rejected cleanly without calling native switch
  await ctx.switchGatewayPort('80', 'modal');
  assert.strictEqual(switchedPorts.length, 0, 'privileged port must be rejected client-side');
  assert.strictEqual(nodes['port-conflict-error'].hidden, false);

  // 4) Occupied target port rejected cleanly with native error
  await ctx.switchGatewayPort('3427', 'modal');
  assert.strictEqual(switchedPorts.length, 0, 'occupied target port must not switch');
  assert(nodes['port-conflict-error'].textContent.includes('3427'));

  // 5) Valid free port 3426 switches, updates UI badge, enables reset button, refreshes panel
  await ctx.switchGatewayPort('3426', 'modal');
  assert.deepStrictEqual(switchedPorts, [3426]);
  assert.strictEqual(nodes['insight-badge-port'].textContent, '自定义 :3426');
  assert.strictEqual(nodes['gateway-port-reset-btn'].disabled, false);
  assert(refreshed >= 1, 'panel should refresh after switching port');
  assert(toasts.some(t => t.includes(':3426')), 'success toast should announce :3426');

  // 6) Restore default 3425
  await ctx.resetDefaultGatewayPort();
  assert.deepStrictEqual(switchedPorts, [3426, 3425]);
  assert.strictEqual(nodes['insight-badge-port'].textContent, '默认 :3425');
  assert.strictEqual(nodes['gateway-port-reset-btn'].disabled, true);

  console.log('dashboard-port-conflict PASS');
})().catch(err => {
  console.error(err);
  process.exit(1);
});
