const fs = require('fs');

const assert = require('node:assert/strict');
const path = require('node:path').resolve(__dirname, '../src/main/resources/web/index.html');
const html = fs.readFileSync(path, 'utf8');
const scripts = [...html.matchAll(/<script>([\s\S]*?)<\/script>/g)].map(m => m[1]);
const src = scripts[scripts.length - 1];

// 1) 语法检查
try {
  new Function(src);
  console.log('JS 语法: OK');
} catch (e) {
  console.log('JS 语法错误:', e.message);
  process.exit(1);
}

// 2) 高亮函数功能验证：去掉标签后必须和原文（转义后）完全一致
const start = src.indexOf('function escapeHtml');
const end = src.indexOf('async function renderRaw');
const funcs = src.slice(start, end);
const factory = new Function(funcs + '\nreturn { highlightLine, colorValue, escapeHtml };');
const { highlightLine, escapeHtml } = factory();

const samples = [
  'prefix: "<gold>LiteBrawl</gold> "',
  '  coins: 5',
  '  enabled: true',
  '  growth: 1.35',
  '  # 这是注释',
  '    - BAMBOO_MOSAIC',
  '  lethal-blocks:',
  'kit:',
  '',
];

let failed = 0;
for (const line of samples) {
  const out = [];
  highlightLine(line, out);
  const rendered = out.join('');
  const plain = rendered.replace(/<[^>]+>/g, '');
  const expected = escapeHtml(line);
  const ok = plain === expected;
  if (!ok) failed++;
  console.log(
    (ok ? 'OK  ' : 'FAIL') + ' ' + JSON.stringify(line) +
    ' | 高亮:' + (rendered.includes('<span') ? '是' : '否') +
    (ok ? '' : ' | 得到 ' + JSON.stringify(plain))
  );
}

// 3) 运行页面初始化和请求函数，用本地替身记录请求，不连接真实服务器。
async function checkCredentials() {
  const startup = src.slice(src.indexOf('const PLAYER_MODE'), src.indexOf('const content ='));
  const requests = src.slice(src.indexOf('async function api('), src.indexOf('function toastMsg'));
  const startPage = new Function('location', 'history', 'sessionStorage', 'fetch',
    startup + requests + '\nreturn { api, redeemLink, linkCode };');
  const storage = new Map();
  const session = { getItem: k => storage.get(k), setItem: (k, v) => storage.set(k, v) };
  const calls = [];
  const fetch = async (url, opts) => {
    calls.push({ url, opts });
    return { ok: true, text: async () => '', json: async () => ({}) };
  };
  const cleaned = [];
  const history = { replaceState: (_, title, path) => cleaned.push(path) };
  const page = suffix => startPage(new URL('http://localhost/' + suffix), history, session, fetch);
  for (const suffix of ['#token=a%2Bb', '', '?token=a%2Bb']) {
    await page(suffix).api('/api/state');
    const call = calls.pop();
    assert.equal(call.url, '/api/state');
    assert.equal(call.opts.headers['X-Token'], 'a+b');
  }
  const player = page('me#code=012345');
  await player.redeemLink(player.linkCode);
  const { url, opts } = calls.pop();
  assert.equal(url, '/api/link');
  assert.equal(opts.method, 'POST');
  assert.equal(opts.body.toString(), 'code=012345');
  assert.equal(opts.headers?.['X-Token'], undefined);
  assert.deepEqual(cleaned, ['/', '/', '/me']);
  console.log('管理令牌与玩家绑定请求: OK');
}

checkCredentials().then(() => {
  console.log(failed === 0 ? '全部通过' : failed + ' 条失败');
  process.exitCode = failed === 0 ? 0 : 1;
}).catch(error => {
  console.error(error);
  process.exitCode = 1;
});
