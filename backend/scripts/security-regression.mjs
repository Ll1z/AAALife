// ============================================================================
// AAALife 第 1 期 · 安全整改回归（H-01 / M-01 / M-02）
//
// 前置：后端已用整改后的代码构建并启动（默认 8080；SMTP_ENABLED=false，日志取码）；
//       数据库为 lead 重建后的新 schema（user.token_version、email 列 utf8mb4_bin）。
// 用法：node scripts/security-regression.mjs
//       可选：--base-url http://127.0.0.1:8080 --log-file logs/aaalife-backend.log
//
// 仅操作 sec_h01_ / sec_m01_ / sec_m02_ 前缀的测试用户，开始与结束（异常也）自动清理
// 其用户、媒体、Refresh、验证码、好友关系、上传目录；额外清理测试用管理员邮箱变体的影子码。
// 不修改 .env / docs / sql / frontend。
// ============================================================================
import fs from 'node:fs';
import path from 'node:path';
import http from 'node:http';
import crypto from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const scriptDir = path.dirname(fileURLToPath(import.meta.url));
const backendDir = path.resolve(scriptDir, '..');
const repoDir = path.resolve(backendDir, '..');
function argv(name, fallback) {
  const i = process.argv.indexOf('--' + name);
  return i >= 0 && process.argv[i + 1] ? process.argv[i + 1] : fallback;
}
const BASE = argv('base-url', process.env.SMOKE_BASE_URL || 'http://127.0.0.1:8080').replace(/\/+$/, '');
const LOG_FILE = path.resolve(argv('log-file', process.env.SMOKE_LOG_FILE || path.join(backendDir, 'logs', 'aaalife-backend.log')));
const MYSQL = process.env.SMOKE_MYSQL || 'D:\\MySQL\\mysql-8.0.30-winx64\\mysql-8.0.30-winx64\\bin\\mysql.exe';
const env = Object.fromEntries(fs.readFileSync(path.join(repoDir, '.env'), 'utf8').split(/\r?\n/)
  .map((l) => l.trim()).filter((l) => l && !l.startsWith('#') && l.includes('='))
  .map((l) => [l.slice(0, l.indexOf('=')).trim(), l.slice(l.indexOf('=') + 1).trim()]));
const dbMatch = (env.DB_URL || '').match(/^jdbc:mysql:\/\/([^:/?]+):(\d+)\/([^?]+)/);
const DB = { host: dbMatch[1], port: dbMatch[2], database: dbMatch[3], user: env.DB_USERNAME, password: env.DB_PASSWORD };
const UPLOAD_DIR = path.resolve(backendDir, env.UPLOAD_DIR || './uploads');
const TEMP_DIR = path.resolve(backendDir, env.MULTIPART_TEMP_DIR || 'F:/AAALife-dev/multipart-tmp');
const ADMIN_EMAIL = String(env.ADMIN_EMAIL || '').trim().toLowerCase();
const ADMIN_USERNAME = String(env.ADMIN_USERNAME || 'admin').trim().toLowerCase();
const ADMIN_PASSWORD = String(env.ADMIN_PASSWORD || '');
const PREFIXES = ['sec_h01_', 'sec_m01_', 'sec_m02_'];

const state = { pass: 0, fail: 0, failures: [] };
let currentSection = '';
function section(title) {
  currentSection = title;
  console.log(`\n=== ${title} ===`);
}
function check(name, cond, detail = '') {
  if (cond) { state.pass += 1; console.log(`  [PASS] ${name}`); }
  else { state.fail += 1; state.failures.push(`[${currentSection}] ${name}${detail ? ' :: ' + detail : ''}`); console.log(`  [FAIL] ${name}${detail ? ' :: ' + detail : ''}`); }
}
function brief(r) { return `HTTP ${r.status} ${String(r.text || '').slice(0, 220).replace(/\s+/g, ' ')}`; }
function checkError(name, r, expectedStatus, expectedCode) {
  const shapeOk = r.data && typeof r.data === 'object' && typeof r.data.code === 'number' && 'data' in r.data;
  check(`${name} → HTTP ${expectedStatus} / code ${expectedCode}`, r.status === expectedStatus && r.data?.code === expectedCode && shapeOk, brief(r));
}
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// ---------------------------------------------------------------------------- MySQL / cleanup
function mysql(sql) {
  try {
    return execFileSync(MYSQL, [`--host=${DB.host}`, `--port=${DB.port}`, `--user=${DB.user}`, `--password=${DB.password}`,
      '--default-character-set=utf8mb4', `--database=${DB.database}`, '--batch', '--raw', '--skip-column-names', '--connect-timeout=5', '-e', sql],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
  } catch (err) {
    throw new Error(`mysql 调用失败: ${err.message}\n${(err.stderr || '').toString().slice(0, 300)}`);
  }
}
const mysqlOne = (sql) => { const out = mysql(sql); return out ? out.split(/\r?\n/)[0].split('\t')[0] : ''; };
const PREFIX_SQL = PREFIXES.map((p) => `'${p}'`).join(',');
// 邮箱前缀：H-01 用 sec_h01_ 开头；M-01/M-02 用 sec_m01@ / sec_m02@，统一按前 7 字符匹配
const EMAIL_PREFIX_SQL = "('sec_h01','sec_m01','sec_m02')";

function cleanupSecurityData() {
  let ids = [];
  try {
    const out = mysql(`SELECT id FROM user WHERE LEFT(username, 8) IN (${PREFIX_SQL})`);
    ids = out ? out.split(/\r?\n/).filter(Boolean).map(Number) : [];
  } catch (err) {
    console.error('清理前查询失败：', err.message);
    return ids;
  }
  for (const id of ids) {
    const dir = path.resolve(UPLOAD_DIR, String(id));
    if (dir.startsWith(UPLOAD_DIR + path.sep)) fs.rmSync(dir, { recursive: true, force: true });
  }
  mysql(`
    DELETE m FROM media m JOIN user u ON m.user_id = u.id WHERE LEFT(u.username, 8) IN (${PREFIX_SQL});
    DELETE FROM friend_relation WHERE user_id IN (SELECT id FROM user WHERE LEFT(username, 8) IN (${PREFIX_SQL}))
      OR friend_id IN (SELECT id FROM user WHERE LEFT(username, 8) IN (${PREFIX_SQL}));
    DELETE FROM user_refresh_token WHERE user_id IN (SELECT id FROM user WHERE LEFT(username, 8) IN (${PREFIX_SQL}));
    DELETE FROM email_verification_code WHERE LEFT(email, 7) IN ${EMAIL_PREFIX_SQL};
    DELETE FROM user WHERE LEFT(username, 8) IN (${PREFIX_SQL});
  `);
  // H-01 管理员邮箱重音变体（ádmin@aaalife.local 等）产生的 RESET 影子码——它们不发信；单独清理
  mysql("DELETE FROM email_verification_code WHERE purpose = 'RESET_PASSWORD' AND email LIKE '%@aaalife.local'");
  return ids;
}

// ---------------------------------------------------------------------------- log helpers
function readLogText() { try { return fs.readFileSync(LOG_FILE, 'utf8'); } catch { return ''; } }
const logLength = () => readLogText().length;
async function waitForCode(email, purpose, offset) {
  const escaped = email.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const re = new RegExp(`\\[AAALIFE_EMAIL_CODE\\] purpose=${purpose} email=${escaped} code=(\\d{6})`);
  const deadline = Date.now() + 8000;
  while (Date.now() < deadline) {
    const m = readLogText().slice(offset).match(re);
    if (m) return m[1];
    await sleep(80);
  }
  return null;
}
function wrongCode(code) {
  const next = (Number(code) + 123457) % 1000000;
  const candidate = String(next).padStart(6, '0');
  return candidate === code ? '000000' : candidate;
}

// ---------------------------------------------------------------------------- HTTP / cookie helpers
function parseSetCookies(headers) {
  const list = typeof headers.getSetCookie === 'function' ? headers.getSetCookie() : [];
  return list.map((raw) => {
    const parts = raw.split(';').map((s) => s.trim()).filter(Boolean);
    const nv = parts.shift() || '';
    const eq = nv.indexOf('=');
    const attrs = {};
    for (const part of parts) {
      const i = part.indexOf('=');
      attrs[(i >= 0 ? part.slice(0, i) : part).trim().toLowerCase()] = i >= 0 ? part.slice(i + 1).trim() : true;
    }
    return { raw, name: nv.slice(0, eq), value: nv.slice(eq + 1), attrs };
  });
}
class CookieJar {
  constructor() { this.map = new Map(); }
  headerFor(pathname) {
    const pairs = [];
    for (const [name, c] of this.map) {
      const p = c.attrs.path || '/';
      if (pathname === p || pathname.startsWith(p.endsWith('/') ? p : p + '/')) pairs.push(`${name}=${c.value}`);
    }
    return pairs.join('; ');
  }
  update(setCookies) {
    for (const c of setCookies) {
      const maxAge = Number(c.attrs['max-age']);
      if (!c.value || (Number.isFinite(maxAge) && maxAge <= 0)) this.map.delete(c.name);
      else this.map.set(c.name, c);
    }
  }
  get(name) { return this.map.get(name)?.value; }
}
async function api(method, pathname, opts = {}) {
  const headers = { ...(opts.headers || {}) };
  if (opts.token) headers.Authorization = `Bearer ${opts.token}`;
  if (opts.jar) { const c = opts.jar.headerFor(pathname); if (c) headers.Cookie = c; }
  if (opts.cookieHeader !== undefined && opts.cookieHeader !== null) headers.Cookie = opts.cookieHeader;
  let body;
  if (opts.json !== undefined) { headers['Content-Type'] = 'application/json'; body = JSON.stringify(opts.json); }
  else if (opts.raw !== undefined) { headers['Content-Type'] = headers['Content-Type'] || 'application/json'; body = opts.raw; }
  else if (opts.form !== undefined) body = opts.form;
  const res = await fetch(BASE + pathname, { method, headers, body, redirect: 'manual' });
  const buf = Buffer.from(await res.arrayBuffer());
  const setCookies = parseSetCookies(res.headers);
  if (opts.jar) opts.jar.update(setCookies);
  const text = buf.toString('utf8');
  let data = null;
  if ((res.headers.get('content-type') || '').includes('json') && text) { try { data = JSON.parse(text); } catch { /* keep text */ } }
  return { status: res.status, headers: res.headers, buf, text, data, setCookies };
}

// ---------------------------------------------------------------------------- JWT helpers
const b64url = (v) => Buffer.from(v).toString('base64url');
function signJwt(payload) {
  const header = b64url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
  const body = b64url(JSON.stringify(payload));
  const sig = crypto.createHmac('sha256', Buffer.from(env.JWT_SECRET, 'utf8')).update(`${header}.${body}`).digest('base64url');
  return `${header}.${body}.${sig}`;
}
function decodeJwt(token) {
  const [h, p] = token.split('.');
  return { header: JSON.parse(Buffer.from(h, 'base64url').toString('utf8')), payload: JSON.parse(Buffer.from(p, 'base64url').toString('utf8')) };
}
const nowSec = () => Math.floor(Date.now() / 1000);

// ---------------------------------------------------------------------------- registration helper
let userSeq = 0;
async function registerUser({ username, emailRaw, emailNormalized, nickname, password }) {
  const before = logLength();
  const send = await api('POST', '/api/auth/email-code', { json: { email: emailRaw, purpose: 'REGISTER' } });
  check(`${username} 注册发码 200`, send.status === 200 && send.data?.code === 0, brief(send));
  const code = await waitForCode(emailNormalized, 'REGISTER', before);
  check(`${username} 验证码可从日志取到（规范化邮箱 ${emailNormalized}）`, /^\d{6}$/.test(code || ''), String(code));
  const jar = new CookieJar();
  const reg = await api('POST', '/api/auth/register', { json: { username, nickname, email: emailRaw, password, emailCode: code }, jar });
  check(`${username} 注册成功 200`, reg.status === 200 && reg.data?.code === 0, brief(reg));
  userSeq += 1;
  return { id: reg.data?.data?.user?.id, username, email: emailNormalized, password, jar, code };
}

// ---------------------------------------------------------------------------- M-01 helpers (raw slow multipart + temp dir peak)
function dirStats(dir) {
  let bytes = 0; let files = 0; let maxFile = 0;
  const walk = (d) => {
    let entries;
    try { entries = fs.readdirSync(d, { withFileTypes: true }); } catch { return; }
    for (const e of entries) {
      const p = path.join(d, e.name);
      try {
        if (e.isDirectory()) walk(p);
        else if (e.isFile()) { const s = fs.statSync(p).size; bytes += s; files += 1; if (s > maxFile) maxFile = s; }
      } catch { /* 临时文件可能已被清理 */ }
    }
  };
  walk(dir);
  return { bytes, files, maxFile };
}
function buildMultipartBody(boundary, fileBuf, filename, type) {
  const head = Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="${filename}"\r\nContent-Type: ${type}\r\n\r\n`, 'utf8');
  const tail = Buffer.from(`\r\n--${boundary}--\r\n`, 'utf8');
  return Buffer.concat([head, fileBuf, tail]);
}

/**
 * 以分块慢速方式发送匿名 multipart（尽量复现安全审查的动态验证方式），同时高频轮询临时目录峰值。
 * 一旦收到 401 响应即停止继续发送并返回。
 */
function sendAnonymousMultipartSlow(targetPath, fileBuf, boundary, { chunkSize = 128 * 1024, intervalMs = 4 } = {}) {
  return new Promise((resolve) => {
    const body = buildMultipartBody(boundary, fileBuf, 'anon-24MiB.png', 'image/png');
    const url = new URL(BASE + targetPath);
    const baseline = dirStats(TEMP_DIR).bytes;
    let peak = baseline;
    const poll = setInterval(() => { const cur = dirStats(TEMP_DIR).bytes; if (cur > peak) peak = cur; }, 4);
    let settled = false;
    let responseStarted = false;
    let offset = 0;
    const finish = (value) => {
      if (settled) return;
      settled = true;
      clearInterval(poll);
      const finalStats = dirStats(TEMP_DIR);
      resolve({ ...value, baseline, peak: Math.max(peak, finalStats.bytes), finalBytes: finalStats.bytes, finalFiles: finalStats.files });
    };
    const req = http.request({
      hostname: url.hostname, port: Number(url.port) || 80, path: url.pathname + url.search, method: 'POST',
      headers: { 'Content-Type': `multipart/form-data; boundary=${boundary}`, 'Content-Length': body.length },
    }, (res) => {
      responseStarted = true;
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      const complete = (errorTag) => {
        const text = Buffer.concat(chunks).toString('utf8');
        let data = null;
        try { data = JSON.parse(text); } catch { /* ignore */ }
        try { req.destroy(); } catch { /* ignore */ }
        finish({ status: res.statusCode, text, data, error: errorTag || null });
      };
      res.on('end', () => complete(null));
      res.on('aborted', () => setTimeout(() => complete('RES_ABORTED'), 20));
      res.on('error', () => setTimeout(() => complete('RES_ERROR'), 20));
    });
    req.on('error', (err) => {
      if (!responseStarted) finish({ status: 0, text: '', data: null, error: err.code || err.message });
    });
    (async () => {
      try {
        while (offset < body.length && !settled && !responseStarted) {
          const end = Math.min(offset + chunkSize, body.length);
          const ok = req.write(body.subarray(offset, end));
          offset = end;
          if (!ok) await new Promise((r) => req.once('drain', r));
          await sleep(intervalMs);
        }
        if (!settled && !responseStarted) req.end();
      } catch { /* response/error handlers settle */ }
    })();
    setTimeout(() => finish({ status: 0, text: '', data: null, error: 'TIMEOUT_30S' }), 30000);
  });
}

// ============================================================================ main
async function main() {
  section('0. 环境 / 清理');
  check('后端日志文件可读', fs.existsSync(LOG_FILE), LOG_FILE);
  check('multipart 临时目录存在', fs.existsSync(TEMP_DIR), TEMP_DIR);
  const adminId = Number(mysqlOne("SELECT id FROM user WHERE role='ADMIN' LIMIT 1") || 0);
  // 第 3 期：管理员 logout 会递增 token_version（可 >0）；本脚本只要求管理员存在，并在末尾核对版本未回退
  const adminVersionBefore = Number(mysqlOne(`SELECT token_version FROM user WHERE role='ADMIN' LIMIT 1`) || 0);
  check('管理员已由 AdminInitializer 初始化（既有 ADMIN 存在）', adminId > 0, `adminId=${adminId} tv=${adminVersionBefore}`);
  const leftover = cleanupSecurityData();
  console.log(`  清理了 ${leftover.length} 个上次遗留的 sec_* 测试用户`);

  // ========================================================================== H-01
  section('H-01 · 邮箱精确匹配：重音/兼容字符变体不得命中他人账号；RESET 只绑定库中 user.getEmail()');
  const victimEmail = 'sec_h01_ác@example.test';
  const victimRawEmail = 'Sec_H01_ÁC@Example.Test';
  const attack1 = 'sec_h01_ac@example.test';          // á → a（local part 重音等价）
  const attack2 = 'sec_h01_ác@exämple.test';          // á → a（域名重音等价）
  const victimBEmail = 'sec_h01_straße@example.test';
  const victimBRawEmail = 'Sec_H01_Straße@Example.Test';
  const attackB = 'sec_h01_strasse@example.test';     // ß → ss
  const adminAccent = 'ádmin@aaalife.local';          // 管理员邮箱重音变体

  const victimA = await registerUser({ username: 'sec_h01_victim', emailRaw: victimRawEmail, emailNormalized: victimEmail, nickname: 'H01 受害者 A', password: 'Sec@VictimPass1' });
  const victimB = await registerUser({ username: 'sec_h01_strasse', emailRaw: victimBRawEmail, emailNormalized: victimBEmail, nickname: 'H01 受害者 B', password: 'Sec@VictimPass2' });
  const victimAEmailHex = mysqlOne(`SELECT HEX(email) FROM user WHERE id=${victimA.id}`);
  check('受害者 A 邮箱按 NFKC+lower 规范化后原样存储（含重音，未去重音）',
    victimAEmailHex.toUpperCase() === Buffer.from(victimEmail, 'utf8').toString('hex').toUpperCase(), victimAEmailHex);
  check('受害者 B 的 ß 未被折叠为 ss（utf8mb4_bin 精确保存）',
    Buffer.from(mysqlOne(`SELECT email FROM user WHERE id=${victimB.id}`), 'utf8').toString('hex').toUpperCase() === Buffer.from(victimBEmail, 'utf8').toString('hex').toUpperCase());

  // 4 个等价变体请求 RESET：全部必须是影子码（200 同响应、无 AAALIFE_EMAIL_CODE、不命中用户）
  const attackOffset = logLength();
  const attackEmails = [attack1, attack2, attackB, adminAccent];
  const attackResponses = [];
  for (const email of attackEmails) {
    const res = await api('POST', '/api/auth/email-code', { json: { email, purpose: 'RESET_PASSWORD' } });
    attackResponses.push(res);
    check(`等价/变体邮箱 RESET 请求返回 200 成功响应：${email}`, res.status === 200 && res.data?.code === 0 && res.data?.data?.expiresInSeconds === Number(env.EMAIL_CODE_TTL_SECONDS || 600), brief(res));
  }
  await sleep(350);
  const attackLog = readLogText().slice(attackOffset);
  check('等价重音/变体邮箱 RESET 全部走影子码：日志无 [AAALIFE_EMAIL_CODE]（不向攻击者地址发码）', !attackLog.includes('[AAALIFE_EMAIL_CODE]'), attackLog.slice(0, 240));
  const shadowRows = mysql(`SELECT COUNT(*) FROM email_verification_code WHERE LEFT(email,8) IN ('sec_h01_') AND purpose='RESET_PASSWORD'`);
  check('影子码记录存在（防枚举/冷却行为一致）', Number(shadowRows) >= 3, shadowRows);
  check('数据库不存在重音变体用户（攻击地址未创建账号）',
    mysql(`SELECT COUNT(*) FROM user WHERE LEFT(username,8)='sec_h01_'`) === '2');

  // 受害者 A 立即发起合法 RESET（大小写/重音混写 + 全角兼容字符不会改变身份；应命中并正常发码，不被攻击影子码冷却串扰）
  const victimOffset = logLength();
  let r = await api('POST', '/api/auth/email-code', { json: { email: 'SEC_H01_ÁC@EXAMPLE.TEST', purpose: 'RESET_PASSWORD' } });
  check('受害者合法 RESET 请求 200（未因攻击影子码触发 429 冷却串扰）', r.status === 200 && r.data?.code === 0, brief(r));
  const victimResetCode = await waitForCode(victimEmail, 'RESET_PASSWORD', victimOffset);
  check('受害者合法 RESET 验证码写入日志（收件地址为库中规范化邮箱）', /^\d{6}$/.test(victimResetCode || ''), String(victimResetCode));

  // 等价邮箱注册查重：攻击地址应与受害者是“不同邮箱”（不应 40901），证明唯一性/查重是精确比较
  r = await api('POST', '/api/auth/register', { json: { username: 'sec_h01_attacker', nickname: '攻击者', email: attack1, password: 'Sec@AttackPass1', emailCode: '000000' } });
  checkError('重音等价邮箱注册未被判为重复：进入验码阶段 → 40010（而非 40901）', r, 400, 40010);

  // 用“受害者的真实验证码 + 攻击者等价邮箱”尝试重置：必须 40010，不能命中受害者
  for (const [label, email] of [['无重音 local 变体', attack1], ['重音域名变体', attack2], ['ß→ss 变体', attackB], ['管理员邮箱重音变体', adminAccent]]) {
    const res = await api('POST', '/api/auth/password/reset', { json: { email, emailCode: victimResetCode, newPassword: 'Sec@TakenOver1' } });
    checkError(`H-01 攻击失败：${label} + 受害者真实验证码 → 40010`, res, 400, 40010);
  }
  r = await api('POST', '/api/auth/login', { json: { username: 'sec_h01_victim', password: 'Sec@VictimPass1' } });
  check('攻击尝试后受害者 A 原密码仍可登录（密码未被改）', r.status === 200 && r.data?.data?.user?.username === 'sec_h01_victim', brief(r));
  r = await api('POST', '/api/auth/login', { json: { username: 'sec_h01_strasse', password: 'Sec@VictimPass2' } });
  check('攻击尝试后受害者 B 原密码仍可登录（ß 账号未被 ss 变体命中）', r.status === 200 && r.data?.data?.user?.username === 'sec_h01_strasse', brief(r));
  r = await api('POST', '/api/auth/login', { json: { username: ADMIN_USERNAME, password: ADMIN_PASSWORD } });
  checkError('管理员邮箱重音变体未影响管理员密码：管理员仍 40310', r, 403, 40310);

  // 合法用户自己用规范化邮箱重置 → 成功；验证码仍绑定 user.getEmail()
  r = await api('POST', '/api/auth/password/reset', { json: { email: 'SEC_H01_ÁC@EXAMPLE.TEST', emailCode: victimResetCode, newPassword: 'Sec@VictimNew1' } });
  check('受害者本人用“大小写/重音混写”的合法请求重置 → 200', r.status === 200 && r.data?.code === 0 && r.data?.data === null, brief(r));
  r = await api('POST', '/api/auth/login', { json: { username: 'sec_h01_victim', password: 'Sec@VictimPass1' } });
  checkError('受害者 A 旧密码失效 → 40110', r, 401, 40110);
  r = await api('POST', '/api/auth/login', { json: { username: 'sec_h01_victim', password: 'Sec@VictimNew1' } });
  check('受害者 A 新密码可登录 → 200（合法重置成功）', r.status === 200 && r.data?.data?.user?.username === 'sec_h01_victim', brief(r));
  // 清理 H-01 攻击者可能留下的 REGISTER 验证码/影子码（清理函数在末尾统一执行）
  check('H-01 结束后 sec_h01_* 仍只有 2 个受害者账号', mysql(`SELECT COUNT(*) FROM user WHERE LEFT(username,8)='sec_h01_'`) === '2');

  // ========================================================================== M-02
  section('M-02 · Access Token 版本吊销：退出/改密/重置旧 Access 立即 40102；其他会话凭有效 Refresh 恢复');
  const m02 = await registerUser({ username: 'sec_m02_user', emailRaw: 'sec_m02@example.test', emailNormalized: 'sec_m02@example.test', nickname: 'M02 用户', password: 'Sec@M02Pass1' });
  check('M-02 用户初始 token_version=0', mysqlOne(`SELECT token_version FROM user WHERE id=${m02.id}`) === '0');
  const acc0 = m02.jar.get('access_token');
  const ref0 = m02.jar.get('refresh_token');
  check('M-02 Access JWT 携带 tv=0；Refresh JWT 不带 tv',
    decodeJwt(acc0).payload.tv === 0 && decodeJwt(ref0).payload.tv === undefined,
    JSON.stringify({ tv: decodeJwt(acc0).payload.tv, refreshTv: decodeJwt(ref0).payload.tv }));

  // 旧 token 无 tv claim：按 0 处理；版本不匹配的伪造 tv 必须 40102
  const now = nowSec();
  const legacyAccess = signJwt({ sub: String(m02.id), username: m02.username, role: 'USER', type: 'access', jti: crypto.randomUUID(), iat: now, exp: now + 600 });
  const wrongTvAccess = signJwt({ sub: String(m02.id), username: m02.username, role: 'USER', type: 'access', jti: crypto.randomUUID(), iat: now, exp: now + 600, tv: 99 });
  r = await api('GET', '/api/users/me', { token: legacyAccess });
  check('旧格式 Access（无 tv claim）在 token_version=0 时按 0 处理 → 200', r.status === 200 && r.data?.data?.id === m02.id, brief(r));
  checkError('Access 的 tv 与 DB token_version 不一致（伪造 tv=99）→ 40102', await api('GET', '/api/users/me', { token: wrongTvAccess }), 401, 40102);

  const jar1 = new CookieJar();
  r = await api('POST', '/api/auth/login', { json: { username: m02.username, password: m02.password }, jar: jar1 });
  check('M-02 新建会话 1（登录）→ 200', r.status === 200, brief(r));
  const acc1 = jar1.get('access_token');
  const ref1 = jar1.get('refresh_token');
  const jar2 = new CookieJar();
  r = await api('POST', '/api/auth/login', { json: { username: m02.username, password: m02.password }, jar: jar2 });
  check('M-02 新建会话 2（另一设备登录）→ 200', r.status === 200, brief(r));
  const acc2 = jar2.get('access_token');
  const ref2 = jar2.get('refresh_token');
  check('三个会话的 Access 均可用（版本 0）',
    (await api('GET', '/api/users/me', { token: acc0 })).status === 200
    && (await api('GET', '/api/users/me', { token: acc1 })).status === 200
    && (await api('GET', '/api/users/me', { token: acc2 })).status === 200);

  // ---- logout：仅撤销当前 Refresh，但 token_version 全局 +1
  r = await api('POST', '/api/auth/logout', { jar: jar1 });
  check('会话 1 logout → 200 data=null', r.status === 200 && r.data?.code === 0 && r.data?.data === null, brief(r));
  check('logout 后 DB token_version=1', mysqlOne(`SELECT token_version FROM user WHERE id=${m02.id}`) === '1');
  checkError('logout 后当前会话旧 Access → 40102', await api('GET', '/api/users/me', { token: acc1 }), 401, 40102);
  checkError('logout 后其他会话旧 Access → 40102', await api('GET', '/api/users/me', { token: acc0 }), 401, 40102);
  checkError('logout 后会话 2 旧 Access → 40102', await api('GET', '/api/users/me', { token: acc2 }), 401, 40102);
  checkError('logout 后无 tv 的旧格式 Access → 40102', await api('GET', '/api/users/me', { token: legacyAccess }), 401, 40102);
  checkError('logout 后当前会话旧 Refresh → 40103', await api('POST', '/api/auth/refresh', { cookieHeader: `refresh_token=${ref1}` }), 401, 40103);
  r = await api('GET', '/api/users/me', { jar: m02.jar });
  checkError('旧 access_token Cookie 同样 40102（Cookie 中旧 Access 不绕过版本校验）', r, 401, 40102);
  // 其他会话仍持有有效 Refresh → 刷新拿到新版本 Access 恢复
  r = await api('POST', '/api/auth/refresh', { cookieHeader: `refresh_token=${ref0}` });
  check('其他会话（注册会话）用仍有效的 Refresh 刷新 → 200', r.status === 200 && r.data?.code === 0 && r.data?.data?.user?.id === m02.id, brief(r));
  const acc0b = r.data?.data?.accessToken;
  const ref0b = r.setCookies.find((c) => c.name === 'refresh_token' && c.value)?.value;
  check('刷新签发的新 Access 带最新版本 tv=1（不因版本变化失败）', decodeJwt(acc0b || '').payload.tv === 1 && acc0b !== acc0, JSON.stringify(decodeJwt(acc0b || '{}').payload));
  r = await api('GET', '/api/users/me', { token: acc0b });
  check('刷新恢复后的新 Access 可访问 /users/me → 200', r.status === 200 && r.data?.data?.id === m02.id, brief(r));
  // 幂等：重放已撤销的旧 Refresh 不能再次递增版本（否则会误伤刚恢复的会话）
  r = await api('POST', '/api/auth/logout', { cookieHeader: `refresh_token=${ref1}` });
  check('重放已撤销 Refresh 的 logout 仍幂等 200', r.status === 200 && r.data?.code === 0, brief(r));
  check('重放已撤销 Refresh 不递增 token_version（仍=1）', mysqlOne(`SELECT token_version FROM user WHERE id=${m02.id}`) === '1');
  r = await api('GET', '/api/users/me', { token: acc0b });
  check('恢复后的会话未受重放 logout 影响（仍 200）', r.status === 200, brief(r));

  // ---- changePassword：其它设备仍有效的 Refresh 也被撤销；版本 +1
  r = await api('POST', '/api/auth/password/change', { token: acc0b, json: { oldPassword: 'Sec@M02Pass1', newPassword: 'Sec@M02Pass2' } });
  check('会话 0 修改密码 → 200 data=null', r.status === 200 && r.data?.code === 0 && r.data?.data === null, brief(r));
  check('改密后 DB token_version=2', mysqlOne(`SELECT token_version FROM user WHERE id=${m02.id}`) === '2');
  checkError('改密后当前会话旧 Access → 40102', await api('GET', '/api/users/me', { token: acc0b }), 401, 40102);
  checkError('改密后其他会话（会话 2）旧 Access → 40102', await api('GET', '/api/users/me', { token: acc2 }), 401, 40102);
  checkError('改密后其他会话（会话 2）的 Refresh 已被全部撤销 → 40103', await api('POST', '/api/auth/refresh', { cookieHeader: `refresh_token=${ref2}` }), 401, 40103);
  checkError('改密后刚轮换的 Refresh 也被全部撤销 → 40103', await api('POST', '/api/auth/refresh', { cookieHeader: `refresh_token=${ref0b}` }), 401, 40103);
  checkError('改密后旧密码登录 → 40110', await api('POST', '/api/auth/login', { json: { username: m02.username, password: 'Sec@M02Pass1' } }), 401, 40110);
  const jar3 = new CookieJar();
  r = await api('POST', '/api/auth/login', { json: { username: m02.username, password: 'Sec@M02Pass2' }, jar: jar3 });
  check('改密后新密码登录 → 200，Access tv=2', r.status === 200 && decodeJwt(r.data?.data?.accessToken || '').payload.tv === 2, brief(r));
  const acc3 = jar3.get('access_token');
  const ref3 = jar3.get('refresh_token');
  r = await api('GET', '/api/users/me', { token: acc3 });
  check('改密后新登录 Access 可访问 /users/me', r.status === 200 && r.data?.data?.id === m02.id, brief(r));

  // ---- resetPassword：版本 +1、撤销全部 Refresh、旧 Access 立即 40102
  const resetBefore = logLength();
  r = await api('POST', '/api/auth/email-code', { json: { email: m02.email, purpose: 'RESET_PASSWORD' } });
  check('M-02 重置发码 200', r.status === 200, brief(r));
  const m02ResetCode = await waitForCode(m02.email, 'RESET_PASSWORD', resetBefore);
  check('M-02 重置验证码可从日志取到', /^\d{6}$/.test(m02ResetCode || ''), String(m02ResetCode));
  r = await api('POST', '/api/auth/password/reset', { json: { email: m02.email, emailCode: wrongCode(m02ResetCode), newPassword: 'Sec@M02Pass3' } });
  checkError('M-02 错误重置验证码 → 40010（版本不变）', r, 400, 40010);
  check('错误验证码后 token_version 仍=2', mysqlOne(`SELECT token_version FROM user WHERE id=${m02.id}`) === '2');
  r = await api('POST', '/api/auth/password/reset', { json: { email: m02.email, emailCode: m02ResetCode, newPassword: 'Sec@M02Pass3' } });
  check('M-02 正确验证码重置密码 → 200', r.status === 200 && r.data?.code === 0 && r.data?.data === null, brief(r));
  check('重置后 DB token_version=3', mysqlOne(`SELECT token_version FROM user WHERE id=${m02.id}`) === '3');
  checkError('重置后最近登录的旧 Access → 40102', await api('GET', '/api/users/me', { token: acc3 }), 401, 40102);
  checkError('重置后旧 Refresh 已被撤销 → 40103', await api('POST', '/api/auth/refresh', { cookieHeader: `refresh_token=${ref3}` }), 401, 40103);
  checkError('重置后旧密码登录 → 40110', await api('POST', '/api/auth/login', { json: { username: m02.username, password: 'Sec@M02Pass2' } }), 401, 40110);
  r = await api('POST', '/api/auth/login', { json: { username: m02.username, password: 'Sec@M02Pass3' } });
  check('重置后新密码登录 → 200，Access tv=3', r.status === 200 && decodeJwt(r.data?.data?.accessToken || '').payload.tv === 3, brief(r));
  const accFinal = r.data?.data?.accessToken;
  r = await api('GET', '/api/users/me', { token: accFinal });
  check('重置后新登录 Access 可访问 /users/me', r.status === 200 && r.data?.data?.id === m02.id, brief(r));
  // 第 3 期：管理员 logout 会递增 admin.token_version（与普通用户操作无关）；这里只核对未被本脚本的用户操作回退/改写
  check('其他用户（admin）token_version 未被用户操作影响（≥脚本开始前；仅管理员自身 logout 会递增）',
    Number(mysqlOne(`SELECT token_version FROM user WHERE id=${adminId}`) || 0) >= adminVersionBefore);

  // ========================================================================== M-01
  section('M-01 · multipart 延迟解析 + 容器硬上限：匿名 24MiB 在 401 前不落盘；正常上传不受影响');
  const rules = await api('GET', '/api/meta/upload-rules');
  check('upload-rules 仍按 .env 返回业务上限', rules.status === 200 && rules.data?.data?.imageMaxBytes === Number(env.IMAGE_MAX_BYTES || 52428800) && rules.data?.data?.videoMaxBytes === Number(env.VIDEO_MAX_BYTES || 2147483648), brief(rules));
  const twentyFourMiB = 24 * 1024 * 1024;
  const bigAnon = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), Buffer.alloc(twentyFourMiB - 8, 0x41)]);
  for (const [label, target] of [['/api/users/me/avatar', '/api/users/me/avatar'], ['/api/media', '/api/media']]) {
    const result = await sendAnonymousMultipartSlow(target, bigAnon, `----AAALifeM01${label.includes('avatar') ? 'A' : 'B'}Boundary`);
    const delta = result.peak - result.baseline;
    console.log(`  [INFO] 匿名 24MiB → ${label}: HTTP ${result.status}, 临时目录 baseline=${result.baseline}B peak=${result.peak}B (delta=${delta}B) final=${result.finalBytes}B${result.error ? ', error=' + result.error : ''}`);
    check(`匿名 24MiB multipart ${label} 返回 401 / 40100`, result.status === 401 && result.data?.code === 40100, `HTTP ${result.status} ${String(result.text).slice(0, 120)} err=${result.error}`);
    check(`匿名 24MiB ${label} 在 401 前不落盘：临时目录峰值增量 < 1MiB（实测 ${delta} 字节）`, delta < 1024 * 1024, `baseline=${result.baseline} peak=${result.peak} delta=${delta} final=${result.finalBytes}`);
    check(`匿名 24MiB ${label} 响应为 JSON 错误体（未解析 multipart 泄漏）`, (result.text || '').includes('"code":40100'), String(result.text).slice(0, 160));
  }
  // 普通已登录上传在 resolve-lazily 下仍必须正常（延迟解析只在鉴权通过后触发）
  const m01 = await registerUser({ username: 'sec_m01_user', emailRaw: 'sec_m01@example.test', emailNormalized: 'sec_m01@example.test', nickname: 'M01 用户', password: 'Sec@M01Pass1' });
  const okPng = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), Buffer.from('m01-ok-png-payload-'.repeat(80), 'utf8')]);
  const form = new FormData();
  form.append('file', new Blob([okPng], { type: 'image/png' }), 'm01-ok.png');
  form.append('visibility', 'PUBLIC');
  form.append('title', 'M-01 正常上传');
  r = await api('POST', '/api/media', { form, jar: m01.jar });
  check('已登录普通上传（resolve-lazily 下）→ 200 且 MIME/大小正确', r.status === 200 && r.data?.data?.mimeType === 'image/png' && r.data?.data?.fileSize === okPng.length, brief(r));
  const m01MediaId = r.data?.data?.id;
  const m01Key = mysqlOne(`SELECT storage_key FROM media WHERE id=${m01MediaId}`);
  check('已登录上传真实落盘到 UPLOAD_DIR（multipart 解析正常）', Boolean(m01Key) && fs.existsSync(path.join(UPLOAD_DIR, m01Key)));
  r = await api('DELETE', `/api/media/${m01MediaId}`, { jar: m01.jar });
  check('已登录删除上传素材 → 200', r.status === 200 && r.data?.data?.id === m01MediaId, brief(r));
  check('临时目录在匿名请求后无残留大文件', dirStats(TEMP_DIR).files === 0 || dirStats(TEMP_DIR).maxFile < 1024 * 1024, JSON.stringify(dirStats(TEMP_DIR)));

  // ========================================================================== cleanup
  section('清理与最终核对');
  const secIds = [victimA.id, victimB.id, m02.id, m01.id].filter(Boolean);
  cleanupSecurityData();
  check('sec_* 测试用户/媒体/Refresh/验证码/好友关系全部清理',
    mysql(`SELECT COUNT(*) FROM user WHERE LEFT(username,8) IN (${PREFIX_SQL})`) === '0'
    && mysql(`SELECT COUNT(*) FROM media WHERE user_id IN (${secIds.join(',')})`) === '0'
    && mysql(`SELECT COUNT(*) FROM user_refresh_token WHERE user_id IN (${secIds.join(',')})`) === '0'
    && mysql(`SELECT COUNT(*) FROM email_verification_code WHERE LEFT(email,7) IN ${EMAIL_PREFIX_SQL}`) === '0');
  check('测试用户上传目录已删除', secIds.every((id) => !fs.existsSync(path.join(UPLOAD_DIR, String(id)))));
  check('管理员保留且 token_version 未回退（≥脚本开始前；第 3 期 admin logout 只增不减）',
    mysqlOne(`SELECT COUNT(*) FROM user WHERE role='ADMIN'`) === '1'
    && Number(mysqlOne(`SELECT token_version FROM user WHERE id=${adminId}`) || 0) >= adminVersionBefore);

  console.log(`\n================ 结果 ================`);
  console.log(`PASS=${state.pass}  FAIL=${state.fail}  sections=${new Set(state.failures.map((f) => f.split(']')[0])).size}`);
  if (state.fail > 0) { console.log('失败项：'); state.failures.forEach((f) => console.log(' - ' + f)); }
  return state.fail === 0;
}

let exitCode = 1;
try {
  exitCode = (await main()) ? 0 : 1;
} catch (err) {
  console.error('\n[SECURITY-REGRESSION] 脚本异常终止：', err?.stack || err);
  try { cleanupSecurityData(); console.error('[SECURITY-REGRESSION] 已尝试清理 sec_* 测试数据'); } catch (e) { console.error('清理失败：', e?.message || e); }
  exitCode = 1;
}
process.exit(exitCode);
