// ============================================================================
// 半亩 第 1 期后端 · 端到端冒烟测试（真实 HTTP + MySQL + 日志验证码 + 磁盘文件）
//
// 用法（先启动后端，默认 8080；日志在 backend/logs/aaalife-backend.log）：
//   node scripts/smoke-test.mjs
//   node scripts/smoke-test.mjs --base-url http://127.0.0.1:8080 --log-file logs/aaalife-backend.log
//
// 说明：
// - 仅在本地开发实例运行：会创建 smoke_alice / smoke_bob / smoke_carol 等测试用户，
//   写入好友关系（第 1 期无好友接口，直接写 friend_relation 以验证 FRIENDS 权限），
//   结束后（即使失败）自动清理这些测试用户、验证码、好友关系、媒体记录和上传目录。
// - 依赖本机 mysql 客户端（默认 D:\MySQL\mysql-8.0.30-winx64\...\mysql.exe，可用 SMOKE_MYSQL 覆盖）。
// - 不修改 .env；配置从仓库根 .env 读取。
// ============================================================================
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const scriptDir = path.dirname(fileURLToPath(import.meta.url));
const backendDir = path.resolve(scriptDir, '..');
const repoDir = path.resolve(backendDir, '..');

function argv(name, fallback) {
  const index = process.argv.indexOf('--' + name);
  return index >= 0 && process.argv[index + 1] ? process.argv[index + 1] : fallback;
}
const BASE = argv('base-url', process.env.SMOKE_BASE_URL || 'http://127.0.0.1:8080').replace(/\/+$/, '');
const LOG_FILE = path.resolve(argv('log-file', process.env.SMOKE_LOG_FILE || path.join(backendDir, 'logs', 'aaalife-backend.log')));
const MYSQL = process.env.SMOKE_MYSQL || 'D:\\MySQL\\mysql-8.0.30-winx64\\mysql-8.0.30-winx64\\bin\\mysql.exe';

function parseEnvFile(file) {
  const result = {};
  for (const line of fs.readFileSync(file, 'utf8').split(/\r?\n/)) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith('#')) continue;
    const eq = trimmed.indexOf('=');
    if (eq < 0) continue;
    result[trimmed.slice(0, eq).trim()] = trimmed.slice(eq + 1).trim();
  }
  return result;
}
const env = parseEnvFile(path.join(repoDir, '.env'));
const DB = (() => {
  const match = (env.DB_URL || '').match(/^jdbc:mysql:\/\/([^:/?]+):(\d+)\/([^?]+)/);
  if (!match) throw new Error('无法从 .env 的 DB_URL 解析数据库连接');
  return { host: match[1], port: match[2], database: match[3], user: env.DB_USERNAME, password: env.DB_PASSWORD };
})();
const UPLOAD_DIR = path.resolve(backendDir, env.UPLOAD_DIR || './uploads');
const ACCESS_TTL = Number(env.JWT_ACCESS_TTL_SECONDS || 1800);
const REFRESH_TTL = Number(env.JWT_REFRESH_TTL_SECONDS || 604800);
// 第 4 期新默认：图片 20MiB / 视频 1GiB（仍以本地 .env 为准）
const IMAGE_MAX = Number(env.IMAGE_MAX_BYTES || 20971520);
const ORIGIN = (env.CORS_ALLOWED_ORIGINS || '').split(',').map((s) => s.trim()).filter(Boolean)[0] || 'http://localhost:5173';

// ---------------------------------------------------------------------------- tiny test harness
const state = { passed: 0, failed: 0, failures: [], sections: [] };
let currentSection = '';
function section(title) {
  currentSection = title;
  state.sections.push(title);
  console.log(`\n=== ${title} ===`);
}
function check(name, condition, detail = '') {
  if (condition) {
    state.passed += 1;
    console.log(`  [PASS] ${name}`);
  } else {
    state.failed += 1;
    state.failures.push(`[${currentSection}] ${name}${detail ? ' :: ' + detail : ''}`);
    console.log(`  [FAIL] ${name}${detail ? ' :: ' + detail : ''}`);
  }
}
function brief(r) {
  return `HTTP ${r.status} ${String(r.text || '').slice(0, 200).replace(/\s+/g, ' ')}`;
}
function fieldError(r, field) {
  return r?.data?.data?.fieldErrors?.[field];
}
function checkError(name, r, expectedStatus, expectedCode, requiredFields = []) {
  const shapeOk = r.data && typeof r.data === 'object' && typeof r.data.code === 'number'
    && typeof r.data.message === 'string' && 'data' in r.data;
  check(`${name} → HTTP ${expectedStatus} / code ${expectedCode}，统一错误体`,
    r.status === expectedStatus && r.data?.code === expectedCode && shapeOk, brief(r));
  for (const field of requiredFields) {
    check(`${name} → data.fieldErrors.${field}`, typeof fieldError(r, field) === 'string' && fieldError(r, field).length > 0,
      JSON.stringify(r.data?.data?.fieldErrors ?? null));
  }
  return r.data;
}
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// ---------------------------------------------------------------------------- MySQL helpers
function mysql(sql) {
  let out;
  try {
    out = execFileSync(MYSQL, [
      `--host=${DB.host}`, `--port=${DB.port}`, `--user=${DB.user}`, `--password=${DB.password}`,
      '--default-character-set=utf8mb4', `--database=${DB.database}`, '--batch', '--raw', '--skip-column-names',
      '--connect-timeout=5', '-e', sql,
    ], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });
  } catch (err) {
    throw new Error(`mysql 调用失败: ${err.message}\n${(err.stderr || '').toString().slice(0, 300)}`);
  }
  return out.trim();
}
function mysqlOne(sql) {
  const out = mysql(sql);
  return out ? out.split(/\r?\n/)[0].split('\t')[0] : '';
}

function cleanupTestData() {
  let ids = [];
  try {
    const out = mysql("SELECT id FROM user WHERE username LIKE 'smoke\\_%' OR username LIKE 'probe\\_%'");
    ids = out ? out.split(/\r?\n/).filter(Boolean).map(Number) : [];
  } catch (err) {
    console.error('清理前查询用户失败：', err.message);
    return ids;
  }
  for (const id of ids) {
    const dir = path.resolve(UPLOAD_DIR, String(id));
    if (dir.startsWith(UPLOAD_DIR + path.sep)) {
      fs.rmSync(dir, { recursive: true, force: true });
    }
  }
  mysql(`
    DELETE m FROM media m JOIN user u ON m.user_id = u.id
      WHERE u.username LIKE 'smoke\\_%' OR u.username LIKE 'probe\\_%';
    DELETE FROM friend_relation
      WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'smoke\\_%' OR username LIKE 'probe\\_%')
         OR friend_id IN (SELECT id FROM user WHERE username LIKE 'smoke\\_%' OR username LIKE 'probe\\_%');
    DELETE FROM user_refresh_token
      WHERE user_id IN (SELECT id FROM user WHERE username LIKE 'smoke\\_%' OR username LIKE 'probe\\_%');
    DELETE FROM email_verification_code
      WHERE email LIKE 'smoke\\_%@example.test' OR email LIKE 'probe\\_%@example.test';
    DELETE FROM user WHERE (username LIKE 'smoke\\_%' OR username LIKE 'probe\\_%') AND role = 'USER';
  `);
  // 防枚举测试会为管理员邮箱落一条 RESET_PASSWORD 影子码（不发信）；它不属于 smoke_ 邮箱，单独清理
  const adminEmailForCleanup = (env.ADMIN_EMAIL || '').trim().toLowerCase().replace(/'/g, "''");
  if (adminEmailForCleanup) {
    mysql(`DELETE FROM email_verification_code WHERE email = '${adminEmailForCleanup}' AND purpose = 'RESET_PASSWORD'`);
  }
  return ids;
}

// ---------------------------------------------------------------------------- log / email code helpers
function readLogText() {
  try {
    return fs.readFileSync(LOG_FILE, 'utf8');
  } catch {
    return '';
  }
}
function logLength() {
  return readLogText().length;
}
async function waitForCode(email, purpose, offset) {
  const escaped = email.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const pattern = new RegExp(`\\[AAALIFE_EMAIL_CODE\\] purpose=${purpose} email=${escaped} code=(\\d{6})`);
  const deadline = Date.now() + 8000;
  while (Date.now() < deadline) {
    const appended = readLogText().slice(offset);
    const match = appended.match(pattern);
    if (match) return match[1];
    await sleep(80);
  }
  return null;
}
function logHasCodeFor(email, offset) {
  const escaped = email.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  return new RegExp(`\\[AAALIFE_EMAIL_CODE\\][^\\n]*email=${escaped} `).test(readLogText().slice(offset));
}
function wrongCode(code) {
  const next = (Number(code) + 123457) % 1000000;
  const candidate = String(next).padStart(6, '0');
  return candidate === code ? '000000' : candidate;
}

// ---------------------------------------------------------------------------- cookies / HTTP helpers
function parseSetCookies(headers) {
  const rawList = typeof headers.getSetCookie === 'function' ? headers.getSetCookie() : [];
  return rawList.map((raw) => {
    const parts = raw.split(';').map((s) => s.trim()).filter(Boolean);
    const nameValue = parts.shift() || '';
    const eq = nameValue.indexOf('=');
    const attrs = {};
    for (const part of parts) {
      const i = part.indexOf('=');
      const key = (i >= 0 ? part.slice(0, i) : part).trim().toLowerCase();
      attrs[key] = i >= 0 ? part.slice(i + 1).trim() : true;
    }
    return { raw, name: nameValue.slice(0, eq), value: nameValue.slice(eq + 1), attrs };
  });
}
class CookieJar {
  constructor() {
    this.map = new Map();
  }
  headerFor(pathname) {
    const pairs = [];
    for (const [name, cookie] of this.map) {
      const p = cookie.attrs.path || '/';
      if (pathname === p || pathname.startsWith(p.endsWith('/') ? p : p + '/')) {
        pairs.push(`${name}=${cookie.value}`);
      }
    }
    return pairs.join('; ');
  }
  update(setCookies) {
    for (const cookie of setCookies) {
      const maxAge = Number(cookie.attrs['max-age']);
      if (!cookie.value || (Number.isFinite(maxAge) && maxAge <= 0)) this.map.delete(cookie.name);
      else this.map.set(cookie.name, cookie);
    }
  }
  get(name) {
    return this.map.get(name)?.value;
  }
  clone() {
    const copy = new CookieJar();
    for (const [k, v] of this.map) copy.map.set(k, v);
    return copy;
  }
}

async function api(method, pathname, opts = {}) {
  const headers = { ...(opts.headers || {}) };
  if (opts.token) headers.Authorization = `Bearer ${opts.token}`;
  if (opts.jar) {
    const cookie = opts.jar.headerFor(pathname);
    if (cookie) headers.Cookie = cookie;
  }
  if (opts.cookieHeader !== undefined && opts.cookieHeader !== null) headers.Cookie = opts.cookieHeader;
  let body;
  if (opts.json !== undefined) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(opts.json);
  } else if (opts.raw !== undefined) {
    headers['Content-Type'] = headers['Content-Type'] || 'application/json';
    body = opts.raw;
  } else if (opts.form !== undefined) {
    body = opts.form;
  }
  const res = await fetch(BASE + pathname, { method, headers, body, redirect: 'manual' });
  const buf = Buffer.from(await res.arrayBuffer());
  const setCookies = parseSetCookies(res.headers);
  if (opts.jar) opts.jar.update(setCookies);
  const text = buf.toString('utf8');
  let data = null;
  const ct = res.headers.get('content-type') || '';
  if (ct.includes('json') && text) {
    try { data = JSON.parse(text); } catch { /* 保留 text 供失败信息 */ }
  }
  return { status: res.status, headers: res.headers, buf, text, data, setCookies, ct };
}

// ---------------------------------------------------------------------------- JWT helpers (for expired/invalid/admin cases)
const b64url = (value) => Buffer.from(value).toString('base64url');
function signJwt(payload) {
  const header = b64url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
  const body = b64url(JSON.stringify(payload));
  const sig = crypto.createHmac('sha256', Buffer.from(env.JWT_SECRET, 'utf8')).update(`${header}.${body}`).digest('base64url');
  return `${header}.${body}.${sig}`;
}
function decodeJwt(token) {
  const [h, p] = token.split('.');
  return {
    header: JSON.parse(Buffer.from(h, 'base64url').toString('utf8')),
    payload: JSON.parse(Buffer.from(p, 'base64url').toString('utf8')),
  };
}
function nowSec() {
  return Math.floor(Date.now() / 1000);
}

// ---------------------------------------------------------------------------- upload fixtures (magic bytes are what the backend validates)
function sequenceBuffer(length, seed = 1) {
  const buf = Buffer.alloc(length);
  for (let i = 0; i < length; i += 1) buf[i] = (i * 31 + seed * 17 + (i >> 8)) & 0xff;
  return buf;
}
const pngBuf = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), sequenceBuffer(6000, 1)]);
const jpegBuf = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10]), sequenceBuffer(4500, 2), Buffer.from([0xff, 0xd9])]);
const gifBuf = Buffer.concat([Buffer.from('GIF89a', 'ascii'), sequenceBuffer(1200, 3)]);
const mp4Buf = Buffer.concat([Buffer.from([0x00, 0x00, 0x00, 0x18]), Buffer.from('ftypisom', 'ascii'),
  Buffer.from([0x00, 0x00, 0x02, 0x00]), Buffer.from('isommp42', 'ascii'), sequenceBuffer(9000, 4)]);
const webmBuf = Buffer.concat([Buffer.from([0x1a, 0x45, 0xdf, 0xa3]), sequenceBuffer(2500, 5)]);
const avatarPng1 = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), sequenceBuffer(1500, 11)]);
const avatarPng2 = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), sequenceBuffer(1800, 12)]);

function uploadForm({ file, filename, type, visibility, title, description, extra }) {
  const form = new FormData();
  if (file !== undefined) {
    form.append('file', new Blob([file], { type: type ?? '' }), filename ?? 'upload.bin');
  }
  if (visibility !== undefined) form.append('visibility', visibility);
  if (title !== undefined) form.append('title', title);
  if (description !== undefined) form.append('description', description);
  if (extra) {
    for (const [key, value] of Object.entries(extra)) form.append(key, value);
  }
  return form;
}

function assertCookie(r, name, expectedPath, expectedMaxAge, label) {
  const cookie = r.setCookies.find((c) => c.name === name);
  check(`${label}：Set-Cookie ${name} 存在`, Boolean(cookie), r.setCookies.map((c) => c.raw).join(' | ').slice(0, 400));
  if (!cookie) return;
  check(`${label}：${name} Path=${expectedPath}`, cookie.attrs.path === expectedPath, cookie.raw);
  check(`${label}：${name} HttpOnly + SameSite=Lax`, cookie.attrs.httponly === true && String(cookie.attrs.samesite).toLowerCase() === 'lax', cookie.raw);
  if (expectedMaxAge !== null) {
    check(`${label}：${name} Max-Age=${expectedMaxAge}`, cookie.attrs['max-age'] === String(expectedMaxAge), cookie.raw);
  }
  const shouldSecure = String(env.COOKIE_SECURE).toLowerCase() === 'true';
  check(`${label}：${name} Secure=${shouldSecure}`, (cookie.attrs.secure === true) === shouldSecure, cookie.raw);
  check(`${label}：${name} 为非空 JWT`, cookie.value.split('.').length === 3, cookie.value.slice(0, 24));
}
function assertCleared(r, label) {
  for (const [name, p] of [['access_token', '/api'], ['refresh_token', '/api/auth']]) {
    const cookie = r.setCookies.find((c) => c.name === name);
    check(`${label}：清除 ${name}（Max-Age=0, Path=${p}）`,
      Boolean(cookie) && cookie.attrs['max-age'] === '0' && cookie.attrs.path === p && cookie.value === '',
      r.setCookies.map((c) => c.raw).join(' | ').slice(0, 300));
  }
}

// ============================================================================ main
async function main() {
  section('0. 环境与清理');
  check('后端日志文件可读', fs.existsSync(LOG_FILE), LOG_FILE);
  check('上传根目录存在', fs.existsSync(UPLOAD_DIR), UPLOAD_DIR);
  const leftover = cleanupTestData();
  console.log(`  清理了 ${leftover.length} 个上次遗留测试用户`);
  const adminId = Number(mysqlOne("SELECT id FROM user WHERE role='ADMIN' LIMIT 1") || 0);
  const adminUsername = mysqlOne("SELECT username FROM user WHERE role='ADMIN' LIMIT 1") || (env.ADMIN_USERNAME || '').toLowerCase();
  check('数据库中已由 AdminInitializer 初始化唯一管理员', adminId > 0, `adminId=${adminId} username=${adminUsername}`);
  check('管理员用户名与 .env ADMIN_USERNAME 一致', adminUsername === String(env.ADMIN_USERNAME || '').toLowerCase(), `${adminUsername} vs ${env.ADMIN_USERNAME}`);

  // -------------------------------------------------------------------------- 1. 公开接口 / 基线错误
  section('1. 公开接口、错误结构与游客基线');
  let r = await api('GET', '/api/meta/upload-rules');
  check('GET /api/meta/upload-rules 成功 200', r.status === 200 && r.data?.code === 0 && r.data?.message === 'ok', brief(r));
  const rules = r.data?.data ?? {};
  check('upload-rules.imageExtensions 顺序与值',
    JSON.stringify(rules.imageExtensions) === JSON.stringify(['jpg', 'jpeg', 'png', 'gif', 'webp']), JSON.stringify(rules.imageExtensions));
  // 第 4b 期：视频扩展名白名单加入 mov（video/quicktime）
  check('upload-rules.videoExtensions', JSON.stringify(rules.videoExtensions) === JSON.stringify(['mp4', 'webm', 'mov']));
  check('upload-rules 上限来自 .env（IMAGE/VIDEO/MAX_BATCH）',
    rules.imageMaxBytes === Number(env.IMAGE_MAX_BYTES || 20971520)
    && rules.videoMaxBytes === Number(env.VIDEO_MAX_BYTES || 1073741824)
    && rules.maxBatchCount === Number(env.MAX_BATCH_COUNT || 20),
    JSON.stringify({ imageMaxBytes: rules.imageMaxBytes, videoMaxBytes: rules.videoMaxBytes, maxBatchCount: rules.maxBatchCount }));
  check('upload-rules.accept', rules.accept === 'image/jpeg,image/png,image/gif,image/webp,video/mp4,video/webm,video/quicktime', rules.accept);

  // CORS
  r = await api('OPTIONS', '/api/auth/login', {
    headers: { Origin: ORIGIN, 'Access-Control-Request-Method': 'POST', 'Access-Control-Request-Headers': 'content-type', Authorization: 'Bearer invalid.ignored.by.cors' },
  });
  check('CORS 预检（允许 Origin + 无效 Authorization 也不受影响）→ 200', r.status === 200, brief(r));
  check('CORS 预检回显 Access-Control-Allow-Origin', r.headers.get('access-control-allow-origin') === ORIGIN, String(r.headers.get('access-control-allow-origin')));
  check('CORS 预检 Allow-Credentials=true', r.headers.get('access-control-allow-credentials') === 'true');
  check('CORS 预检允许 POST', (r.headers.get('access-control-allow-methods') || '').toUpperCase().includes('POST'), String(r.headers.get('access-control-allow-methods')));
  r = await api('GET', '/api/meta/upload-rules', { headers: { Origin: ORIGIN } });
  check('CORS 实际请求带 Access-Control-Allow-Origin', r.headers.get('access-control-allow-origin') === ORIGIN && r.headers.get('access-control-allow-credentials') === 'true');
  r = await api('OPTIONS', '/api/auth/login', { headers: { Origin: 'http://evil.example', 'Access-Control-Request-Method': 'POST' } });
  check('CORS 拒绝未在白名单的 Origin（无 ACAO）', r.status === 403 && !r.headers.get('access-control-allow-origin'), `${r.status} ${r.headers.get('access-control-allow-origin')}`);
  r = await api('GET', '/api/meta/upload-rules', { headers: { Origin: 'http://evil.example' } });
  check('CORS 非白名单 Origin 的实际请求被拒（403，无 ACAO）', r.status === 403 && !r.headers.get('access-control-allow-origin'), `${r.status} ${r.headers.get('access-control-allow-origin')}`);

  // 游客 / 错误码
  checkError('游客 GET /api/users/me', await api('GET', '/api/users/me'), 401, 40100);
  checkError('游客 POST /api/media', await api('POST', '/api/media', { form: uploadForm({ file: pngBuf, filename: 'guest.png', type: 'image/png', visibility: 'PUBLIC' }) }), 401, 40100);
  checkError('游客 PATCH /api/media/1', await api('PATCH', '/api/media/1', { json: { title: 'x', description: '', visibility: 'PUBLIC' } }), 401, 40100);
  checkError('游客 DELETE /api/media/1', await api('DELETE', '/api/media/1'), 401, 40100);
  checkError('游客 POST /api/users/me/avatar', await api('POST', '/api/users/me/avatar', { form: uploadForm({ file: pngBuf, filename: 'a.png', type: 'image/png' }) }), 401, 40100);
  checkError('游客 POST /api/auth/password/change', await api('POST', '/api/auth/password/change', { json: { oldPassword: 'x', newPassword: '12345678' } }), 401, 40100);
  checkError('不存在的用户主页', await api('GET', '/api/users/no_such_user_xyz'), 404, 40401);
  checkError('不存在的用户素材列表', await api('GET', '/api/users/no_such_user_xyz/media'), 404, 40401);
  checkError('管理员用户名不通过公开主页暴露', await api('GET', `/api/users/${adminUsername}`), 404, 40401);
  checkError('管理员用户名素材列表 40401', await api('GET', `/api/users/${adminUsername}/media`), 404, 40401);
  checkError('管理员头像 40401', await api('GET', `/api/users/${adminUsername}/avatar`), 404, 40401);
  checkError('不存在的素材详情', await api('GET', '/api/media/99999999'), 404, 40402);
  checkError('不存在的素材 stream', await api('GET', '/api/media/99999999/stream'), 404, 40402);
  checkError('不存在的素材 download', await api('GET', '/api/media/99999999/download'), 404, 40402);
  const notFound = await api('GET', '/api/definitely-not-an-endpoint');
  checkError('未知 /api 路由统一 JSON 404（不泄露 Whitelabel/路径）', notFound, 404, 40405);
  check('未知路由响应不含堆栈/磁盘路径', !notFound.text.includes('Exception') && !notFound.text.includes('F:\\\\') && !notFound.text.includes('/uploads'));
  checkError('错误方法 → 405 / 40500', await api('POST', '/api/meta/upload-rules', { json: {} }), 405, 40500);
  r = await api('POST', '/api/auth/login', { raw: '{bad json' });
  checkError('畸形 JSON → 400 / 40000', r, 400, 40000);
  check('40000 响应不回显解析器堆栈', !r.text.includes('JsonParseException') && !r.text.includes('at com.'));

  // 保留词 / 字段校验（未注册邮箱即可，业务校验早于验码）
  section('2. 入参校验与保留词');
  const reservedBodies = [
    ['admin', 'admin', 'admin@example.test'],
    ['Me', 'me', 'me@example.test'],
    ['root', 'root', 'root@example.test'],
    ['system', 'system', 'system@example.test'],
    ['administrator', 'administrator', 'administrator@example.test'],
  ];
  for (const [rawUsername, , email] of reservedBodies) {
    r = await api('POST', '/api/auth/register', { json: { username: rawUsername, nickname: '测试', email, password: 'Smoke@Pass123', emailCode: '123456' } });
    checkError(`保留词 "${rawUsername}" 不可注册 → 40001 username`, r, 400, 40001, ['username']);
  }
  r = await api('POST', '/api/auth/register', { json: { username: 'ab', nickname: '测试', email: 'short@example.test', password: 'Smoke@Pass123', emailCode: '123456' } });
  checkError('用户名过短 → 40001 username', r, 400, 40001, ['username']);
  r = await api('POST', '/api/auth/register', { json: { username: 'bad-name', nickname: '测试', email: 'badname@example.test', password: 'Smoke@Pass123', emailCode: '123456' } });
  checkError('用户名非法字符 → 40001 username', r, 400, 40001, ['username']);
  r = await api('POST', '/api/auth/register', { json: { username: 'smoke_nick', nickname: '   ', email: 'nick@example.test', password: 'Smoke@Pass123', emailCode: '123456' } });
  checkError('昵称空白 → 40001 nickname', r, 400, 40001, ['nickname']);
  r = await api('POST', '/api/auth/register', { json: { username: 'smoke_email', nickname: '测试', email: 'not-an-email', password: 'Smoke@Pass123', emailCode: '123456' } });
  checkError('邮箱格式非法 → 40001 email', r, 400, 40001, ['email']);
  r = await api('POST', '/api/auth/register', { json: { username: 'smoke_pw', nickname: '测试', email: 'pw@example.test', password: 'short', emailCode: '123456' } });
  checkError('密码长度不足 → 40001 password', r, 400, 40001, ['password']);
  check('密码错误信息符合契约示例：密码长度需为 8-32 位', fieldError(r, 'password') === '密码长度需为 8-32 位', String(fieldError(r, 'password')));
  r = await api('POST', '/api/auth/register', { json: { username: 'smoke_code', nickname: '测试', email: 'code@example.test', password: 'Smoke@Pass123', emailCode: '12345' } });
  checkError('验证码非 6 位数字 → 40001 emailCode', r, 400, 40001, ['emailCode']);
  r = await api('POST', '/api/auth/register', { json: { username: 'smoke_code2', nickname: '测试', email: 'code2@example.test', password: 'Smoke@Pass123' } });
  checkError('缺少 emailCode → 40001 emailCode', r, 400, 40001, ['emailCode']);
  r = await api('POST', '/api/auth/email-code', { json: { email: 'not-an-email', purpose: 'REGISTER' } });
  checkError('发码邮箱非法 → 40001 email', r, 400, 40001, ['email']);
  r = await api('POST', '/api/auth/email-code', { json: { email: 'x@example.test', purpose: 'SOMETHING' } });
  checkError('发码 purpose 非法 → 40001 purpose', r, 400, 40001, ['purpose']);
  r = await api('POST', '/api/auth/login', { json: { username: '', password: '' } });
  checkError('登录空参数 → 40001', r, 400, 40001, ['username', 'password']);
  r = await api('PATCH', '/api/users/me', { json: {} });
  checkError('游客 PATCH /users/me → 40100（早于校验）', r, 401, 40100);

  // -------------------------------------------------------------------------- 3. 注册 Alice / Bob / Carol
  section('3. 邮箱验证码与注册（Alice）');
  const aliceEmail = 'smoke_alice@example.test';
  let offset = logLength();
  r = await api('POST', '/api/auth/email-code', { json: { email: aliceEmail, purpose: 'REGISTER' } });
  check('REGISTER 发码 200', r.status === 200 && r.data?.code === 0, brief(r));
  check('发码响应 data={expiresInSeconds:600,cooldownSeconds:60}',
    r.data?.data?.expiresInSeconds === Number(env.EMAIL_CODE_TTL_SECONDS || 600) && r.data?.data?.cooldownSeconds === Number(env.EMAIL_CODE_COOLDOWN_SECONDS || 60),
    JSON.stringify(r.data?.data));
  check('发码响应不包含验证码（生产不得回传）', !('code' in (r.data?.data || {})) && !/\b\d{6}\b/.test(JSON.stringify(r.data?.data || {})), JSON.stringify(r.data?.data));
  r = await api('POST', '/api/auth/email-code', { json: { email: aliceEmail, purpose: 'REGISTER' } });
  checkError('60 秒冷却内重发 → 429 / 42900', r, 429, 42900);
  check('429 data.retryAfterSeconds 在 1..60', Number.isInteger(r.data?.data?.retryAfterSeconds) && r.data.data.retryAfterSeconds >= 1 && r.data.data.retryAfterSeconds <= 60, JSON.stringify(r.data?.data));
  check('429 带 Retry-After 头', Number(r.headers.get('retry-after')) >= 1, String(r.headers.get('retry-after')));
  const aliceCode = await waitForCode(aliceEmail, 'REGISTER', offset);
  check('SMTP_ENABLED=false 时验证码打印到后端日志（AAALIFE_EMAIL_CODE）', /^\d{6}$/.test(aliceCode || ''), String(aliceCode));
  r = await api('POST', '/api/auth/register', { json: { username: 'smoke_alice', nickname: '  爱丽丝  ', email: 'Smoke_Alice@Example.Test', password: 'Smoke@Pass123', emailCode: wrongCode(aliceCode) } });
  checkError('错误验证码注册 → 400 / 40010', r, 400, 40010);
  const aliceJar = new CookieJar();
  r = await api('POST', '/api/auth/register', {
    json: { username: 'smoke_alice', nickname: '  爱丽丝  ', email: 'Smoke_Alice@Example.Test', password: 'Smoke@Pass123', emailCode: aliceCode, role: 'ADMIN', username2: 'x' },
    jar: aliceJar,
  });
  check('注册成功 200（邮箱转小写、用户名保留大小写、昵称去空白；忽略多余 role 字段）', r.status === 200 && r.data?.code === 0, brief(r));
  check('注册响应 tokenType=Bearer、expiresIn=1800、accessToken 为 JWT',
    r.data?.data?.tokenType === 'Bearer' && r.data?.data?.expiresIn === ACCESS_TTL && r.data?.data?.accessToken?.split('.').length === 3, JSON.stringify({ tokenType: r.data?.data?.tokenType, expiresIn: r.data?.data?.expiresIn }));
  check('注册响应不返回 Refresh Token 明文', !JSON.stringify(r.data?.data || {}).includes('refreshToken') && !JSON.stringify(r.data?.data || {}).includes(aliceJar.get('refresh_token')), 'response contains no refresh token');
  assertCookie(r, 'access_token', '/api', ACCESS_TTL, '注册');
  assertCookie(r, 'refresh_token', '/api/auth', REFRESH_TTL, '注册');
  const alice = { id: r.data?.data?.user?.id, username: 'smoke_alice', email: aliceEmail, password: 'Smoke@Pass123', jar: aliceJar, raw: r.data?.data };
  check('注册返回 UserPrivateVO（username 保留注册大小写、email 小写、nickname 去空白、role USER、avatarUrl null）',
    alice.raw?.user?.username === 'smoke_alice' && alice.raw?.user?.email === aliceEmail
    && alice.raw?.user?.nickname === '爱丽丝' && alice.raw?.user?.role === 'USER' && alice.raw?.user?.avatarUrl === null
    && alice.raw?.user?.homepagePath === '/u/smoke_alice' && typeof alice.id === 'number',
    JSON.stringify(alice.raw?.user));
  check('createdAt 格式 yyyy-MM-dd HH:mm:ss', /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/.test(alice.raw?.user?.createdAt || ''), alice.raw?.user?.createdAt);
  check('响应 Content-Type 为 application/json', (r.ct || '').includes('application/json'), r.ct);

  // JWT payload 与 access cookie 鉴权
  let aliceAccess = aliceJar.get('access_token');
  const aliceRefresh = aliceJar.get('refresh_token');
  const accessPayload = decodeJwt(aliceAccess);
  const refreshPayload = decodeJwt(aliceRefresh);
  check('Access JWT header alg=HS256', accessPayload.header.alg === 'HS256', JSON.stringify(accessPayload.header));
  check('Access JWT 载荷含 sub/username/role/type/jti/iat/exp',
    accessPayload.payload.sub === String(alice.id) && accessPayload.payload.username === 'smoke_alice'
    && accessPayload.payload.role === 'USER' && accessPayload.payload.type === 'access'
    && typeof accessPayload.payload.jti === 'string' && accessPayload.payload.jti.length > 0
    && Number.isInteger(accessPayload.payload.iat) && Number.isInteger(accessPayload.payload.exp),
    JSON.stringify(accessPayload.payload));
  check('Access JWT 有效期 1800 秒', accessPayload.payload.exp - accessPayload.payload.iat === ACCESS_TTL, String(accessPayload.payload.exp - accessPayload.payload.iat));
  check('Access JWT 含 tv=token_version（M-02，初始 0）；Refresh JWT 不带 tv',
    accessPayload.payload.tv === 0 && refreshPayload.payload.tv === undefined,
    JSON.stringify({ accessTv: accessPayload.payload.tv, refreshTv: refreshPayload.payload.tv }));
  check('Refresh JWT type=refresh 且有效期 604800 秒',
    refreshPayload.payload.type === 'refresh' && refreshPayload.payload.exp - refreshPayload.payload.iat === REFRESH_TTL, JSON.stringify(refreshPayload.payload));
  check('Access/Refresh 的 jti 不同', accessPayload.payload.jti !== refreshPayload.payload.jti);
  r = await api('GET', '/api/users/me', { jar: alice.jar });
  check('仅凭 HttpOnly access_token Cookie 访问 /api/users/me → 200', r.status === 200 && r.data?.data?.username === 'smoke_alice', brief(r));
  r = await api('GET', '/api/users/me', { token: aliceAccess });
  check('Authorization: Bearer 访问 /api/users/me → 200', r.status === 200 && r.data?.data?.id === alice.id, brief(r));
  r = await api('GET', '/api/users/me', { jar: alice.jar, headers: { Authorization: 'Bearer invalid.token.value' } });
  checkError('Authorization 头优先于 Cookie（无效 Bearer 覆盖有效 Cookie）', r, 401, 40102);
  r = await api('GET', '/api/users/me', { jar: alice.jar });
  check('上述 401 不影响 Cookie 中的有效登录态', r.status === 200 && r.data?.data?.id === alice.id, brief(r));

  // 查重顺序：先查重再验码
  r = await api('POST', '/api/auth/register', { json: { username: 'smoke_other', nickname: '测试', email: aliceEmail, password: 'Smoke@Pass123', emailCode: '000000' } });
  checkError('注册：邮箱已存在（即使验证码无效也先 40901）→ 409 / 40901', r, 409, 40901);
  r = await api('POST', '/api/auth/register', { json: { username: 'smoke_alice', nickname: '测试', email: 'smoke_other@example.test', password: 'Smoke@Pass123', emailCode: '000000' } });
  checkError('注册：用户名已存在（先查重）→ 409 / 40900', r, 409, 40900);
  r = await api('POST', '/api/auth/register', { json: { username: 'SMOKE_ALICE', nickname: '测试', email: 'smoke_other2@example.test', password: 'Smoke@Pass123', emailCode: '000000' } });
  checkError('用户名查重大小写不敏感 → 40900', r, 409, 40900);
  r = await api('POST', '/api/auth/email-code', { json: { email: 'SMOKE_ALICE@EXAMPLE.TEST', purpose: 'REGISTER' } });
  checkError('REGISTER：已注册邮箱（大小写不敏感）→ 40901', r, 409, 40901);
  r = await api('POST', '/api/auth/email-code', { json: { email: String(env.ADMIN_EMAIL || '').toUpperCase(), purpose: 'REGISTER' } });
  if (env.ADMIN_EMAIL) checkError('REGISTER：管理员邮箱也拒绝 → 40901', r, 409, 40901);

  async function registerUser({ rawUsername, username, nickname, email, password }) {
    const before = logLength();
    const send = await api('POST', '/api/auth/email-code', { json: { email, purpose: 'REGISTER' } });
    check(`${username} 发送注册验证码 200`, send.status === 200 && send.data?.code === 0, brief(send));
    const code = await waitForCode(email, 'REGISTER', before);
    check(`${username} 从日志取到验证码`, /^\d{6}$/.test(code || ''), String(code));
    const jar = new CookieJar();
    const reg = await api('POST', '/api/auth/register', { json: { username: rawUsername, nickname, email, password, emailCode: code }, jar });
    check(`${username} 注册成功 200`, reg.status === 200 && reg.data?.code === 0, brief(reg));
    return { id: reg.data?.data?.user?.id, username, email, password, jar, code };
  }
  section('4. 注册 Bob / Carol / Dave（含重复邮箱/管理员邮箱）');
  const bob = await registerUser({ rawUsername: 'smoke_bob', username: 'smoke_bob', nickname: '鲍勃', email: 'smoke_bob@example.test', password: 'Smoke@Pass123' });
  const carol = await registerUser({ rawUsername: 'smoke_carol', username: 'smoke_carol', nickname: '卡罗尔', email: 'smoke_carol@example.test', password: 'Smoke@Pass123' });
  check('三个测试用户 id 互不相同', new Set([alice.id, bob.id, carol.id]).size === 3, `${alice.id},${bob.id},${carol.id}`);
  check('数据库 role 均为 USER（注册传入 role=ADMIN 不生效）', mysql(`SELECT COUNT(*) FROM user WHERE id IN (${alice.id},${bob.id},${carol.id}) AND role='USER'`) === '3');
  check('数据库 password_hash 为 BCrypt 且不含明文', mysql(`SELECT COUNT(*) FROM user WHERE id=${alice.id} AND password_hash LIKE '$2a$%' AND password_hash <> 'Smoke@Pass123'`) === '1');
  r = await api('GET', '/api/users/smoke_alice');
  check('游客看公开主页 200，isSelf=false isFriend=false，不含 email/role',
    r.status === 200 && r.data?.data?.isSelf === false && r.data?.data?.isFriend === false
    && !('email' in r.data.data) && !('role' in r.data.data), brief(r));
  check('公开主页字段齐全（id/username/nickname/bio/avatarUrl/createdAt/homepagePath）',
    r.data?.data?.id === alice.id && r.data?.data?.nickname === '爱丽丝' && r.data?.data?.homepagePath === '/u/smoke_alice'
    && r.data?.data?.createdAt && 'avatarUrl' in r.data.data, JSON.stringify(r.data?.data));
  r = await api('GET', '/api/users/SMOKE_ALICE', { token: aliceAccess });
  check('公开主页用户名大小写不敏感 + 本人 isSelf=true isFriend=false', r.status === 200 && r.data?.data?.isSelf === true && r.data?.data?.isFriend === false, brief(r));
  r = await api('GET', '/api/users/smoke_bob', { token: aliceAccess });
  check('非好友看他人主页 isSelf=false isFriend=false（不含 email）', r.status === 200 && r.data?.data?.isSelf === false && r.data?.data?.isFriend === false && !('email' in r.data.data), brief(r));

  // -------------------------------------------------------------------------- 5. 登录 / 刷新 / 退出
  section('5. 登录、JWT 失效细分、刷新轮换与退出');
  r = await api('POST', '/api/auth/login', { json: { username: 'smoke_alice', password: 'WrongPass123' } });
  checkError('错误密码登录 → 401 / 40110', r, 401, 40110);
  r = await api('POST', '/api/auth/login', { json: { username: 'no_such_user', password: 'WrongPass123' } });
  checkError('不存在用户登录统一 → 40110', r, 401, 40110);
  r = await api('POST', '/api/auth/login', { json: { username: String(env.ADMIN_USERNAME || 'admin'), password: String(env.ADMIN_PASSWORD || '') } });
  checkError('管理员走普通登录入口 → 403 / 40310', r, 403, 40310);
  r = await api('POST', '/api/auth/login', { json: { username: String(env.ADMIN_USERNAME || 'admin'), password: 'WrongAdminPass1' } });
  checkError('管理员用户名+错误密码 → 40110（先验密码不泄露管理员身份）', r, 401, 40110);

  const loginJar = new CookieJar();
  r = await api('POST', '/api/auth/login', { json: { username: 'SMOKE_ALICE', password: 'Smoke@Pass123' }, jar: loginJar, headers: { Authorization: 'Bearer stale.garbage.token' } });
  check('登录成功（用户名大小写不敏感；/api/auth/login 忽略旧 Authorization）→ 200', r.status === 200 && r.data?.data?.user?.username === 'smoke_alice', brief(r));
  assertCookie(r, 'access_token', '/api', ACCESS_TTL, '登录');
  assertCookie(r, 'refresh_token', '/api/auth', REFRESH_TTL, '登录');
  check('登录响应的 accessToken 与 Cookie 中一致', r.data?.data?.accessToken === loginJar.get('access_token'));
  alice.jar = loginJar; // 之后主流程用登录得到的会话

  // 过期 / 无效 token（用 .env 密钥按 HS256 真实签发，验证 40101/40102 区分）
  const now = nowSec();
  const expiredAccess = signJwt({ sub: String(alice.id), username: 'smoke_alice', role: 'USER', type: 'access', jti: crypto.randomUUID(), iat: now - ACCESS_TTL - 60, exp: now - 60 });
  const expiredRefresh = signJwt({ sub: String(alice.id), username: 'smoke_alice', role: 'USER', type: 'refresh', jti: crypto.randomUUID(), iat: now - REFRESH_TTL - 60, exp: now - 60 });
  checkError('过期 Access Token 访问 /users/me → 40101', await api('GET', '/api/users/me', { token: expiredAccess }), 401, 40101);
  checkError('过期 Access Token 访问公开接口也 40101', await api('GET', '/api/meta/upload-rules', { token: expiredAccess }), 401, 40101);
  checkError('篡改 Access Token → 40102', await api('GET', '/api/users/me', { token: aliceAccess + 'x' }), 401, 40102);
  checkError('随机串 Bearer → 40102', await api('GET', '/api/users/me', { token: 'not-a-jwt' }), 401, 40102);
  checkError('Refresh Token 冒充 Access 访问 → 40102', await api('GET', '/api/users/me', { token: aliceRefresh }), 401, 40102);
  checkError('过期 Refresh Token 刷新 → 40103', await api('POST', '/api/auth/refresh', { cookieHeader: `refresh_token=${expiredRefresh}` }), 401, 40103);
  r = await api('POST', '/api/auth/refresh', { cookieHeader: `refresh_token=${expiredRefresh}` });
  assertCleared(r, '刷新失败');
  checkError('缺少 Refresh Cookie 刷新 → 40103', await api('POST', '/api/auth/refresh', { cookieHeader: null }), 401, 40103);
  checkError('无 Cookie 刷新（undefined header）→ 40103', await api('POST', '/api/auth/refresh'), 401, 40103);
  r = await api('POST', '/api/auth/login', { json: { username: 'smoke_alice', password: 'Smoke@Pass123' }, headers: { Authorization: `Bearer ${expiredAccess}` } });
  check('登录端点不因过期 Authorization 报错（/api/auth 公开端点）→ 200', r.status === 200 && r.data?.code === 0, brief(r));

  // 刷新轮换（独立会话）
  const rotJar = new CookieJar();
  r = await api('POST', '/api/auth/login', { json: { username: 'smoke_alice', password: 'Smoke@Pass123' }, jar: rotJar });
  check('为轮换测试新建登录会话', r.status === 200, brief(r));
  const oldRotAccess = rotJar.get('access_token');
  const oldRotRefresh = rotJar.get('refresh_token');
  r = await api('POST', '/api/auth/refresh', { jar: rotJar });
  check('POST /api/auth/refresh（仅 Refresh Cookie）→ 200 新 AuthResult', r.status === 200 && r.data?.code === 0 && r.data?.data?.user?.username === 'smoke_alice', brief(r));
  const newRotAccess = rotJar.get('access_token');
  const newRotRefresh = rotJar.get('refresh_token');
  check('刷新后 Access/Refresh 均轮换（新旧不同）', newRotAccess !== oldRotAccess && newRotRefresh !== oldRotRefresh && newRotRefresh !== oldRotRefresh);
  assertCookie(r, 'access_token', '/api', ACCESS_TTL, '刷新');
  assertCookie(r, 'refresh_token', '/api/auth', REFRESH_TTL, '刷新');
  r = await api('GET', '/api/users/me', { jar: rotJar });
  check('轮换后的新 Cookie 可访问 /api/users/me', r.status === 200 && r.data?.data?.id === alice.id, brief(r));
  r = await api('POST', '/api/auth/refresh', { cookieHeader: `refresh_token=${oldRotRefresh}` });
  checkError('旧 Refresh Token 重放（已轮换撤销）→ 40103', r, 401, 40103);
  assertCleared(r, '旧 Refresh 重放');
  r = await api('POST', '/api/auth/refresh', { cookieHeader: `refresh_token=${newRotAccess}` });
  checkError('用 Access Token 冒充 Refresh Cookie → 40103', r, 401, 40103);
  r = await api('POST', '/api/auth/refresh', { cookieHeader: `refresh_token=${newRotRefresh}x` });
  checkError('篡改 Refresh Token → 40103', r, 401, 40103);
  r = await api('GET', '/api/users/me', { token: `Bearer ${newRotAccess}`.replace('Bearer ', '') });
  check('新 Access 仍可用', r.status === 200 && r.data?.data?.id === alice.id, brief(r));

  // 退出
  const preLogoutRefresh = rotJar.get('refresh_token');
  r = await api('POST', '/api/auth/logout', { jar: rotJar });
  check('POST /api/auth/logout → 200 data=null（幂等）', r.status === 200 && r.data?.code === 0 && r.data?.data === null, brief(r));
  assertCleared(r, '退出');
  r = await api('POST', '/api/auth/refresh', { cookieHeader: `refresh_token=${preLogoutRefresh}` });
  checkError('退出后 Refresh Token 已撤销 → 40103', r, 401, 40103);
  // M-02：logout 递增 token_version，当前设备及其他会话的所有旧 Access 立即 40102
  checkError('M-02：退出后当前会话旧 Access → 401 / 40102', await api('GET', '/api/users/me', { token: newRotAccess }), 401, 40102);
  checkError('M-02：退出后其他会话旧 Access → 401 / 40102', await api('GET', '/api/users/me', { token: aliceAccess }), 401, 40102);
  check('DB token_version 递增（Alice 退出后=1）', mysql(`SELECT token_version FROM user WHERE id=${alice.id}`) === '1', mysql(`SELECT token_version FROM user WHERE id=${alice.id}`));
  r = await api('POST', '/api/auth/logout');
  check('无 Cookie 再次 logout 仍 200（幂等）', r.status === 200 && r.data?.code === 0, brief(r));
  r = await api('POST', '/api/auth/logout', { headers: { Authorization: `Bearer ${expiredAccess}`, Cookie: 'refresh_token=bad.token.value' } });
  check('logout 不要求 Access Token（即使携带过期 Authorization 也 200）', r.status === 200 && r.data?.code === 0, brief(r));
  check('无效/缺失 Refresh 的幂等 logout 不递增 token_version', mysql(`SELECT token_version FROM user WHERE id=${alice.id}`) === '1');
  // 注意：rotJar 已清空，之后不用它
  // M-02：logout 后旧 Access 全部失效；重新登录拿到最新 token_version 的 Access，供后续主流程使用
  const freshAfterLogoutJar = new CookieJar();
  r = await api('POST', '/api/auth/login', { json: { username: 'smoke_alice', password: 'Smoke@Pass123' }, jar: freshAfterLogoutJar });
  check('退出后重新登录 → 200，新 Access tv=最新版本 1',
    r.status === 200 && decodeJwt(r.data?.data?.accessToken || '').payload.tv === 1, brief(r));
  alice.jar = freshAfterLogoutJar;
  aliceAccess = freshAfterLogoutJar.get('access_token');
  r = await api('GET', '/api/users/me', { token: aliceAccess });
  check('退出后重新登录的新 Access 可访问 /users/me', r.status === 200 && r.data?.data?.id === alice.id, brief(r));

  // 登录后修改资料
  section('6. 个人资料与头像');
  r = await api('PATCH', '/api/users/me', { json: { nickname: '  新昵称  ', bio: '记录生活' }, jar: alice.jar });
  check('PATCH /users/me 修改 nickname/bio → 200，nickname 去空白', r.status === 200 && r.data?.data?.nickname === '新昵称' && r.data?.data?.bio === '记录生活', brief(r));
  r = await api('PATCH', '/api/users/me', { json: { bio: '' }, jar: alice.jar });
  check('仅更新 bio 为空串 → 200，nickname 保持', r.status === 200 && r.data?.data?.bio === '' && r.data?.data?.nickname === '新昵称', brief(r));
  r = await api('PATCH', '/api/users/me', { json: {}, jar: alice.jar });
  checkError('PATCH /users/me 空对象 → 40001（至少一项）', r, 400, 40001);
  r = await api('PATCH', '/api/users/me', { json: { nickname: '   ' }, jar: alice.jar });
  checkError('PATCH /users/me 空白昵称 → 40001 nickname', r, 400, 40001, ['nickname']);
  r = await api('PATCH', '/api/users/me', { json: { nickname: 'x'.repeat(31) }, jar: alice.jar });
  checkError('PATCH /users/me 昵称 31 字符 → 40001 nickname', r, 400, 40001, ['nickname']);
  r = await api('PATCH', '/api/users/me', { json: { bio: 'x'.repeat(501) }, jar: alice.jar });
  checkError('PATCH /users/me bio 501 字符 → 40001 bio', r, 400, 40001, ['bio']);
  r = await api('PATCH', '/api/users/me', { json: { bio: '记录生活', email: 'hacked@example.test', role: 'ADMIN', username: 'hacked', password: 'Hacked@12345' }, jar: alice.jar });
  check('PATCH /users/me 不接受的字段（email/role/username/password）被忽略', r.status === 200 && r.data?.data?.nickname === '新昵称'
    && r.data?.data?.email === aliceEmail && r.data?.data?.role === 'USER' && r.data?.data?.username === 'smoke_alice', brief(r));
  r = await api('GET', '/api/users/me', { jar: alice.jar });
  check('资料持久化（GET /users/me）', r.status === 200 && r.data?.data?.nickname === '新昵称' && r.data?.data?.bio === '记录生活', brief(r));

  // 头像
  r = await api('GET', '/api/users/smoke_alice/avatar');
  checkError('未设置头像时 GET avatar → 404（JSON，不泄露路径）', r, 404, 40403);
  r = await api('GET', '/api/users/smoke_carol/avatar');
  checkError('他人未设置头像 → 404', r, 404, 40403);
  r = await api('GET', '/api/users/smoke_alice', { jar: alice.jar });
  check('头像设置前 avatarUrl=null', r.data?.data?.avatarUrl === null, JSON.stringify(r.data?.data?.avatarUrl));
  r = await api('POST', '/api/users/me/avatar', { form: uploadForm({ file: pngBuf, filename: 'avatar.png', type: 'image/png' }), jar: alice.jar });
  check('上传头像（PNG）→ 200 UserPrivateVO，avatarUrl 带 ?v= 版本', r.status === 200 && /^\/api\/users\/smoke_alice\/avatar\?v=[0-9a-f]{8}$/.test(r.data?.data?.avatarUrl || ''), brief(r));
  const avatarUrl1 = r.data?.data?.avatarUrl;
  const avatarPath1 = mysqlOne(`SELECT avatar_path FROM user WHERE id=${alice.id}`);
  check('头像存储路径为 {userId}/avatars/{uuid}.png', new RegExp(`^${alice.id}/avatars/[0-9a-f]{32}\\.png$`).test(avatarPath1), avatarPath1);
  check('头像文件真实存在于 UPLOAD_DIR 下', fs.existsSync(path.join(UPLOAD_DIR, avatarPath1)), path.join(UPLOAD_DIR, avatarPath1));
  r = await api('GET', `/api/users/smoke_alice/avatar?v=whatever`);
  check('GET 公开头像 200 image/png + Cache-Control: no-cache + nosniff', r.status === 200 && r.ct === 'image/png' && r.headers.get('cache-control') === 'no-cache' && r.headers.get('x-content-type-options') === 'nosniff', `${r.status} ${r.ct} ${r.headers.get('cache-control')}`);
  check('公开头像内容与上传字节一致', r.buf.equals(pngBuf), `${r.buf.length} vs ${pngBuf.length}`);
  r = await api('POST', '/api/users/me/avatar', { form: uploadForm({ file: avatarPng2, filename: 'avatar2.png', type: 'image/png' }), jar: alice.jar });
  check('更换头像 → 200，avatarUrl 版本变化', r.status === 200 && /^\/api\/users\/smoke_alice\/avatar\?v=[0-9a-f]{8}$/.test(r.data?.data?.avatarUrl || '') && r.data?.data?.avatarUrl !== avatarUrl1, brief(r));
  const avatarUrl2 = r.data?.data?.avatarUrl;
  const avatarPath2 = mysqlOne(`SELECT avatar_path FROM user WHERE id=${alice.id}`);
  check('换头像后旧文件已删除、新文件存在、仅剩 1 个头像文件', avatarPath2 !== avatarPath1 && !fs.existsSync(path.join(UPLOAD_DIR, avatarPath1)) && fs.existsSync(path.join(UPLOAD_DIR, avatarPath2))
    && fs.readdirSync(path.join(UPLOAD_DIR, String(alice.id), 'avatars')).length === 1, `${avatarPath1} -> ${avatarPath2}`);
  r = await api('GET', '/api/users/smoke_alice/avatar');
  check('更换后头像流内容为新头像', r.status === 200 && r.buf.equals(avatarPng2));
  r = await api('GET', avatarUrl2);
  check('avatarUrl 可直接作为 URL 使用（?v= 生效）', r.status === 200 && r.buf.equals(avatarPng2), brief(r));

  // 头像校验
  r = await api('POST', '/api/users/me/avatar', { form: uploadForm({ file: mp4Buf, filename: 'avatar.mp4', type: 'video/mp4' }), jar: alice.jar });
  checkError('头像仅允许图片：mp4 → 41500', r, 415, 41500);
  r = await api('POST', '/api/users/me/avatar', { form: uploadForm({ file: fakePng(), filename: 'fake.png', type: 'image/png' }), jar: alice.jar });
  checkError('头像伪造 PNG（魔数不符）→ 41500', r, 415, 41500);
  r = await api('POST', '/api/users/me/avatar', { form: uploadForm({ file: pngBuf, filename: 'avatar.jpg', type: 'image/jpeg' }), jar: alice.jar });
  checkError('头像扩展名/MIME/魔数不一致 → 41500', r, 415, 41500);
  r = await api('POST', '/api/users/me/avatar', { form: uploadForm({ file: pngBuf, filename: 'avatar.png', type: 'video/mp4' }), jar: alice.jar });
  checkError('头像声明 MIME 与扩展名不一致 → 41500', r, 415, 41500);
  r = await api('POST', '/api/users/me/avatar', { form: uploadForm({ visibility: 'PUBLIC' }), jar: alice.jar });
  checkError('头像缺 file 字段 → 40001 fieldErrors.file', r, 400, 40001, ['file']);
  r = await api('POST', '/api/users/me/avatar', { form: uploadForm({ file: Buffer.alloc(0), filename: 'empty.png', type: 'image/png' }), jar: alice.jar });
  checkError('头像空文件 → 40001 file', r, 400, 40001, ['file']);
  r = await api('POST', '/api/users/me/avatar', { form: uploadForm({ file: pngBuf, filename: 'a.png', type: 'image/png' }), token: aliceAccess });
  check('Bearer 方式上传头像 → 200', r.status === 200, brief(r));
  // 这次 Bearer 上传再次更换了头像（第 3 个头像），后续 MaterialVO.owner.avatarUrl 以最新值为准
  const latestAvatarUrl = r.data?.data?.avatarUrl;
  check('Bearer 上传后头像版本再次变化', typeof latestAvatarUrl === 'string' && latestAvatarUrl !== avatarUrl2 && r.data?.data?.avatarUrl !== null);

  // -------------------------------------------------------------------------- 7. 上传与校验
  section('7. 素材上传（图片/视频）与文件校验');
  const uploadAsAlice = async (form) => api('POST', '/api/media', { form, jar: alice.jar });

  let rr = await uploadAsAlice(uploadForm({ file: pngBuf, filename: '海边 风景.png', type: 'image/png', visibility: 'PUBLIC', description: '三亚 vacation' }));
  check('上传 PUBLIC 图片（未填 title）→ 200，默认取文件名去扩展名', rr.status === 200 && rr.data?.data?.title === '海边 风景', brief(rr));
  const imgPublic = rr.data?.data ?? {};
  check('图片 VO：mediaType=IMAGE、mimeType=image/png、originalName 保留中文原名、fileSize 正确',
    imgPublic.mediaType === 'IMAGE' && imgPublic.mimeType === 'image/png' && imgPublic.originalName === '海边 风景.png' && imgPublic.fileSize === pngBuf.length && imgPublic.visibility === 'PUBLIC',
    JSON.stringify(imgPublic));
  check('VO owner 含 id/username/nickname/avatarUrl，streamUrl/downloadUrl 为 API 路径',
    imgPublic.owner?.id === alice.id && imgPublic.owner?.username === 'smoke_alice' && imgPublic.owner?.nickname === '新昵称'
    && imgPublic.owner?.avatarUrl === latestAvatarUrl && imgPublic.streamUrl === `/api/media/${imgPublic.id}/stream` && imgPublic.downloadUrl === `/api/media/${imgPublic.id}/download`,
    JSON.stringify(imgPublic));
  check('VO 不暴露 storage_key/avatar_path/磁盘路径', !rr.text.includes('storage_key') && !rr.text.includes('storageKey') && !rr.text.includes('avatarPath') && !rr.text.includes('F:/AAALife-dev') && !rr.text.includes('F:\\\\AAALife-dev'), rr.text.slice(0, 400));
  const imgPublicKey = mysqlOne(`SELECT storage_key FROM media WHERE id=${imgPublic.id}`);
  check('数据库 storage_key={userId}/{uuid}.png（与用户输入无关）', new RegExp(`^${alice.id}/[0-9a-f]{32}\\.png$`).test(imgPublicKey), imgPublicKey);
  check('文件真实落盘到 UPLOAD_DIR/{storage_key}', fs.existsSync(path.join(UPLOAD_DIR, imgPublicKey)) && fs.statSync(path.join(UPLOAD_DIR, imgPublicKey)).size === pngBuf.length);
  check('图片 createdAt/updatedAt 格式正确', /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/.test(imgPublic.createdAt || '') && imgPublic.createdAt === imgPublic.updatedAt, `${imgPublic.createdAt} / ${imgPublic.updatedAt}`);

  rr = await uploadAsAlice(uploadForm({ file: mp4Buf, filename: 'clip.mp4', type: 'video/mp4', visibility: 'FRIENDS', title: '朋友视频', description: '只有好友可见' }));
  check('上传 FRIENDS 视频（MP4 ftyp）→ 200', rr.status === 200 && rr.data?.data?.mediaType === 'VIDEO' && rr.data?.data?.mimeType === 'video/mp4' && rr.data?.data?.visibility === 'FRIENDS' && rr.data?.data?.title === '朋友视频', brief(rr));
  const videoFriends = rr.data?.data ?? {};

  rr = await uploadAsAlice(uploadForm({ file: jpegBuf, filename: 'secret.JPG', type: 'image/jpeg', visibility: 'PRIVATE', title: '私密照片', description: '' }));
  check('上传 PRIVATE JPEG（扩展名大写 .JPG）→ 200，入库标准 MIME image/jpeg、存储扩展名小写', rr.status === 200 && rr.data?.data?.mimeType === 'image/jpeg' && rr.data?.data?.visibility === 'PRIVATE' && rr.data?.data?.originalName === 'secret.JPG', brief(rr));
  const imgPrivate = rr.data?.data ?? {};
  const imgPrivateKey = mysqlOne(`SELECT storage_key FROM media WHERE id=${imgPrivate.id}`);
  check('大写 .JPG 存储扩展名规范为 .jpg', imgPrivateKey.endsWith('.jpg'), imgPrivateKey);

  rr = await uploadAsAlice(uploadForm({ file: gifBuf, filename: 'anim.gif', type: 'image/gif', visibility: 'PUBLIC', title: 'GIF 动图', description: '动图' }));
  check('上传 PUBLIC GIF → 200', rr.status === 200 && rr.data?.data?.mimeType === 'image/gif', brief(rr));
  const gifPublic = rr.data?.data ?? {};
  rr = await uploadAsAlice(uploadForm({ file: webmBuf, filename: 'web.webm', type: 'video/webm', visibility: 'PUBLIC', title: 'WebM 视频', description: '短视频' }));
  check('上传 PUBLIC WebM（EBML 魔数）→ 200', rr.status === 200 && rr.data?.data?.mimeType === 'video/webm' && rr.data?.data?.mediaType === 'VIDEO', brief(rr));
  const webmPublic = rr.data?.data ?? {};

  // 空/错/越权校验
  rr = await uploadAsAlice(uploadForm({ file: pngBuf, filename: 'x.png', type: 'image/png', visibility: 'PUBLIC', title: '   ' }));
  check('title 为纯空白时按未填处理，默认取文件名', rr.status === 200 && rr.data?.data?.title === 'x', brief(rr));
  const octetPublic = rr.data?.data ?? {};
  check('声明的 MIME 为 application/octet-stream 时允许（按扩展名标准 MIME 入库）', octetPublic.mimeType === 'image/png', JSON.stringify(octetPublic));
  rr = await uploadAsAlice(uploadForm({ file: pngBuf, filename: 'octet2.png', type: 'application/octet-stream', visibility: 'PUBLIC' }));
  check('Content-Type 明确为 application/octet-stream 也允许 → 200', rr.status === 200 && rr.data?.data?.mimeType === 'image/png', brief(rr));
  const octet2 = rr.data?.data ?? {};

  const validationCases = [
    ['缺少 visibility', { file: pngBuf, filename: 'a.png', type: 'image/png' }, 'visibility'],
    ['visibility 非法值', { file: pngBuf, filename: 'a.png', type: 'image/png', visibility: 'SECRET' }, 'visibility'],
    ['title 101 字符', { file: pngBuf, filename: 'a.png', type: 'image/png', visibility: 'PUBLIC', title: 'x'.repeat(101) }, 'title'],
    ['description 501 字符', { file: pngBuf, filename: 'a.png', type: 'image/png', visibility: 'PUBLIC', description: 'x'.repeat(501) }, 'description'],
    ['空文件', { file: Buffer.alloc(0), filename: 'empty.png', type: 'image/png', visibility: 'PUBLIC' }, 'file'],
    ['缺少 file 字段', { visibility: 'PUBLIC' }, 'file'],
    ['不支持扩展名 .txt', { file: Buffer.from('hello'), filename: 'note.txt', type: 'text/plain', visibility: 'PUBLIC' }, null],
    ['扩展名白名单外 .svg', { file: Buffer.from('<svg></svg>'), filename: 'x.svg', type: 'image/svg+xml', visibility: 'PUBLIC' }, null],
    ['伪造 PNG（魔数不符）', { file: fakePng(), filename: 'fake.png', type: 'image/png', visibility: 'PUBLIC' }, null],
    ['扩展名/MIME 与 PNG 魔数不符（.jpg 声明 image/jpeg）', { file: pngBuf, filename: 'x.jpg', type: 'image/jpeg', visibility: 'PUBLIC' }, null],
    ['声明 MIME 与扩展名不符（.jpg 声明 image/png）', { file: pngBuf, filename: 'x.jpg', type: 'image/png', visibility: 'PUBLIC' }, null],
    ['MP4 魔数不符（.mp4 用 PNG 内容）', { file: pngBuf, filename: 'x.mp4', type: 'video/mp4', visibility: 'PUBLIC' }, null],
    ['WebM 魔数不符（.webm 用 GIF 内容）', { file: gifBuf, filename: 'x.webm', type: 'video/webm', visibility: 'PUBLIC' }, null],
  ];
  for (const [label, spec, field] of validationCases) {
    const form = uploadForm(spec);
    const res = await uploadAsAlice(form);
    if (field) {
      checkError(`上传校验：${label} → 40001 ${field}`, res, 400, 40001, [field]);
    } else {
      checkError(`上传校验：${label} → 41500`, res, 415, 41500);
    }
  }
  // 多文件单请求应拒绝
  const multiFileForm = uploadForm({ file: pngBuf, filename: 'a.png', type: 'image/png', visibility: 'PUBLIC' });
  multiFileForm.append('file', new Blob([pngBuf], { type: 'image/png' }), 'b.png');
  rr = await uploadAsAlice(multiFileForm);
  checkError('一次上传多个 file part → 40001 file', rr, 400, 40001, ['file']);
  // 扩展名不支持但声明 MIME 合法
  rr = await uploadAsAlice(uploadForm({ file: pngBuf, filename: 'noext', type: 'image/png', visibility: 'PUBLIC' }));
  checkError('无扩展名 → 41500', rr, 415, 41500);
  // 无声明 Content-Type（空）
  rr = await uploadAsAlice(uploadForm({ file: pngBuf, filename: 'noctype.png', visibility: 'PUBLIC' }));
  check('未声明 Content-Type 但魔数/扩展名正确 → 200（按标准 MIME 入库）', rr.status === 200 && rr.data?.data?.mimeType === 'image/png', brief(rr));
  const noctype = rr.data?.data ?? {};
  // 2MiB 图片：证明 Spring multipart 层允许超过容器默认 1MB 的上传（业务层仍按 IMAGE_MAX_BYTES 限制）
  const twoMiB = 2 * 1024 * 1024;
  const bigOkBuf = Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), sequenceBuffer(twoMiB - 8, 21)]);
  rr = await uploadAsAlice(uploadForm({ file: bigOkBuf, filename: 'big-ok-2MiB.png', type: 'image/png', visibility: 'PUBLIC', title: '2MiB 大图' }));
  check('2MiB 图片（> 容器默认 1MB）→ 200，multipart 层允许大文件', rr.status === 200 && rr.data?.data?.fileSize === twoMiB, brief(rr));
  const bigOk = rr.data?.data ?? {};

  // 清理这几条额外上传（保留 5 条主素材），同时验证删除
  const extras = [octetPublic, octet2, noctype, bigOk];
  const extraKeys = extras.map((m) => mysqlOne(`SELECT storage_key FROM media WHERE id=${m.id}`)).filter(Boolean);
  check('额外上传的 4 条素材各有独立 storage_key 且文件存在', extraKeys.length === 4 && extraKeys.every((key) => fs.existsSync(path.join(UPLOAD_DIR, key))), JSON.stringify(extraKeys));
  for (const extra of extras) {
    const del = await api('DELETE', `/api/media/${extra.id}`, { jar: alice.jar });
    check(`清理额外素材 #${extra.id} → 200 {id}`, del.status === 200 && del.data?.data?.id === extra.id, brief(del));
  }
  check('额外素材 DB 行已删除、磁盘文件已清理', mysql(`SELECT COUNT(*) FROM media WHERE id IN (${extras.map((m) => m.id).join(',')})`) === '0'
    && extraKeys.every((key) => !fs.existsSync(path.join(UPLOAD_DIR, key))));

  // 413：真实 IMAGE_MAX_BYTES+1 上传（第 4 期默认 20MiB+1；以本地 .env 为准）
  section('8. 文件大小上限（41300）');
  const filesBeforeBig = listMediaFileKeys(alice.id);
  const big = Buffer.alloc(IMAGE_MAX + 1);
  Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]).copy(big, 0);
  const tBig = Date.now();
  rr = await uploadAsAlice(uploadForm({ file: big, filename: 'too-big.png', type: 'image/png', visibility: 'PUBLIC', title: '超大图片' }));
  checkError('图片 IMAGE_MAX_BYTES+1（第 4 期默认 20MiB+1）→ 413 / 41300', rr, 413, 41300);
  check('超限图片未入库、未落盘（uploads 文件集合不变）', mysql(`SELECT COUNT(*) FROM media WHERE user_id=${alice.id}`) === '5'
    && JSON.stringify(listMediaFileKeys(alice.id)) === JSON.stringify(filesBeforeBig), `${Date.now() - tBig}ms`);
  console.log(`  (IMAGE_MAX_BYTES+1 上传耗时 ${Date.now() - tBig}ms)`);

  // -------------------------------------------------------------------------- 9. 列表 / 三档权限 / 矩阵
  section('9. 主页素材列表：三档可见性过滤、类型筛选、排序、分页、参数校验');
  const ids = (res) => (res.data?.data?.items || []).map((m) => m.id);
  const setEq = (a, b) => JSON.stringify([...a].sort((x, y) => x - y)) === JSON.stringify([...b].sort((x, y) => x - y));
  const allIds = [imgPublic.id, videoFriends.id, imgPrivate.id, gifPublic.id, webmPublic.id];
  const publicIds = [imgPublic.id, gifPublic.id, webmPublic.id];
  const friendIds = [imgPublic.id, videoFriends.id, gifPublic.id, webmPublic.id];

  r = await api('GET', '/api/users/smoke_alice/media');
  check('游客列表只含 PUBLIC（3 条）', r.status === 200 && r.data?.data?.total === 3 && setEq(ids(r), publicIds) && r.data?.data?.page === 1 && r.data?.data?.size === 12 && r.data?.data?.totalPages === 1, JSON.stringify({ total: r.data?.data?.total, ids: ids(r) }));
  r = await api('GET', '/api/users/smoke_alice/media', { token: carol.jar.get('access_token') });
  check('非好友 Carol 列表只含 PUBLIC（3 条）', r.status === 200 && setEq(ids(r), publicIds) && r.data?.data?.total === 3);
  r = await api('GET', '/api/users/smoke_alice/media', { token: bob.jar.get('access_token') });
  check('建立好友关系前 Bob 列表只含 PUBLIC（3 条）', r.status === 200 && setEq(ids(r), publicIds) && r.data?.data?.total === 3);
  r = await api('GET', '/api/users/smoke_alice', { token: bob.jar.get('access_token') });
  check('建立好友关系前 Bob 看 Alice isFriend=false', r.data?.data?.isFriend === false);
  r = await api('GET', '/api/users/smoke_alice/media', { jar: alice.jar });
  check('本人列表含全部三档（5 条）', r.status === 200 && r.data?.data?.total === 5 && setEq(ids(r), allIds), JSON.stringify(ids(r)));

  // 写入好友关系（第 1 期无好友接口，直接写 friend_relation 双向两行，模拟第 2 期已成立）
  mysql(`INSERT INTO friend_relation (user_id, friend_id, created_at) VALUES (${bob.id}, ${alice.id}, NOW()), (${alice.id}, ${bob.id}, NOW())`);
  r = await api('GET', '/api/users/smoke_alice', { token: bob.jar.get('access_token') });
  check('好友关系成立后 Bob 看 Alice isFriend=true', r.data?.data?.isSelf === false && r.data?.data?.isFriend === true, brief(r));
  r = await api('GET', '/api/users/smoke_bob', { jar: alice.jar });
  check('双向关系：Alice 看 Bob isFriend=true', r.data?.data?.isFriend === true, brief(r));
  r = await api('GET', '/api/users/smoke_alice/media', { token: bob.jar.get('access_token') });
  check('好友 Bob 列表含 PUBLIC+FRIENDS（4 条，不含 PRIVATE）', r.status === 200 && r.data?.data?.total === 4 && setEq(ids(r), friendIds) && !ids(r).includes(imgPrivate.id), JSON.stringify(ids(r)));
  r = await api('GET', '/api/users/smoke_alice/media', { jar: alice.jar });
  check('本人仍看到全部 5 条', r.data?.data?.total === 5 && setEq(ids(r), allIds));

  // 排序与分页
  r = await api('GET', '/api/users/smoke_alice/media?sort=OLDEST&size=50', { jar: alice.jar });
  check('本人 sort=OLDEST → createdAt/id 升序（id 递增）', JSON.stringify(ids(r)) === JSON.stringify(allIds), JSON.stringify(ids(r)));
  r = await api('GET', '/api/users/smoke_alice/media?sort=NEWEST&size=50', { jar: alice.jar });
  check('本人 sort=NEWEST → 倒序', JSON.stringify(ids(r)) === JSON.stringify([...allIds].reverse()), JSON.stringify(ids(r)));
  r = await api('GET', '/api/users/smoke_alice/media?page=1&size=2&sort=NEWEST', { jar: alice.jar });
  check('分页 page=1,size=2: 2 条,total=5,totalPages=3', r.data?.data?.items?.length === 2 && r.data?.data?.total === 5 && r.data?.data?.totalPages === 3 && r.data?.data?.page === 1 && r.data?.data?.size === 2, JSON.stringify({ ids: ids(r), total: r.data?.data?.total, totalPages: r.data?.data?.totalPages }));
  const p1 = ids(r);
  r = await api('GET', '/api/users/smoke_alice/media?page=2&size=2&sort=NEWEST', { jar: alice.jar });
  const p2 = ids(r);
  r = await api('GET', '/api/users/smoke_alice/media?page=3&size=2&sort=NEWEST', { jar: alice.jar });
  check('分页 page=2/3 无重叠且覆盖全量', p1.length === 2 && p2.length === 2 && ids(r).length === 1 && new Set([...p1, ...p2, ...ids(r)]).size === 5 && JSON.stringify([...p1, ...p2, ...ids(r)]) === JSON.stringify([...allIds].reverse()), JSON.stringify([p1, p2, ids(r)]));
  r = await api('GET', '/api/users/smoke_alice/media?page=99&size=2', { jar: alice.jar });
  check('超出页码返回空 items 且 total 正确', Array.isArray(r.data?.data?.items) && r.data.data.items.length === 0 && r.data.data.total === 5 && r.data.data.totalPages === 3, brief(r));
  r = await api('GET', '/api/users/smoke_alice/media?page=2&size=2&sort=OLDEST');
  check('游客分页 page=2,size=2,OLDEST → 1 条,total=3,totalPages=2', r.data?.data?.items?.length === 1 && r.data?.data?.total === 3 && r.data?.data?.totalPages === 2, JSON.stringify({ ids: ids(r), total: r.data?.data?.total }));

  // 类型筛选
  r = await api('GET', '/api/users/smoke_alice/media?type=IMAGE');
  check('游客 type=IMAGE → 2 条（imgPublic,gifPublic）', setEq(ids(r), [imgPublic.id, gifPublic.id]) && r.data?.data?.total === 2, JSON.stringify(ids(r)));
  r = await api('GET', '/api/users/smoke_alice/media?type=VIDEO');
  check('游客 type=VIDEO → 1 条（webmPublic）', setEq(ids(r), [webmPublic.id]) && r.data?.data?.total === 1, JSON.stringify(ids(r)));
  r = await api('GET', '/api/users/smoke_alice/media?type=IMAGE', { jar: alice.jar });
  check('本人 type=IMAGE → 3 条', setEq(ids(r), [imgPublic.id, imgPrivate.id, gifPublic.id]) && r.data?.data?.total === 3, JSON.stringify(ids(r)));
  r = await api('GET', '/api/users/smoke_alice/media?type=VIDEO', { jar: alice.jar });
  check('本人 type=VIDEO → 2 条', setEq(ids(r), [videoFriends.id, webmPublic.id]) && r.data?.data?.total === 2, JSON.stringify(ids(r)));
  r = await api('GET', '/api/users/smoke_alice/media?type=VIDEO', { token: bob.jar.get('access_token') });
  check('好友 type=VIDEO → 2 条（含 FRIENDS 视频）', setEq(ids(r), [videoFriends.id, webmPublic.id]) && r.data?.data?.total === 2, JSON.stringify(ids(r)));

  // 查询参数校验
  for (const [qs, field] of [['type=FOO', 'type'], ['sort=foo', 'sort'], ['page=0', 'page'], ['size=0', 'size'], ['size=51', 'size'], ['page=abc', 'page'], ['page=', 'page']]) {
    r = await api('GET', `/api/users/smoke_alice/media?${qs}`);
    checkError(`列表参数非法 ?${qs} → 40001 ${field}`, r, 400, 40001, [field]);
  }

  section('10. 单条详情 / stream / download 三档权限矩阵');
  const outcomes = {
    allow: { status: 200, code: 0 },
    guest: { status: 401, code: 40100 },
    deny: { status: 403, code: 40301 },
  };
  const items = [
    { label: 'PUBLIC 图片', id: imgPublic.id, buffer: pngBuf, mime: 'image/png', original: '海边 风景.png', exp: { guest: 'allow', carol: 'allow', bob: 'allow', alice: 'allow' } },
    { label: 'FRIENDS 视频', id: videoFriends.id, buffer: mp4Buf, mime: 'video/mp4', original: 'clip.mp4', exp: { guest: 'guest', carol: 'deny', bob: 'allow', alice: 'allow' } },
    { label: 'PRIVATE 图片', id: imgPrivate.id, buffer: jpegBuf, mime: 'image/jpeg', original: 'secret.JPG', exp: { guest: 'guest', carol: 'deny', bob: 'deny', alice: 'allow' } },
  ];
  const actors = [
    { name: 'guest', token: undefined },
    { name: 'carol', token: carol.jar.get('access_token') },
    { name: 'bob', token: bob.jar.get('access_token') },
    { name: 'alice', token: alice.jar.get('access_token') },
  ];
  for (const item of items) {
    for (const actor of actors) {
      const expected = outcomes[item.exp[actor.name]];
      const authOpts = actor.token ? { token: actor.token } : {};
      // 详情
      let res = await api('GET', `/api/media/${item.id}`, authOpts);
      if (expected.status === 200) {
        check(`detail ${item.label} as ${actor.name} → 200 且字段一致`, res.status === 200 && res.data?.data?.id === item.id && res.data?.data?.visibility === item.label.split(' ')[0], brief(res));
      } else {
        checkError(`detail ${item.label} as ${actor.name}`, res, expected.status, expected.code);
      }
      // stream
      res = await api('GET', `/api/media/${item.id}/stream`, authOpts);
      if (expected.status === 200) {
        const h = res.headers;
        const headersOk = res.ct === item.mime && h.get('accept-ranges') === 'bytes' && h.get('content-disposition') === 'inline'
          && h.get('x-content-type-options') === 'nosniff' && h.get('cache-control') === 'private, no-cache' && Number(h.get('content-length')) === item.buffer.length;
        check(`stream ${item.label} as ${actor.name} → 200 + 正确头 + 字节一致`, res.status === 200 && headersOk && res.buf.equals(item.buffer), `${res.status} ct=${res.ct} ar=${h.get('accept-ranges')} cd=${h.get('content-disposition')} len=${res.buf.length}/${item.buffer.length}`);
      } else {
        checkError(`stream ${item.label} as ${actor.name}`, res, expected.status, expected.code);
        check(`stream 拒绝 ${item.label} as ${actor.name} 时不返回文件字节（JSON 错误体）`, (res.ct || '').includes('application/json') && !res.buf.equals(item.buffer) && res.data?.code === expected.code, `ct=${res.ct} len=${res.buf.length}`);
      }
      // download
      res = await api('GET', `/api/media/${item.id}/download`, authOpts);
      if (expected.status === 200) {
        const h = res.headers;
        const cd = h.get('content-disposition') || '';
        const encoded = cd.startsWith("attachment; filename*=UTF-8''") ? cd.slice("attachment; filename*=UTF-8''".length) : '';
        let decoded = '';
        try { decoded = decodeURIComponent(encoded); } catch { /* ignore */ }
        const headersOk = res.ct === item.mime && h.get('x-content-type-options') === 'nosniff' && Number(h.get('content-length')) === item.buffer.length && decoded === item.original;
        check(`download ${item.label} as ${actor.name} → 200 + RFC5987 原名 + 字节一致`, res.status === 200 && headersOk && res.buf.equals(item.buffer), `${res.status} cd=${cd} ct=${res.ct} len=${res.buf.length}/${item.buffer.length}`);
      } else {
        checkError(`download ${item.label} as ${actor.name}`, res, expected.status, expected.code);
      }
    }
  }
  // 浏览器原生 <video>/<img> 仅凭 Cookie 的场景（无 Authorization 头）
  r = await api('GET', `/api/media/${videoFriends.id}/stream`, { jar: bob.jar });
  check('好友仅凭 access_token Cookie 请求 stream → 200', r.status === 200 && r.buf.equals(mp4Buf), brief(r).slice(0, 80));
  r = await api('GET', `/api/media/${videoFriends.id}/stream`, { cookieHeader: null });
  checkError('无 Cookie 无 Bearer 请求 FRIENDS stream → 40100（返回 JSON 而非文件）', r, 401, 40100);
  r = await api('GET', `/api/media/${imgPrivate.id}/download`, { jar: bob.jar });
  checkError('好友仅凭 Cookie 下载 PRIVATE → 40301', r, 403, 40301);
  r = await api('GET', `/api/media/${imgPrivate.id}/stream`, { token: expiredAccess });
  checkError('携带过期 Access Token 访问 stream（即使公开资源）→ 40101', await api('GET', `/api/media/${imgPublic.id}/stream`, { token: expiredAccess }), 401, 40101);

  section('11. Range 206 与 416');
  r = await api('GET', `/api/media/${videoFriends.id}/stream`, { jar: bob.jar });
  const totalSize = mp4Buf.length;
  check('无 Range → 200 全量 + Accept-Ranges: bytes', r.status === 200 && r.buf.equals(mp4Buf) && r.headers.get('accept-ranges') === 'bytes' && r.headers.get('content-length') === String(totalSize));
  r = await api('GET', `/api/media/${videoFriends.id}/stream`, { jar: bob.jar, headers: { Range: 'bytes=0-99' } });
  check('Range: bytes=0-99 → 206 + Content-Range: bytes 0-99/total + 100 字节',
    r.status === 206 && r.headers.get('content-range') === `bytes 0-99/${totalSize}` && r.headers.get('content-length') === '100' && r.buf.equals(mp4Buf.subarray(0, 100)) && r.headers.get('accept-ranges') === 'bytes',
    `${r.status} ${r.headers.get('content-range')} len=${r.buf.length}`);
  check('206 响应保持 Content-Type video/mp4 / inline / nosniff', r.ct === 'video/mp4' && r.headers.get('content-disposition') === 'inline' && r.headers.get('x-content-type-options') === 'nosniff');
  r = await api('GET', `/api/media/${videoFriends.id}/stream`, { jar: bob.jar, headers: { Range: 'bytes=100-' } });
  check('Range: bytes=100- → 206 到文件末尾', r.status === 206 && r.headers.get('content-range') === `bytes 100-${totalSize - 1}/${totalSize}` && r.buf.equals(mp4Buf.subarray(100)), `${r.status} ${r.headers.get('content-range')} len=${r.buf.length}`);
  r = await api('GET', `/api/media/${videoFriends.id}/stream`, { jar: bob.jar, headers: { Range: 'bytes=-50' } });
  check('Range: bytes=-50 后缀 → 206 最后 50 字节', r.status === 206 && r.headers.get('content-range') === `bytes ${totalSize - 50}-${totalSize - 1}/${totalSize}` && r.buf.equals(mp4Buf.subarray(totalSize - 50)), `${r.status} ${r.headers.get('content-range')}`);
  r = await api('GET', `/api/media/${videoFriends.id}/stream`, { jar: bob.jar, headers: { Range: 'bytes=0-0' } });
  check('Range: bytes=0-0 → 206 单字节', r.status === 206 && r.headers.get('content-range') === `bytes 0-0/${totalSize}` && r.buf.length === 1 && r.buf[0] === mp4Buf[0]);
  r = await api('GET', `/api/media/${videoFriends.id}/stream`, { jar: bob.jar, headers: { Range: 'bytes=200-999999999' } });
  check('Range 结束位置超出文件 → 截断到 size-1', r.status === 206 && r.headers.get('content-range') === `bytes 200-${totalSize - 1}/${totalSize}` && r.buf.equals(mp4Buf.subarray(200)));
  r = await api('GET', `/api/media/${videoFriends.id}/stream`, { jar: bob.jar, headers: { Range: `bytes=${totalSize}-` } });
  checkError('Range 起点等于文件大小 → 416 / 41600 + Content-Range: bytes */size', r, 416, 41600);
  check('416 带 Content-Range: bytes */size', r.headers.get('content-range') === `bytes */${totalSize}`, String(r.headers.get('content-range')));
  r = await api('GET', `/api/media/${videoFriends.id}/stream`, { jar: bob.jar, headers: { Range: `bytes=${totalSize + 10}-${totalSize + 20}` } });
  checkError('Range 起点大于文件大小 → 416', r, 416, 41600);
  check('越界 Range 的 Content-Range 为 bytes */size', r.headers.get('content-range') === `bytes */${totalSize}`, String(r.headers.get('content-range')));
  r = await api('GET', `/api/media/${videoFriends.id}/stream`, { jar: bob.jar, headers: { Range: 'bytes=0-1,4-5' } });
  check('多段 Range 被忽略 → 200 完整流（RFC 允许）', r.status === 200 && r.buf.equals(mp4Buf), `${r.status} len=${r.buf.length}`);
  r = await api('GET', `/api/media/${imgPublic.id}/stream`, { headers: { Range: 'bytes=0-15' } });
  check('游客对 PUBLIC 图片 Range → 206', r.status === 206 && r.headers.get('content-range') === `bytes 0-15/${pngBuf.length}` && r.buf.equals(pngBuf.subarray(0, 16)));

  section('12. PATCH 素材（三字段必填 / 仅本人 / 权限立即生效）');
  const oldUpdatedAt = videoFriends.updatedAt;
  await sleep(1100);
  r = await api('PATCH', `/api/media/${videoFriends.id}`, { json: { title: '  好友专属视频  ', description: '更新后描述', visibility: 'PRIVATE' }, jar: alice.jar });
  check('本人 PATCH：title 去空白、visibility 改为 PRIVATE → 200', r.status === 200 && r.data?.data?.title === '好友专属视频' && r.data?.data?.description === '更新后描述' && r.data?.data?.visibility === 'PRIVATE', brief(r));
  check('PATCH 后 updatedAt 更新且 createdAt 不变', r.data?.data?.updatedAt > oldUpdatedAt && r.data?.data?.createdAt === videoFriends.createdAt, `${oldUpdatedAt} -> ${r.data?.data?.updatedAt}`);
  checkError('改为 PRIVATE 后立即生效：好友 Bob detail → 40301', await api('GET', `/api/media/${videoFriends.id}`, { token: bob.jar.get('access_token') }), 403, 40301);
  checkError('改为 PRIVATE 后：好友 Bob stream → 40301', await api('GET', `/api/media/${videoFriends.id}/stream`, { token: bob.jar.get('access_token') }), 403, 40301);
  r = await api('GET', '/api/users/smoke_alice/media', { token: bob.jar.get('access_token') });
  check('改为 PRIVATE 后：Bob 列表不再包含该视频（total 3）', r.data?.data?.total === 3 && !ids(r).includes(videoFriends.id), JSON.stringify(ids(r)));
  r = await api('GET', '/api/users/smoke_alice/media', { jar: alice.jar });
  check('本人列表仍包含（total 5）', r.data?.data?.total === 5 && ids(r).includes(videoFriends.id));
  r = await api('PATCH', `/api/media/${videoFriends.id}`, { json: { title: '朋友视频（已更新）', description: '好友可见', visibility: 'FRIENDS' }, jar: alice.jar });
  check('PATCH 改回 FRIENDS → 200', r.status === 200 && r.data?.data?.visibility === 'FRIENDS' && r.data?.data?.title === '朋友视频（已更新）', brief(r));
  r = await api('GET', `/api/media/${videoFriends.id}/stream`, { jar: bob.jar });
  check('改回 FRIENDS 后好友 Bob 立即可以 stream → 200', r.status === 200 && r.buf.equals(mp4Buf));
  r = await api('PATCH', `/api/media/${imgPrivate.id}`, { json: { title: '私密照片', description: '临时公开', visibility: 'PUBLIC' }, jar: alice.jar });
  check('PRIVATE 图片改为 PUBLIC → 200', r.status === 200 && r.data?.data?.visibility === 'PUBLIC');
  r = await api('GET', `/api/media/${imgPrivate.id}`);
  check('改为 PUBLIC 后游客立即可查看 detail → 200', r.status === 200 && r.data?.data?.id === imgPrivate.id, brief(r));
  r = await api('GET', '/api/users/smoke_alice/media');
  check('改为 PUBLIC 后游客列表含该图片（total 4）', r.data?.data?.total === 4 && ids(r).includes(imgPrivate.id));
  r = await api('PATCH', `/api/media/${imgPrivate.id}`, { json: { title: '私密照片', description: '', visibility: 'PRIVATE' }, jar: alice.jar });
  check('改回 PRIVATE → 200', r.status === 200 && r.data?.data?.visibility === 'PRIVATE');
  r = await api('GET', `/api/media/${imgPrivate.id}`);
  checkError('改回 PRIVATE 后游客立即 40100', r, 401, 40100);
  r = await api('GET', '/api/users/smoke_alice/media');
  check('游客列表恢复 3 条', r.data?.data?.total === 3 && setEq(ids(r), publicIds));

  // PATCH 校验
  const patchBase = { title: '合法标题', description: '', visibility: 'PUBLIC' };
  const patchCases = [
    ['缺 visibility', { title: 'x', description: 'y' }, 'visibility'],
    ['缺 title', { description: 'y', visibility: 'PUBLIC' }, 'title'],
    ['缺 description', { title: 'x', visibility: 'PUBLIC' }, 'description'],
    ['title 空白', { ...patchBase, title: '   ' }, 'title'],
    ['title 101 字符', { ...patchBase, title: 'x'.repeat(101) }, 'title'],
    ['description 501 字符', { ...patchBase, description: 'x'.repeat(501) }, 'description'],
    ['visibility 非法', { ...patchBase, visibility: 'SECRET' }, 'visibility'],
  ];
  for (const [label, body, field] of patchCases) {
    r = await api('PATCH', `/api/media/${imgPublic.id}`, { json: body, jar: alice.jar });
    checkError(`PATCH 校验：${label} → 40001 ${field}`, r, 400, 40001, [field]);
  }
  r = await api('PATCH', `/api/media/${imgPublic.id}`, { json: { ...patchBase, title: '合法标题', description: '' }, jar: alice.jar });
  check('PATCH description 空串合法 → 200', r.status === 200 && r.data?.data?.description === '' && r.data?.data?.title === '合法标题', brief(r));
  r = await api('PATCH', `/api/media/${imgPublic.id}`, { json: { ...patchBase, title: '海边 风景', description: '三亚 vacation' }, jar: alice.jar });
  check('PATCH 恢复 imgPublic 标题/描述', r.status === 200 && r.data?.data?.title === '海边 风景' && r.data?.data?.description === '三亚 vacation');

  r = await api('PATCH', `/api/media/${imgPublic.id}`, { json: patchBase, token: bob.jar.get('access_token') });
  checkError('好友 Bob PATCH 他人素材 → 403 / 40302', r, 403, 40302);
  r = await api('PATCH', `/api/media/${imgPublic.id}`, { json: patchBase, token: carol.jar.get('access_token') });
  checkError('非好友 Carol PATCH 他人素材 → 403 / 40302', r, 403, 40302);
  r = await api('PATCH', `/api/media/${imgPublic.id}`, { json: patchBase });
  checkError('游客 PATCH → 401 / 40100', r, 401, 40100);
  r = await api('PATCH', '/api/media/99999999', { json: patchBase, jar: alice.jar });
  checkError('PATCH 不存在素材 → 404 / 40402', r, 404, 40402);
  r = await api('PATCH', '/api/media/abc', { json: patchBase, jar: alice.jar });
  checkError('PATCH 非数字 id → 40001 id', r, 400, 40001, ['id']);
  r = await api('PATCH', `/api/media/${imgPublic.id}`, { raw: '{broken', jar: alice.jar });
  checkError('PATCH 畸形 JSON → 400 / 40000', r, 400, 40000);
  r = await api('GET', `/api/media/${imgPublic.id}`);
  check('非本人 PATCH 被拒后素材未被修改', r.data?.data?.title === '海边 风景' && r.data?.data?.visibility === 'PUBLIC');

  section('13. DELETE 素材（仅本人、删 DB + 磁盘、管理员不可删）');
  r = await api('DELETE', `/api/media/${imgPublic.id}`, { token: bob.jar.get('access_token') });
  checkError('好友 Bob DELETE 他人素材 → 403 / 40302', r, 403, 40302);
  r = await api('DELETE', `/api/media/${imgPublic.id}`, { token: carol.jar.get('access_token') });
  checkError('非好友 Carol DELETE → 403 / 40302', r, 403, 40302);
  r = await api('DELETE', `/api/media/${imgPublic.id}`);
  checkError('游客 DELETE → 401 / 40100', r, 401, 40100);
  r = await api('DELETE', '/api/media/99999999', { jar: alice.jar });
  checkError('DELETE 不存在素材 → 404 / 40402', r, 404, 40402);
  const gifKey = mysqlOne(`SELECT storage_key FROM media WHERE id=${gifPublic.id}`);
  r = await api('DELETE', `/api/media/${gifPublic.id}`, { jar: alice.jar });
  check('本人 DELETE gif → 200 data={id}', r.status === 200 && r.data?.code === 0 && r.data?.data?.id === gifPublic.id && Object.keys(r.data?.data || {}).length === 1, brief(r));
  check('DELETE 后 DB 行删除、磁盘文件删除', mysql(`SELECT COUNT(*) FROM media WHERE id=${gifPublic.id}`) === '0' && !fs.existsSync(path.join(UPLOAD_DIR, gifKey)));
  r = await api('GET', `/api/media/${gifPublic.id}`);
  checkError('DELETE 后再 GET 详情 → 40402', r, 404, 40402);
  checkError('DELETE 后再 stream → 40402', await api('GET', `/api/media/${gifPublic.id}/stream`), 404, 40402);
  r = await api('DELETE', `/api/media/${gifPublic.id}`, { jar: alice.jar });
  checkError('重复 DELETE → 40402', r, 404, 40402);
  r = await api('GET', '/api/users/smoke_alice/media', { jar: alice.jar });
  check('删除后本人列表 4 条', r.data?.data?.total === 4 && !ids(r).includes(gifPublic.id) && setEq(ids(r), [imgPublic.id, videoFriends.id, imgPrivate.id, webmPublic.id]), JSON.stringify(ids(r)));
  r = await api('GET', '/api/users/smoke_alice/media', { token: bob.jar.get('access_token') });
  check('删除后好友列表 3 条', r.data?.data?.total === 3 && setEq(ids(r), [imgPublic.id, videoFriends.id, webmPublic.id]), JSON.stringify(ids(r)));
  r = await api('GET', '/api/users/smoke_alice/media');
  check('删除后游客列表 2 条', r.data?.data?.total === 2 && setEq(ids(r), [imgPublic.id, webmPublic.id]), JSON.stringify(ids(r)));

  // -------------------------------------------------------------------------- 14. 管理员 token（自签真实 HS256）越权
  section('14. 管理员 Token 不能访问任何普通用户接口（40300）');
  if (adminId > 0) {
    // 第 3 期：管理员 logout 会递增 admin.token_version，自签 admin Access 必须带 DB 当前 tv（否则 40102 而非 40300）
    const adminTv = Number(mysqlOne(`SELECT token_version FROM user WHERE id=${adminId}`) || 0);
    const adminToken = signJwt({ sub: String(adminId), username: adminUsername, role: 'ADMIN', type: 'access', tv: adminTv, jti: crypto.randomUUID(), iat: now, exp: now + 1800 });
    checkError('ADMIN token → GET /api/users/me 40300', await api('GET', '/api/users/me', { token: adminToken }), 403, 40300);
    checkError('ADMIN token → 公开主页 40300', await api('GET', '/api/users/smoke_alice', { token: adminToken }), 403, 40300);
    checkError('ADMIN token → 公开 upload-rules 40300', await api('GET', '/api/meta/upload-rules', { token: adminToken }), 403, 40300);
    checkError('ADMIN token → 公开素材详情 40300', await api('GET', `/api/media/${imgPublic.id}`, { token: adminToken }), 403, 40300);
    checkError('ADMIN token → stream 40300（不返回文件字节）', await api('GET', `/api/media/${imgPublic.id}/stream`, { token: adminToken }), 403, 40300);
    checkError('ADMIN token → download 40300', await api('GET', `/api/media/${imgPublic.id}/download`, { token: adminToken }), 403, 40300);
    checkError('ADMIN token → 列表 40300', await api('GET', '/api/users/smoke_alice/media', { token: adminToken }), 403, 40300);
    checkError('ADMIN token → 上传 40300', await api('POST', '/api/media', { token: adminToken, form: uploadForm({ file: pngBuf, filename: 'a.png', type: 'image/png', visibility: 'PUBLIC' }) }), 403, 40300);
    checkError('ADMIN token → PATCH 40300（管理员不能改素材）', await api('PATCH', `/api/media/${imgPublic.id}`, { token: adminToken, json: patchBase }), 403, 40300);
    checkError('ADMIN token → DELETE 40300（管理员不能删素材）', await api('DELETE', `/api/media/${imgPublic.id}`, { token: adminToken }), 403, 40300);
    checkError('ADMIN token → 头像上传 40300', await api('POST', '/api/users/me/avatar', { token: adminToken, form: uploadForm({ file: pngBuf, filename: 'a.png', type: 'image/png' }) }), 403, 40300);
    checkError('ADMIN token → 修改密码 40300', await api('POST', '/api/auth/password/change', { token: adminToken, json: { oldPassword: 'x', newPassword: '12345678' } }), 403, 40300);
    r = await api('POST', '/api/auth/login', { json: { username: adminUsername, password: String(env.ADMIN_PASSWORD || '') }, headers: { Authorization: `Bearer ${adminToken}` } });
    checkError('ADMIN 登录普通入口（即使带 admin token）→ 40310', r, 403, 40310);
    checkError('普通用户 Token 访问 /api/admin/** → 40300', await api('GET', '/api/admin/anything', { token: alice.jar.get('access_token') }), 403, 40300);
    check('管理员未提供任何普通用户数据/未创建素材', mysql(`SELECT COUNT(*) FROM media WHERE user_id=${adminId}`) === '0');
    r = await api('GET', `/api/users/${adminUsername}`);
    checkError('管理员公开主页仍 40401', r, 404, 40401);
  } else {
    check('管理员已初始化（跳过 admin token 测试）', false, 'no admin');
  }

  // -------------------------------------------------------------------------- 15. 重置密码 / 修改密码 / 验证码 5 次上限
  section('15. 忘记密码（RESET_PASSWORD）：防枚举、一次性、撤销全部 Refresh');
  const bobRefreshBeforeReset = bob.jar.get('refresh_token');
  const bobAccessBeforeReset = bob.jar.get('access_token');
  let before = logLength();
  r = await api('POST', '/api/auth/email-code', { json: { email: bob.email, purpose: 'RESET_PASSWORD' } });
  check('已注册邮箱 RESET_PASSWORD 发码 200', r.status === 200 && r.data?.code === 0, brief(r));
  const resetResponseBody = JSON.stringify(r.data);
  const bobResetCode = await waitForCode(bob.email, 'RESET_PASSWORD', before);
  check('RESET_PASSWORD 验证码可从日志取到', /^\d{6}$/.test(bobResetCode || ''), String(bobResetCode));
  r = await api('POST', '/api/auth/email-code', { json: { email: bob.email, purpose: 'RESET_PASSWORD' } });
  checkError('已注册邮箱 RESET_PASSWORD 冷却内重发 429', r, 429, 42900);

  before = logLength();
  const unregisteredEmail = 'smoke_nobody@example.test';
  r = await api('POST', '/api/auth/email-code', { json: { email: unregisteredEmail, purpose: 'RESET_PASSWORD' } });
  check('未注册邮箱 RESET_PASSWORD 返回相同成功响应', r.status === 200 && JSON.stringify(r.data) === resetResponseBody, brief(r));
  await sleep(300);
  check('未注册邮箱不发送验证码（日志无 AAALIFE_EMAIL_CODE，无邮件）', !logHasCodeFor(unregisteredEmail, before));
  r = await api('POST', '/api/auth/email-code', { json: { email: unregisteredEmail, purpose: 'RESET_PASSWORD' } });
  checkError('未注册邮箱同样受 60s 冷却（防通过 429 枚举）→ 429', r, 429, 42900);
  before = logLength();
  const adminEmail = String(env.ADMIN_EMAIL || '');
  if (adminEmail) {
    r = await api('POST', '/api/auth/email-code', { json: { email: adminEmail, purpose: 'RESET_PASSWORD' } });
    check('管理员邮箱 RESET_PASSWORD 返回相同成功响应', r.status === 200 && JSON.stringify(r.data) === resetResponseBody, brief(r));
    await sleep(300);
    check('管理员邮箱不发送重置验证码（日志无 AAALIFE_EMAIL_CODE）', !logHasCodeFor(adminEmail, before));
  }
  // 重置密码校验
  r = await api('POST', '/api/auth/password/reset', { json: { email: bob.email, emailCode: bobResetCode, newPassword: 'short' } });
  checkError('重置密码 newPassword 不合规 → 40001 newPassword（不消耗验证码）', r, 400, 40001, ['newPassword']);
  r = await api('POST', '/api/auth/password/reset', { json: { email: bob.email, emailCode: wrongCode(bobResetCode), newPassword: 'Bob@NewPass456' } });
  checkError('重置密码错误验证码 → 40010', r, 400, 40010);
  r = await api('POST', '/api/auth/password/reset', { json: { email: unregisteredEmail, emailCode: '123456', newPassword: 'Nobody@Pass123' } });
  checkError('未注册邮箱重置密码 → 40010（不泄露存在性）', r, 400, 40010);
  r = await api('POST', '/api/auth/password/reset', { json: { email: bob.email, emailCode: bobResetCode, newPassword: 'Bob@NewPass456' } });
  check('正确 RESET 验证码重置密码 → 200 data=null，并清除 Cookie', r.status === 200 && r.data?.code === 0 && r.data?.data === null, brief(r));
  assertCleared(r, '重置密码');
  // M-02：重置密码递增 token_version，重置前签发的 Access 立即 40102
  checkError('M-02：重置密码后旧 Access → 401 / 40102', await api('GET', '/api/users/me', { token: bobAccessBeforeReset }), 401, 40102);
  check('DB token_version 递增（Bob 重置后=1）', mysql(`SELECT token_version FROM user WHERE id=${bob.id}`) === '1', mysql(`SELECT token_version FROM user WHERE id=${bob.id}`));
  const bobNewPassword = 'Bob@NewPass456';
  r = await api('POST', '/api/auth/refresh', { cookieHeader: `refresh_token=${bobRefreshBeforeReset}` });
  checkError('重置密码后旧 Refresh Token 已撤销 → 40103', r, 401, 40103);
  r = await api('POST', '/api/auth/password/reset', { json: { email: bob.email, emailCode: bobResetCode, newPassword: 'Bob@AnotherPass789' } });
  checkError('同一 RESET 验证码二次使用（一次性）→ 40010', r, 400, 40010);
  r = await api('POST', '/api/auth/login', { json: { username: 'smoke_bob', password: 'Smoke@Pass123' } });
  checkError('重置后旧密码登录 → 40110', r, 401, 40110);
  const bobNewJar = new CookieJar();
  r = await api('POST', '/api/auth/login', { json: { username: 'smoke_bob', password: bobNewPassword }, jar: bobNewJar });
  check('重置后用新密码登录 → 200', r.status === 200 && r.data?.data?.user?.username === 'smoke_bob', brief(r));
  bob.jar = bobNewJar;
  bob.password = bobNewPassword;
  r = await api('GET', '/api/users/smoke_alice/media', { token: bob.jar.get('access_token') });
  check('重置后新会话仍可访问好友列表（好友关系未受影响，3 条）', r.data?.data?.total === 3, brief(r));
  r = await api('GET', '/api/users/me', { token: bob.jar.get('access_token') });
  check('重置后新登录 Access（tv=1）可访问 /users/me', r.status === 200 && decodeJwt(bob.jar.get('access_token')).payload.tv === 1 && r.data?.data?.id === bob.id, brief(r));

  section('16. 修改密码（已登录）：旧密码校验、撤销全部 Refresh、清 Cookie');
  r = await api('POST', '/api/auth/password/change', { json: { oldPassword: 'WrongOld123', newPassword: 'Carol@NewPass456' }, jar: carol.jar });
  checkError('旧密码错误 → 400 / 40012', r, 400, 40012);
  r = await api('POST', '/api/auth/password/change', { json: { oldPassword: 'Smoke@Pass123', newPassword: 'Smoke@Pass123' }, jar: carol.jar });
  checkError('新密码与旧密码相同 → 40001 newPassword', r, 400, 40001, ['newPassword']);
  r = await api('POST', '/api/auth/password/change', { json: { oldPassword: 'Smoke@Pass123', newPassword: 'short' }, jar: carol.jar });
  checkError('新密码过短 → 40001 newPassword', r, 400, 40001, ['newPassword']);
  r = await api('POST', '/api/auth/password/change', { json: { oldPassword: 'Smoke@Pass123', newPassword: 'Carol@NewPass456' } });
  checkError('游客改密 → 40100', r, 401, 40100);
  checkError('过期 Access Token 改密 → 40101（/password/change 不属于认证公开端点）', await api('POST', '/api/auth/password/change', { token: expiredAccess, json: { oldPassword: 'Smoke@Pass123', newPassword: 'Carol@NewPass456' } }), 401, 40101);
  const carolOldRefresh = carol.jar.get('refresh_token');
  const carolOldAccess = carol.jar.get('access_token');
  r = await api('POST', '/api/auth/password/change', { json: { oldPassword: 'Smoke@Pass123', newPassword: 'Carol@NewPass456' }, jar: carol.jar });
  check('正确旧密码修改密码 → 200 data=null + 清除两个 Cookie', r.status === 200 && r.data?.code === 0 && r.data?.data === null, brief(r));
  assertCleared(r, '修改密码');
  // M-02：改密递增 token_version，改密前的 Access 立即 40102
  checkError('M-02：改密后旧 Access → 401 / 40102', await api('GET', '/api/users/me', { token: carolOldAccess }), 401, 40102);
  check('DB token_version 递增（Carol 改密后=1）', mysql(`SELECT token_version FROM user WHERE id=${carol.id}`) === '1', mysql(`SELECT token_version FROM user WHERE id=${carol.id}`));
  r = await api('POST', '/api/auth/refresh', { cookieHeader: `refresh_token=${carolOldRefresh}` });
  checkError('改密后旧 Refresh Token 已撤销 → 40103', r, 401, 40103);
  r = await api('POST', '/api/auth/login', { json: { username: 'smoke_carol', password: 'Smoke@Pass123' } });
  checkError('改密后旧密码登录 → 40110', r, 401, 40110);
  const carolNewJar = new CookieJar();
  r = await api('POST', '/api/auth/login', { json: { username: 'smoke_carol', password: 'Carol@NewPass456' }, jar: carolNewJar });
  check('改密后新密码登录 → 200，新 Access tv=1', r.status === 200 && r.data?.data?.user?.username === 'smoke_carol'
    && decodeJwt(carolNewJar.get('access_token') || '').payload.tv === 1, brief(r));
  r = await api('GET', '/api/users/me', { token: carolNewJar.get('access_token') });
  check('改密后新登录 Access 可访问 /users/me', r.status === 200 && r.data?.data?.id === carol.id, brief(r));

  section('17. 验证码 5 次错误上限（Dave）');
  const daveEmail = 'smoke_dave@example.test';
  before = logLength();
  r = await api('POST', '/api/auth/email-code', { json: { email: daveEmail, purpose: 'REGISTER' } });
  check('Dave 发送注册验证码 200', r.status === 200 && r.data?.code === 0, brief(r));
  const daveCode = await waitForCode(daveEmail, 'REGISTER', before);
  check('Dave 验证码可从日志取到', /^\d{6}$/.test(daveCode || ''));
  let wrongOk = true;
  for (let i = 1; i <= 5; i += 1) {
    const attempt = await api('POST', '/api/auth/register', { json: { username: 'smoke_dave', nickname: '戴夫', email: daveEmail, password: 'Smoke@Pass123', emailCode: wrongCode(daveCode) } });
    if (!(attempt.status === 400 && attempt.data?.code === 40010)) wrongOk = false;
    check(`第 ${i} 次错误验证码 → 40010`, attempt.status === 400 && attempt.data?.code === 40010, brief(attempt));
  }
  check('5 次错误尝试均统一 40010', wrongOk);
  r = await api('POST', '/api/auth/register', { json: { username: 'smoke_dave', nickname: '戴夫', email: daveEmail, password: 'Smoke@Pass123', emailCode: daveCode } });
  checkError('第 5 次错误后验证码作废：正确验证码也无法注册 → 40010', r, 400, 40010);
  const daveRow = mysql(`SELECT CONCAT(attempts, ':', IF(used_at IS NULL, 'unused', 'used')) FROM email_verification_code WHERE email='${daveEmail}' AND purpose='REGISTER' ORDER BY id DESC LIMIT 1`);
  check('DB 记录 attempts=5 且 used_at 非空', daveRow === '5:used', daveRow);
  check('Dave 未被创建（注册失败无残留用户）', mysql(`SELECT COUNT(*) FROM user WHERE email='${daveEmail}'`) === '0');

  // -------------------------------------------------------------------------- 18. 收尾：清理与最终核对
  section('18. 清理测试数据并核对');
  const knownIds = [alice.id, bob.id, carol.id];
  cleanupTestData();
  check('测试用户、媒体、Refresh Token、验证码、好友关系已全部清理',
    mysql("SELECT COUNT(*) FROM user WHERE username LIKE 'smoke\\_%' OR username LIKE 'probe\\_%'") === '0'
    && mysql(`SELECT COUNT(*) FROM media WHERE user_id IN (${knownIds.join(',')})`) === '0'
    && mysql(`SELECT COUNT(*) FROM user_refresh_token WHERE user_id IN (${knownIds.join(',')})`) === '0'
    && mysql(`SELECT COUNT(*) FROM friend_relation WHERE user_id IN (${knownIds.join(',')}) OR friend_id IN (${knownIds.join(',')})`) === '0');
  check('测试用户上传目录已删除', knownIds.every((id) => !fs.existsSync(path.join(UPLOAD_DIR, String(id)))));
  check('管理员账号保留（AdminInitializer 不影响已有数据）', mysql("SELECT COUNT(*) FROM user WHERE role='ADMIN'") === '1' && adminId > 0);
  check('管理员账号未被测试修改', mysql(`SELECT role FROM user WHERE id=${adminId}`) === 'ADMIN' && mysql(`SELECT COUNT(*) FROM user WHERE id=${adminId} AND password_hash LIKE '$2a$%'`) === '1');

  console.log(`\n================ 结果 ================`);
  console.log(`PASS=${state.passed}  FAIL=${state.failed}  sections=${state.sections.length}`);
  if (state.failed > 0) {
    console.log('失败项：');
    for (const failure of state.failures) console.log(' - ' + failure);
  }
  return state.failed === 0;
}

// helper: recursively list media files (exclude avatars/) for a user dir
function listMediaFileKeys(userId) {
  const dir = path.join(UPLOAD_DIR, String(userId));
  if (!fs.existsSync(dir)) return [];
  return fs.readdirSync(dir, { withFileTypes: true })
    .filter((entry) => entry.isFile())
    .map((entry) => entry.name)
    .sort();
}
function fakePng() {
  return Buffer.from('this is definitely not a png file, only plain text pretending', 'utf8');
}

let exitCode = 1;
try {
  const ok = await main();
  exitCode = ok ? 0 : 1;
} catch (err) {
  console.error('\n[SMOKE] 脚本异常终止：', err?.stack || err);
  try {
    cleanupTestData();
    console.error('[SMOKE] 已尝试清理测试数据');
  } catch (cleanupError) {
    console.error('[SMOKE] 清理失败：', cleanupError?.message || cleanupError);
  }
  exitCode = 1;
}
process.exit(exitCode);
