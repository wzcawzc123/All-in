const fs = require('node:fs');
const vm = require('node:vm');
const assert = require('node:assert/strict');

const source = fs.readFileSync('app/src/main/assets/dashboard.html', 'utf8');
const between = (a, b) => {
  const start = source.indexOf(a);
  const end = source.indexOf(b, start);
  assert(start >= 0 && end > start, `slice ${a} .. ${b}`);
  return source.slice(start, end);
};

const snapshot = between('    function billingSnapshot(', '    const billingRequests');
const refresh = between('    async function refreshProviderBilling(', '    function renderProviderBilling');
const render = between('    function renderProviderBilling(', '    function renderProviderList');

const node = () => ({ children: [], textContent: '', disabled: false, appendChild(c) { this.children.push(c); } });

(async () => {
  // 1. WorkBuddy: billing is fetched BEFORE catalog sync; UI shows balance and "正在刷新倍率…" while catalog is pending
  let releaseCatalog;
  const catalogPendingPromise = new Promise(r => { releaseCatalog = r; });
  const calls = [];
  let loadConfigCount = 0;
  const ctx = {
    API_BASE: '',
    Date,
    providerView: 'list',
    providerDetail: '',
    billingRequests: {},
    providerBillingCache: {},
    renderAllModelsTags() {},
    applyProviderView() {},
    async loadConfig() { loadConfigCount++; },
    document: { createElement: node },
    billingAllowanceText(a) { return a && a.remaining != null ? a.remaining + ' 积分' : ''; },
    fetch(url) {
      calls.push(url);
      if (url.includes('/api/providers/billing')) {
        return Promise.resolve({
          ok: true,
          status: 200,
          json: async () => ({
            ok: true,
            provider: 'workbuddy',
            accounts: [{ accountId: 'wb-1', name: 'WB 1', allowance: { remaining: 500, unit: 'credits' } }],
            models: { m1: { billing: { kind: 'multiplier', value: 1 } } }
          })
        });
      }
      if (url.includes('/sync-models')) {
        return catalogPendingPromise;
      }
      throw new Error('unexpected url: ' + url);
    }
  };
  vm.createContext(ctx);
  vm.runInContext(snapshot + refresh + render, ctx);

  const p = ctx.refreshProviderBilling('workbuddy');
  // Wait for billing fetch to settle while catalog is still blocked
  for (let i = 0; i < 10 && calls.length < 2; i++) await new Promise(r => setTimeout(r, 5));
  assert.equal(calls.length, 2, 'billing then catalog invoked');
  assert(calls[0].includes('/api/providers/billing?provider=workbuddy'), 'billing MUST run first');
  assert(calls[1].includes('/api/auth/workbuddy/sync-models'), 'catalog MUST run after billing');
  assert.equal(ctx.providerBillingCache.workbuddy.accounts[0].allowance.remaining, 500, 'balance visible before catalog completes');

  const panelMid = node();
  ctx.renderProviderBilling(panelMid, 'workbuddy');
  assert.equal(panelMid.children[0].textContent, '正在刷新倍率…', 'button shows catalog phase while balance already loaded');
  assert.equal(panelMid.children[0].disabled, true);

  // Catalog fails with 502 -> must NOT erase already-loaded balance
  releaseCatalog({ ok: false, status: 502, json: async () => ({ ok: false }) });
  await p;
  assert.equal(ctx.providerBillingCache.workbuddy.stale, false, 'catalog failure must not mark balance stale');
  assert.equal(ctx.providerBillingCache.workbuddy.accounts[0].allowance.remaining, 500, 'balance preserved after catalog failure');
  assert.equal(loadConfigCount, 0, 'failed catalog does not reload config');
  const panelAfterFail = node();
  ctx.renderProviderBilling(panelAfterFail, 'workbuddy');
  assert.equal(panelAfterFail.children[0].textContent, '刷新倍率与额度');
  assert.equal(panelAfterFail.children[0].disabled, false);

  // 2. WorkBuddy AI: catalog succeeds -> loadConfig runs and stale cached models cleared
  calls.length = 0;
  loadConfigCount = 0;
  ctx.fetch = async (url) => {
    calls.push(url);
    if (url.includes('/api/providers/billing')) {
      return {
        ok: true,
        status: 200,
        json: async () => ({
          ok: true,
          provider: 'workbuddy-ai',
          accounts: [{ accountId: 'wba-1', name: 'WBA 1', allowance: { remaining: 200, unit: 'credits' } }],
          models: { oldModel: { billing: { kind: 'multiplier', value: 2 } } }
        })
      };
    }
    return { ok: true, status: 200, json: async () => ({ ok: true }) };
  };
  await ctx.refreshProviderBilling('workbuddy-ai');
  assert(calls[0].includes('/api/providers/billing?provider=workbuddy-ai'));
  assert(calls[1].includes('/api/auth/workbuddy-ai/sync-models'));
  assert.equal(loadConfigCount, 1);
  assert.equal(Object.keys(ctx.providerBillingCache['workbuddy-ai'].models).length, 0);

  // 3. Non-WorkBuddy provider (qoder_cn) keeps catalog-before-billing order
  calls.length = 0;
  ctx.fetch = async (url) => {
    calls.push(url);
    if (url.includes('/sync-models')) return { ok: true, status: 200, json: async () => ({ ok: true }) };
    return { ok: true, status: 200, json: async () => ({ ok: true, provider: 'qoder_cn', accounts: [], models: {} }) };
  };
  await ctx.refreshProviderBilling('qoder_cn');
  assert(calls[0].includes('/api/auth/qoder_cn/sync-models'), 'non-WorkBuddy keeps catalog first');
  assert(calls[1].includes('/api/providers/billing?provider=qoder_cn'));

  console.log('dashboard-workbuddy-billing-order PASS');
})().catch(e => {
  console.error(e);
  process.exitCode = 1;
});
