// ============================================================================
// 边界冒烟（可选）：需另起一个“小上限”实例（不要用 8080 的默认实例）：
//   SERVER_PORT=8082 LOG_FILE=logs/edge-test.log IMAGE_MAX_BYTES=1024 VIDEO_MAX_BYTES=2048 \
//   EMAIL_CODE_COOLDOWN_SECONDS=1 COOKIE_SECURE=true java -jar target/aaalife-backend.jar
// 然后： node scripts/edge-smoke.mjs --base-url http://127.0.0.1:8082 --log-file logs/edge-test.log
//
// 验证点：图片/视频 413 上限（含视频）、重发作废旧码、冷却=1、COOKIE_SECURE=true、
//         空列表 totalPages=0、错误 Content-Type、并发 Refresh 只有一个成功。
// 与 smoke-test.mjs 一样只操作 edge_ 前缀用户并在结束时清理。
// ============================================================================
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const scriptDir = path.dirname(fileURLToPath(import.meta.url));
const backendDir = path.resolve(scriptDir, '..');
const repoDir = path.resolve(backendDir, '..');
const argv = (name, fallback) => {
  const i = process.argv.indexOf('--' + name);
  return i >= 0 && process.argv[i + 1] ? process.argv[i + 1] : fallback;
};
const BASE = argv('base-url', process.env.SMOKE_BASE_URL || 'http://127.0.0.1:8082').replace(/\/+$/, '');
const LOG_FILE = path.resolve(argv('log-file', process.env.SMOKE_LOG_FILE || path.join(backendDir, 'logs', 'edge-test.log')));
const MYSQL = process.env.SMOKE_MYSQL || 'D:\\MySQL\\mysql-8.0.30-winx64\\mysql-8.0.30-winx64\\bin\\mysql.exe';
const env = Object.fromEntries(fs.readFileSync(path.join(repoDir, '.env'), 'utf8').split(/\r?\n/)
  .map((l) => l.trim()).filter((l) => l && !l.startsWith('#') && l.includes('='))
  .map((l) => [l.slice(0, l.indexOf('=')).trim(), l.slice(l.indexOf('=') + 1).trim()]));
const dbMatch = (env.DB_URL || '').match(/^jdbc:mysql:\/\/([^:/?]+):(\d+)\/([^?]+)/);
const DB = { host: dbMatch[1], port: dbMatch[2], database: dbMatch[3], user: env.DB_USERNAME, password: env.DB_PASSWORD };
const UPLOAD_DIR = path.resolve(backendDir, env.UPLOAD_DIR || './uploads');
const PREFIX = 'edge_';
const EMAIL = 'edge_user@example.test';
const USERNAME = 'edge_user';
const PASSWORD = 'Edge@Pass123';
const NEW_PASSWORD = 'Edge@NewPass456';

const state = { pass: 0, fail: 0, failures: [] };
function check(name, cond, detail = '') {
  if (cond) { state.pass += 1; console.log(`  [PASS] ${name}`); }
  else { state.fail += 1; state.failures.push(name + (detail ? ' :: ' + detail : '')); console.log(`  [FAIL] ${name}${detail ? ' :: ' + detail : ''}`); }
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
function brief(r) { return `HTTP ${r.status} ${String(r.text || '').slice(0, 180).replace(/\s+/g, ' ')}`; }
function mysql(sql) {
  return execFileSync(MYSQL, [`--host=${DB.host}`, `--port=${DB.port}`, `--user=${DB.user}`, `--password=${DB.password}`,
    '--default-character-set=utf8mb4', `--database=${DB.database}`, '--batch', '--raw', '--skip-column-names', '--connect-timeout=5', '-e', sql],
  { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
}
const mysqlOne = (sql) => mysql(sql).split(/\r?\n/)[0].split('\t')[0];
function cleanup() {
  let ids = [];
  try { ids = mysql(`SELECT id FROM user WHERE LEFT(username, 5) = 'edge_'`).split(/\r?\n/).filter(Boolean).map(Number); } catch { /* ignore */ }
  for (const id of ids) {
    const dir = path.resolve(UPLOAD_DIR, String(id));
    if (dir.startsWith(UPLOAD_DIR + path.sep)) fs.rmSync(dir, { recursive: true, force: true });
  }
  mysql(`DELETE m FROM media m JOIN user u ON m.user_id=u.id WHERE LEFT(u.username, 5) = 'edge_';
    DELETE FROM friend_relation WHERE user_id IN (SELECT id FROM user WHERE LEFT(username, 5) = 'edge_') OR friend_id IN (SELECT id FROM user WHERE LEFT(username, 5) = 'edge_');
    DELETE FROM user_refresh_token WHERE user_id IN (SELECT id FROM user WHERE LEFT(username, 5) = 'edge_');
    DELETE FROM email_verification_code WHERE LEFT(email, 5) = 'edge_';
    DELETE FROM user WHERE LEFT(username, 5) = 'edge_' AND role='USER';`);
  return ids;
}
function readLog() { try { return fs.readFileSync(LOG_FILE, 'utf8'); } catch { return ''; } }
async function waitForCode(email, purpose, offset) {
  const esc = email.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const re = new RegExp(`\\[AAALIFE_EMAIL_CODE\\] purpose=${purpose} email=${esc} code=(\\d{6})`);
  const deadline = Date.now() + 8000;
  while (Date.now() < deadline) {
    const m = readLog().slice(offset).match(re);
    if (m) return m[1];
    await sleep(80);
  }
  return null;
}
function parseSetCookies(headers) {
  const list = typeof headers.getSetCookie === 'function' ? headers.getSetCookie() : [];
  return list.map((raw) => {
    const parts = raw.split(';').map((s) => s.trim()).filter(Boolean);
    const nv = parts.shift();
    const eq = nv.indexOf('=');
    const attrs = {};
    for (const p of parts) { const i = p.indexOf('='); attrs[(i >= 0 ? p.slice(0, i) : p).trim().toLowerCase()] = i >= 0 ? p.slice(i + 1).trim() : true; }
    return { raw, name: nv.slice(0, eq), value: nv.slice(eq + 1), attrs };
  });
}
let cookieJar = '';
async function api(method, pathname, opts = {}) {
  const headers = { ...(opts.headers || {}) };
  if (opts.token) headers.Authorization = 'Bearer ' + opts.token;
  if (opts.cookie !== undefined && opts.cookie !== null) headers.Cookie = opts.cookie;
  let body;
  if (opts.json !== undefined) { headers['Content-Type'] = 'application/json'; body = JSON.stringify(opts.json); }
  else if (opts.raw !== undefined) { headers['Content-Type'] = headers['Content-Type'] || 'text/plain'; body = opts.raw; }
  else if (opts.form !== undefined) body = opts.form;
  const res = await fetch(BASE + pathname, { method, headers, body });
  const buf = Buffer.from(await res.arrayBuffer());
  const setCookies = parseSetCookies(res.headers);
  const text = buf.toString('utf8');
  let data = null;
  if ((res.headers.get('content-type') || '').includes('json') && text) { try { data = JSON.parse(text); } catch { /* ignore */ } }
  return { status: res.status, headers: res.headers, buf, text, data, setCookies };
}
function jarFrom(r) {
  const pairs = r.setCookies.filter((c) => c.value && c.attrs['max-age'] !== '0').map((c) => `${c.name}=${c.value}`);
  return pairs.join('; ');
}
function codeOf(r) { return r.data?.data?.fieldErrors ? JSON.stringify(r.data.data.fieldErrors) : ''; }

function validMp4(size) {
  const head = Buffer.concat([Buffer.from([0, 0, 0, 0x18]), Buffer.from('ftypisom'), Buffer.from([0, 0, 2, 0]), Buffer.from('isommp42')]);
  return Buffer.concat([head, Buffer.alloc(Math.max(0, size - head.length), 0x5a)]);
}
function validPng(size) {
  const sig = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
  return Buffer.concat([sig, Buffer.alloc(Math.max(0, size - sig.length), 0x5a)]);
}

async function main() {
  console.log('=== 边界实例冒烟 ===');
  const rules = await api('GET', '/api/meta/upload-rules');
  check('边界实例 upload-rules 生效（IMAGE=1024 / VIDEO=2048）', rules.status === 200 && rules.data?.data?.imageMaxBytes === 1024 && rules.data?.data?.videoMaxBytes === 2048, brief(rules));
  cleanup();
  try { mysql(`DELETE FROM email_verification_code WHERE email='${EMAIL}'`); } catch { /* ignore */ }

  const regLogBefore = readLog().length;
  let r = await api('POST', '/api/auth/email-code', { json: { email: EMAIL, purpose: 'REGISTER' } });
  check('注册发码 cooldownSeconds 来自环境覆盖（=1）', r.status === 200 && r.data?.data?.cooldownSeconds === 1, brief(r));
  const code = await waitForCode(EMAIL, 'REGISTER', regLogBefore);
  check('日志取到注册验证码', /^\d{6}$/.test(code || ''), String(code));
  r = await api('POST', '/api/auth/register', { json: { username: USERNAME, nickname: '边界用户', email: EMAIL, password: PASSWORD, emailCode: code } });
  check('注册成功（COOKIE_SECURE=true 实例）', r.status === 200 && r.data?.code === 0, brief(r));
  let cookie = jarFrom(r);
  for (const [name, p] of [['access_token', '/api'], ['refresh_token', '/api/auth']]) {
    const c = r.setCookies.find((x) => x.name === name);
    check(`${name} 带 Secure + HttpOnly + SameSite=Lax + Path=${p}`, Boolean(c) && c.attrs.secure === true && c.attrs.httponly === true && String(c.attrs.samesite).toLowerCase() === 'lax' && c.attrs.path === p, c?.raw);
  }

  // 空列表
  r = await api('GET', `/api/users/${USERNAME}/media`);
  check('无素材用户列表：total=0, totalPages=0, items=[]', r.status === 200 && r.data?.data?.total === 0 && r.data?.data?.totalPages === 0 && Array.isArray(r.data?.data?.items) && r.data.data.items.length === 0 && r.data?.data?.page === 1 && r.data?.data?.size === 12, brief(r));

  // 重发作废旧码（cooldown=1）
  let before = readLog().length;
  r = await api('POST', '/api/auth/email-code', { json: { email: EMAIL, purpose: 'RESET_PASSWORD' } });
  check('RESET 第一次发码 200', r.status === 200, brief(r));
  const code1 = await waitForCode(EMAIL, 'RESET_PASSWORD', before);
  await sleep(1400);
  before = readLog().length;
  r = await api('POST', '/api/auth/email-code', { json: { email: EMAIL, purpose: 'RESET_PASSWORD' } });
  check('冷却 1 秒后可重发 RESET 验证码 200', r.status === 200, brief(r));
  const code2 = await waitForCode(EMAIL, 'RESET_PASSWORD', before);
  check('两次 RESET 验证码均取到', /^\d{6}$/.test(code1 || '') && /^\d{6}$/.test(code2 || ''));
  const oldRow = mysql(`SELECT CONCAT(IF(used_at IS NULL,'unused','used')) FROM email_verification_code WHERE email='${EMAIL}' AND purpose='RESET_PASSWORD' ORDER BY id ASC LIMIT 1`);
  check('重发后旧验证码记录立即作废（used_at 非空）', oldRow === 'used', oldRow);
  if (code1 !== code2) {
    r = await api('POST', '/api/auth/password/reset', { json: { email: EMAIL, emailCode: code1, newPassword: NEW_PASSWORD } });
    check('旧验证码已失效：用它重置 → 40010', r.status === 400 && r.data?.code === 40010, brief(r));
  } else {
    console.log('  [SKIP] 两次随机码恰好相同（概率 1e-6），跳过旧码失效断言');
  }
  r = await api('POST', '/api/auth/password/reset', { json: { email: EMAIL, emailCode: code2, newPassword: NEW_PASSWORD } });
  check('新验证码可重置密码 → 200', r.status === 200 && r.data?.data === null, brief(r));
  const newRow = mysql(`SELECT CONCAT(attempts, ':', IF(used_at IS NULL,'unused','used')) FROM email_verification_code WHERE email='${EMAIL}' AND purpose='RESET_PASSWORD' ORDER BY id DESC LIMIT 1`);
  check('新验证码 attempts=0 或 1 且 used', newRow.endsWith(':used'), newRow);

  r = await api('POST', '/api/auth/login', { json: { username: USERNAME, password: PASSWORD } });
  check('重置后旧密码登录 → 40110', r.status === 401 && r.data?.code === 40110, brief(r));
  r = await api('POST', '/api/auth/login', { json: { username: USERNAME, password: NEW_PASSWORD } });
  check('重置后新密码登录 → 200（Secure Cookie 仍可被客户端保存）', r.status === 200 && r.data?.code === 0, brief(r));
  cookie = jarFrom(r);
  const token = r.data?.data?.accessToken;

  // 413 上限（图片/视频）
  const form = (buf, name, type) => { const f = new FormData(); f.append('file', new Blob([buf], { type }), name); f.append('visibility', 'PUBLIC'); return f; };
  r = await api('POST', '/api/media', { form: form(validPng(1024), 'ok1024.png', 'image/png'), cookie });
  check('图片 1024 字节（=上限）→ 200', r.status === 200, brief(r));
  const okImage = r.data?.data?.id;
  r = await api('POST', '/api/media', { form: form(validPng(1025), 'big1025.png', 'image/png'), cookie });
  check('图片 1025 字节（上限+1）→ 413 / 41300', r.status === 413 && r.data?.code === 41300, brief(r));
  r = await api('POST', '/api/media', { form: form(validMp4(2048), 'ok2048.mp4', 'video/mp4'), cookie });
  check('视频 2048 字节（=上限）→ 200', r.status === 200, brief(r));
  const okVideo = r.data?.data?.id;
  r = await api('POST', '/api/media', { form: form(validMp4(2049), 'big2049.mp4', 'video/mp4'), cookie });
  check('视频 2049 字节（上限+1）→ 413 / 41300（VIDEO_MAX_BYTES 生效）', r.status === 413 && r.data?.code === 41300, brief(r));
  check('413 响应不回显磁盘路径/堆栈', !r.text.includes('F:') && !r.text.includes('Exception') && !r.text.includes('at com.'), r.text.slice(0, 160));
  check('超限文件没有入库（DB 仅 2 条）', mysql(`SELECT COUNT(*) FROM media m JOIN user u ON m.user_id=u.id WHERE u.username='${USERNAME}'`) === '2');
  r = await api('GET', `/api/users/${USERNAME}/media?size=50`);
  check('允许的 2 条素材在列表中', r.data?.data?.total === 2 && r.data.data.items.some((m) => m.id === okImage) && r.data.data.items.some((m) => m.id === okVideo));

  // 错误 Content-Type（补充行为：415 / 41500）
  r = await api('POST', '/api/media', { json: { title: 'x', visibility: 'PUBLIC' }, token });
  check('JSON 调上传接口 → 415 / 41500（Content-Type 不支持）', r.status === 415 && r.data?.code === 41500, brief(r));

  // 并发 Refresh：同一个 Refresh Token 只能成功一次
  r = await api('POST', '/api/auth/login', { json: { username: USERNAME, password: NEW_PASSWORD } });
  check('并发测试前登录成功', r.status === 200, brief(r));
  const refreshToken = r.setCookies.find((c) => c.name === 'refresh_token')?.value;
  const [a, b] = await Promise.all([
    api('POST', '/api/auth/refresh', { cookie: `refresh_token=${refreshToken}` }),
    api('POST', '/api/auth/refresh', { cookie: `refresh_token=${refreshToken}` }),
  ]);
  const statuses = [a.status, b.status].sort((x, y) => x - y);
  check('并发使用同一 Refresh Token：恰好一个 200、一个 40103', statuses[0] === 200 && statuses[1] === 401, `${a.status}/${b.status}`);
  const loser = a.status === 401 ? a : b;
  const winner = a.status === 200 ? a : b;
  check('并发失败方为 40103 并清除 Cookie', loser.data?.code === 40103 && loser.setCookies.some((c) => c.name === 'refresh_token' && c.attrs['max-age'] === '0'), brief(loser));
  const newAccess = winner.data?.data?.accessToken;
  r = await api('GET', '/api/users/me', { token: newAccess });
  check('并发成功方的新 Access Token 可用', r.status === 200 && r.data?.data?.username === USERNAME, brief(r));

  // 清理
  const ids = cleanup();
  check('edge_ 测试用户及文件、媒体、Token、验证码全部清理', mysql("SELECT COUNT(*) FROM user WHERE LEFT(username, 5) = 'edge_'") === '0'
    && ids.every((id) => !fs.existsSync(path.join(UPLOAD_DIR, String(id)))));
  console.log(`\nPASS=${state.pass} FAIL=${state.fail}`);
  if (state.fail > 0) { console.log('失败项：'); state.failures.forEach((f) => console.log(' - ' + f)); }
  return state.fail === 0;
}

let exitCode = 1;
try {
  exitCode = (await main()) ? 0 : 1;
} catch (err) {
  console.error('边界冒烟脚本异常：', err?.stack || err);
  try { cleanup(); } catch { /* ignore */ }
  exitCode = 1;
}
process.exit(exitCode);
