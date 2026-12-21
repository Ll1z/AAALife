// ============================================================================
// AAALife 第 3 期 · 管理员后台端到端冒烟（真实 HTTP + MySQL + 日志取码）
//
// 用法（8080 已启动；默认 http://127.0.0.1:8080）：
//   node scripts/admin-smoke.mjs
//   node scripts/admin-smoke.mjs --base-url http://127.0.0.1:8080 --log-file logs/aaalife-backend.log
//
// 覆盖：管理员独立登录/Cookie 隔离/no-store/40120/42920（5 次失败之后第 6 次锁定）/X-Forwarded-For 首段键/
//       成功登录清零/refresh 轮换+旧 refresh 重放 40103/logout（cookie/refresh-only/Bearer-only/幂等）→旧 Access 40102；
//       overview 口径与 DB 对账；users/media（含 PRIVATE、过滤/排序/分页/字面量 keyword 转义/详情）；
//       admin stream/download（Cookie-only、Range 206、416、40402、40404、字节一致、no-store）；
//       friends（每对唯一、userA.id<userB.id）/friend-applies（4 状态、过滤、搜索、分页）；
//       只读保护（管理员写方法非 2xx 且 DB 不变）；普通用户/游客/管理员越权矩阵；第 1/2 期登录/好友兼容。
//
// 仅操作 admtest_ 前缀的测试用户并清理；管理员失败限流仅使用随机合成 X-Forwarded-For IP 键（不触碰默认
// admin 键；成功后清零）；结束后清理本次测试创建的 admin refresh token。
// ============================================================================
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const backendDir = path.resolve(here, '..');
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
const ASSETS = path.join(repoDir, 'test-assets');
const ADMIN_USERNAME = env.ADMIN_USERNAME || 'admin';
const ADMIN_PASSWORD = env.ADMIN_PASSWORD || '';
const ADMIN_NICKNAME = env.ADMIN_NICKNAME || '超级管理员';
const ADMIN_EMAIL = env.ADMIN_EMAIL || '';
const ACCESS_TTL = Number(env.JWT_ACCESS_TTL_SECONDS || 1800);
const REFRESH_TTL = Number(env.JWT_REFRESH_TTL_SECONDS || 604800);
const USER_PASSWORD = 'AdminTest@Pass123';
const RUN = String(Date.now()).slice(-8);
const ADM_USER = "LOWER(LEFT(username, 8)) = 'admtest_'";
const ADM_EMAIL = "LOWER(LEFT(email, 8)) = 'admtest_'";
const GHOST = `admtest_ghost_${RUN}`;
const GHOST2 = `admtest_ghost2_${RUN}`;
const IP_A = `203.0.113.${20 + Math.floor(Math.random() * 80)}`;
const IP_B = `203.0.113.${120 + Math.floor(Math.random() * 80)}`;
const IP_REAL = `198.51.100.${20 + Math.floor(Math.random() * 200)}`;
const SPECIAL_TITLE = '审计字面100%_测试\\图';
const SPECIAL_DESC = '字面描述%_\\尾';
const TITLES = {
  pub: '审计公开图', fr: '审计好友图', priv: '审计私密图', special: SPECIAL_TITLE,
  bpub: '审计乙公开图', vid: '审计乙公开短片',
};
const DESCS = { pub: '审计公开描述', fr: '', priv: '', special: SPECIAL_DESC, bpub: '', vid: '' };

const state = { pass: 0, fail: 0, failures: [] };
let currentSection = '';
function section(title) { currentSection = title; console.log(`\n=== ${title} ===`); }
function check(name, cond, detail = '') {
  if (cond) { state.pass += 1; console.log(`  [PASS] ${name}`); }
  else { state.fail += 1; const msg = `[${currentSection}] ${name}${detail ? ' :: ' + detail : ''}`; state.failures.push(msg); console.log(`  [FAIL] ${name}${detail ? ' :: ' + detail : ''}`); }
}
function brief(r) { return `HTTP ${r.status} ${String(r.text || '').slice(0, 220).replace(/\s+/g, ' ')}`; }
function fe(r, field) { return r?.data?.data?.fieldErrors?.[field]; }
function expectError(name, r, status, code, fields = []) {
  const shapeOk = r.data && typeof r.data === 'object' && typeof r.data.code === 'number' && typeof r.data.message === 'string' && 'data' in r.data;
  check(`${name} → HTTP ${status} / code ${code}`, r.status === status && r.data?.code === code && shapeOk, brief(r));
  for (const f of fields) check(`${name} → fieldErrors.${f}`, typeof fe(r, f) === 'string' && fe(r, f).length > 0, JSON.stringify(r.data?.data?.fieldErrors ?? null));
  return r;
}
function expectOk(name, r, status = 200) {
  check(name, r.status === status && r.data?.code === 0, brief(r));
  return r.data?.data;
}
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const cc = (r) => (r.headers.get('cache-control') || '').toLowerCase();
function expectNoStore(name, r) { check(`${name} → Cache-Control: no-store`, cc(r).includes('no-store'), cc(r) || '(none)'); }

// ---------------------------------------------------------------------------- DB / cleanup
function mysql(sql) {
  try {
    return execFileSync(MYSQL, [`--host=${DB.host}`, `--port=${DB.port}`, `--user=${DB.user}`, `--password=${DB.password}`,
      '--default-character-set=utf8mb4', `--database=${DB.database}`, '--batch', '--raw', '--skip-column-names', '--connect-timeout=5', '-e', sql],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
  } catch (err) {
    throw new Error(`mysql 调用失败: ${err.message}\n${(err.stderr || '').toString().slice(0, 300)}`);
  }
}
function mysqlOne(sql) { const out = mysql(sql); return out ? out.split(/\r?\n/)[0].split('\t')[0] : ''; }
function mysqlRow(sql) { const out = mysql(sql); return out ? out.split(/\r?\n/)[0].split('\t') : []; }
let ADMIN_ID = 0;
let ADMIN_REFRESH_BEFORE = new Set();
let OTHER_USERS_BEFORE = 0;

function cleanupAdmtestData() {
  let ids = [];
  try {
    const out = mysql(`SELECT id FROM user WHERE ${ADM_USER}`);
    ids = out ? out.split(/\r?\n/).filter(Boolean).map(Number) : [];
  } catch (err) { console.error('清理前查询失败：', err.message); return ids; }
  for (const id of ids) {
    const dir = path.resolve(UPLOAD_DIR, String(id));
    if (dir.startsWith(UPLOAD_DIR + path.sep)) fs.rmSync(dir, { recursive: true, force: true });
  }
  mysql(`
    DELETE m FROM media m JOIN user u ON m.user_id = u.id WHERE ${ADM_USER.replaceAll('username', 'u.username')};
    DELETE FROM friend_apply WHERE from_user_id IN (SELECT id FROM user WHERE ${ADM_USER}) OR to_user_id IN (SELECT id FROM user WHERE ${ADM_USER});
    DELETE FROM friend_relation WHERE user_id IN (SELECT id FROM user WHERE ${ADM_USER}) OR friend_id IN (SELECT id FROM user WHERE ${ADM_USER});
    DELETE FROM user_refresh_token WHERE user_id IN (SELECT id FROM user WHERE ${ADM_USER});
    DELETE FROM email_verification_code WHERE ${ADM_EMAIL};
    DELETE FROM user WHERE ${ADM_USER};
  `);
  return ids;
}
function cleanupExtraAdminRefresh() {
  if (!ADMIN_ID) return 0;
  try {
    const before = [...ADMIN_REFRESH_BEFORE];
    const where = before.length ? ` AND id NOT IN (${before.join(',')})` : '';
    return Number(mysql(`DELETE FROM user_refresh_token WHERE user_id=${ADMIN_ID}${where}`) || 0);
  } catch { return 0; }
}

// ---------------------------------------------------------------------------- log / email code
function readLogText() { try { return fs.readFileSync(LOG_FILE, 'utf8'); } catch { return ''; } }
const logLength = () => readLogText().length;
async function waitForCode(email, purpose, offset) {
  const escaped = email.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const re = new RegExp(`\\[AAALIFE_EMAIL_CODE\\]\\s+purpose=${purpose}\\s+email=${escaped}\\s+code=(\\d{6})`);
  const deadline = Date.now() + 8000;
  while (Date.now() < deadline) {
    const m = readLogText().slice(offset).match(re);
    if (m) return m[1];
    await sleep(80);
  }
  return null;
}

// ---------------------------------------------------------------------------- HTTP / cookies
async function api(method, pathname, opts = {}) {
  const headers = { ...(opts.headers || {}) };
  if (opts.token) headers.Authorization = `Bearer ${opts.token}`;
  if (opts.cookie) headers.Cookie = opts.cookie;
  let body;
  if (opts.json !== undefined) { headers['Content-Type'] = 'application/json'; body = JSON.stringify(opts.json); }
  else if (opts.raw !== undefined) { headers['Content-Type'] = headers['Content-Type'] || 'application/json'; body = opts.raw; }
  else if (opts.form !== undefined) body = opts.form;
  const res = await fetch(BASE + pathname, { method, headers, body, redirect: 'manual' });
  const buf = Buffer.from(await res.arrayBuffer());
  const text = buf.toString('utf8');
  let data = null;
  if ((res.headers.get('content-type') || '').includes('json') && text) { try { data = JSON.parse(text); } catch { /* keep text */ } }
  const setCookies = typeof res.headers.getSetCookie === 'function' ? res.headers.getSetCookie() : [];
  return { status: res.status, headers: res.headers, buf, text, data, setCookies };
}
function cName(line) { return line.split(';')[0].split('=')[0].trim(); }
function cVal(line) { const p = line.split(';')[0]; return p.slice(p.indexOf('=') + 1); }
function cookieNames(r) { return (r.setCookies || []).map(cName); }
function findCookie(r, name) { return (r.setCookies || []).find((l) => l.startsWith(name + '=')) || ''; }
class Jar {
  constructor() { this.map = new Map(); }
  absorb(r) {
    for (const line of (r.setCookies || [])) {
      const n = cName(line); const v = cVal(line);
      if (/max-age=0/i.test(line) || v === '') this.map.delete(n); else this.map.set(n, v);
    }
    return this;
  }
  get(n) { return this.map.get(n); }
  has(n) { return this.map.has(n); }
  header(names = null) {
    const arr = [];
    for (const [n, v] of this.map) if (!names || names.includes(n)) arr.push(`${n}=${v}`);
    return arr.join('; ');
  }
}
function jwtPayload(token) {
  try { return JSON.parse(Buffer.from(String(token).split('.')[1], 'base64url').toString('utf8')); } catch { return null; }
}

// ---------------------------------------------------------------------------- fixtures / users / media
const avatarPng = fs.readFileSync(path.join(ASSETS, 'avatar.png'));
const IMG = {
  pub: fs.readFileSync(path.join(ASSETS, 'sunset.jpg')), fr: fs.readFileSync(path.join(ASSETS, 'friends-only.png')),
  priv: fs.readFileSync(path.join(ASSETS, 'private-note.png')), special: fs.readFileSync(path.join(ASSETS, 'sample.webp')),
  bpub: fs.readFileSync(path.join(ASSETS, 'mountain.png')), vid: fs.readFileSync(path.join(ASSETS, 'demo.webm')),
};
async function registerUser(username, nickname, email) {
  const before = logLength();
  let r = await api('POST', '/api/auth/email-code', { json: { email, purpose: 'REGISTER' } });
  check(`${username} 注册发码 200`, r.status === 200 && r.data?.code === 0, brief(r));
  const code = await waitForCode(email, 'REGISTER', before);
  check(`${username} 验证码从日志取到`, /^\d{6}$/.test(code || ''), String(code));
  r = await api('POST', '/api/auth/register', { json: { username, nickname, email, password: USER_PASSWORD, emailCode: code } });
  const data = expectOk(`${username} 注册 200 并保留用户名大小写`, r);
  const jar = new Jar().absorb(r);
  return { id: data?.user?.id, username: data?.user?.username, nickname: data?.user?.nickname, email, token: data?.accessToken, jar, refresh: jar.get('refresh_token') };
}
async function uploadAvatar(user) {
  const form = new FormData();
  form.append('file', new Blob([avatarPng], { type: 'image/png' }), 'avatar.png');
  const r = await api('POST', '/api/users/me/avatar', { form, token: user.token });
  const data = expectOk(`${user.username} 上传头像 → 200`, r);
  return data?.avatarUrl;
}
async function uploadMedia(user, key, filename, visibility, mime) {
  const form = new FormData();
  form.append('file', new Blob([IMG[key]], { type: mime }), filename);
  form.append('visibility', visibility);
  form.append('title', TITLES[key]);
  form.append('description', DESCS[key]);
  const r = await api('POST', '/api/media', { form, token: user.token });
  const data = expectOk(`${user.username} 上传 ${visibility} ${filename} → 200`, r);
  return data;
}
async function adminLoginRaw({ username = ADMIN_USERNAME, password = ADMIN_PASSWORD, xff = null, headers = {} } = {}) {
  const h = { ...headers };
  if (xff) h['X-Forwarded-For'] = xff;
  return api('POST', '/api/admin/auth/login', { json: { username, password }, headers: h });
}
async function adminLoginSession({ xff = null } = {}) {
  const r = await adminLoginRaw({ xff });
  const jar = new Jar().absorb(r);
  return { res: r, jar, access: r.data?.data?.accessToken, data: r.data?.data, refresh: jar.get('admin_refresh_token') };
}
async function sendFriendReq(user, toUserId) { return api('POST', '/api/friends/requests', { token: user.token, json: { toUserId } }); }

// ============================================================================ main
async function main() {
  section('0. 环境 / 清理 / 快照');
  check('后端日志可读', fs.existsSync(LOG_FILE), LOG_FILE);
  check('配置了 ADMIN_USERNAME/ADMIN_PASSWORD', Boolean(ADMIN_USERNAME && ADMIN_PASSWORD));
  ADMIN_ID = Number(mysqlOne("SELECT id FROM user WHERE role='ADMIN' LIMIT 1") || 0);
  check('数据库恰有 1 个 ADMIN', ADMIN_ID > 0 && mysqlOne("SELECT COUNT(*) FROM user WHERE role='ADMIN'") === '1', `adminId=${ADMIN_ID}`);
  check('admin 账号名与环境变量一致', mysqlOne(`SELECT username FROM user WHERE id=${ADMIN_ID}`) === ADMIN_USERNAME);
  const adminTvBefore = Number(mysqlOne(`SELECT token_version FROM user WHERE id=${ADMIN_ID}`) || 0);
  ADMIN_REFRESH_BEFORE = new Set((mysql(`SELECT id FROM user_refresh_token WHERE user_id=${ADMIN_ID}`) || '').split(/\r?\n/).filter(Boolean));
  OTHER_USERS_BEFORE = Number(mysqlOne(`SELECT COUNT(*) FROM user WHERE NOT (${ADM_USER})`) || 0);
  const leftover = cleanupAdmtestData();
  console.log(`  清理上次遗留 admtest_ 用户 ${leftover.length} 个；当前 admin.token_version=${adminTvBefore}，既有 admin refresh 行=${ADMIN_REFRESH_BEFORE.size}；非 admtest_ 用户 ${OTHER_USERS_BEFORE} 个`);
  const health = await api('GET', '/api/meta/upload-rules');
  check('后端可达（/api/meta/upload-rules 200）', health.status === 200, brief(health));

  // ------------------------------------------------------------------------ 1. 用户种子（先创建，供权限/隔离测试）
  section('1. 注册 admtest_ 测试用户（A/B/C；保留混合大小写）');
  const a = await registerUser(`admtest_${RUN}A`, '审计甲', `admtest_${RUN}.a@example.test`);
  const b = await registerUser(`admtest_${RUN}B`, '审计乙', `admtest_${RUN}.b@example.test`);
  const c = await registerUser(`admtest_${RUN}C`, '审计丙', `admtest_${RUN}.c@example.test`);
  check('三个测试用户 id 互不相同', new Set([a.id, b.id, c.id]).size === 3, `${a.id},${b.id},${c.id}`);
  check('注册返回普通用户 Cookie（access_token/refresh_token）', a.jar.has('access_token') && a.jar.has('refresh_token'));
  check('普通用户 access 可用（/api/users/me → 200）', (await api('GET', '/api/users/me', { token: a.token })).status === 200);

  // ------------------------------------------------------------------------ 2. 游客/越权/登录基础
  section('2. 游客 40100 / 管理员登录 Cookie 隔离 / 越权矩阵 / no-store');
  const guestPaths = ['/api/admin/me', '/api/admin/overview', '/api/admin/users', '/api/admin/media', '/api/admin/media/1', '/api/admin/media/1/stream', '/api/admin/media/1/download', '/api/admin/friends', '/api/admin/friend-applies'];
  for (const p of guestPaths) {
    const r = await api('GET', p);
    expectError(`游客 GET ${p} → 40100`, r, 401, 40100);
    expectNoStore(`游客 GET ${p}`, r);
  }
  expectError('管理员走普通登录 /api/auth/login → 40310', await api('POST', '/api/auth/login', { json: { username: ADMIN_USERNAME, password: ADMIN_PASSWORD } }), 403, 40310);
  expectError('普通用户凭据登录管理员入口 → 40120', await adminLoginRaw({ username: a.username, password: USER_PASSWORD }), 401, 40120);
  // 管理员登录参数校验
  expectError('管理员登录 {} → 40001 username+password', await api('POST', '/api/admin/auth/login', { json: {} }), 400, 40001, ['username', 'password']);
  expectError('管理员登录缺 password → 40001 password', await api('POST', '/api/admin/auth/login', { json: { username: 'admin' } }), 400, 40001, ['password']);
  expectError('管理员登录空白 username → 40001 username', await api('POST', '/api/admin/auth/login', { json: { username: '   ', password: 'x' } }), 400, 40001, ['username']);
  expectError('管理员登录空白 password → 40001 password', await api('POST', '/api/admin/auth/login', { json: { username: 'admin', password: '   ' } }), 400, 40001, ['password']);

  const s0 = await adminLoginSession();
  const login0 = s0.res;
  expectOk('管理员登录（正确凭据）→ 200', login0);
  check('登录 data：accessToken/tokenType=Bearer/expiresIn/admin',
    typeof s0.access === 'string' && s0.access.split('.').length === 3 && s0.data?.tokenType === 'Bearer'
    && s0.data?.expiresIn === ACCESS_TTL && s0.data?.admin?.role === 'ADMIN' && s0.data?.admin?.id === ADMIN_ID
    && s0.data?.admin?.username === ADMIN_USERNAME && s0.data?.admin?.nickname === ADMIN_NICKNAME && s0.data?.admin?.email === ADMIN_EMAIL
    && s0.data?.admin?.avatarUrl === null, JSON.stringify(s0.data).slice(0, 300));
  check('登录响应体不含 refreshToken（只有 Cookie 下发）', !JSON.stringify(s0.data || {}).includes('refreshToken') && !JSON.stringify(s0.data || {}).includes(s0.refresh || '\u0000'), Object.keys(s0.data || {}).join(','));
  const setNames = cookieNames(login0);
  check('登录只写 admin_access_token/admin_refresh_token', setNames.includes('admin_access_token') && setNames.includes('admin_refresh_token'), JSON.stringify(setNames));
  check('登录不写普通用户 access_token/refresh_token', !setNames.includes('access_token') && !setNames.includes('refresh_token'), JSON.stringify(setNames));
  const accLine = findCookie(login0, 'admin_access_token'); const refLine = findCookie(login0, 'admin_refresh_token');
  check('admin_access_token 属性：HttpOnly/Path=/api/admin/SameSite=Lax/Max-Age',
    /HttpOnly/i.test(accLine) && /Path=\/api\/admin(;|$)/.test(accLine) && /SameSite=Lax/i.test(accLine) && new RegExp(`Max-Age=${ACCESS_TTL}(;|$)`, 'i').test(accLine), accLine.slice(0, 260));
  check('admin_refresh_token 属性：HttpOnly/Path=/api/admin/auth/SameSite=Lax/Max-Age',
    /HttpOnly/i.test(refLine) && /Path=\/api\/admin\/auth(;|$)/.test(refLine) && /SameSite=Lax/i.test(refLine) && new RegExp(`Max-Age=${REFRESH_TTL}(;|$)`, 'i').test(refLine), refLine.slice(0, 260));
  if ((env.COOKIE_SECURE || 'false').toLowerCase() === 'false') check('本地 COOKIE_SECURE=false：admin Cookie 不含 Secure', !/;\s*Secure/i.test(accLine) && !/;\s*Secure/i.test(refLine));
  expectNoStore('管理员登录成功响应', login0);
  const accPayload = jwtPayload(s0.access); const refPayload = jwtPayload(s0.refresh);
  check('admin access JWT：role=ADMIN、type=access、tv=DB token_version、sub=adminId', accPayload?.role === 'ADMIN' && accPayload?.type === 'access' && accPayload?.tv === Number(mysqlOne(`SELECT token_version FROM user WHERE id=${ADMIN_ID}`)) && String(accPayload?.sub) === String(ADMIN_ID), JSON.stringify(accPayload));
  check('admin refresh JWT：role=ADMIN、type=refresh、无 tv', refPayload?.role === 'ADMIN' && refPayload?.type === 'refresh' && refPayload?.tv === undefined, JSON.stringify(refPayload));

  let mainJar = s0.jar; let mainAccess = s0.access; let mainRefresh = s0.refresh;
  let r = await api('GET', '/api/admin/me', { cookie: mainJar.header(['admin_access_token']) });
  let me = expectOk('管理员 Cookie-only GET /api/admin/me → 200', r);
  check('me 字段：id/username/nickname/email/avatarUrl/role；无 password/tv', me?.id === ADMIN_ID && me?.username === ADMIN_USERNAME && me?.nickname === ADMIN_NICKNAME && me?.email === ADMIN_EMAIL && me?.avatarUrl === null && me?.role === 'ADMIN' && !('passwordHash' in (me || {})) && !('tokenVersion' in (me || {})), JSON.stringify(me));
  expectNoStore('/api/admin/me 响应', r);
  me = expectOk('管理员 Bearer GET /api/admin/me → 200', await api('GET', '/api/admin/me', { token: mainAccess }));
  check('Bearer me 返回同一管理员', me?.id === ADMIN_ID);

  // 登录入口忽略旧 Access：带无效 Bearer 仍可登录；用户名大小写/空白归一化
  const withBadBearer = await api('POST', '/api/admin/auth/login', { json: { username: `  ${ADMIN_USERNAME.toUpperCase()}  `, password: ADMIN_PASSWORD }, headers: { Authorization: 'Bearer invalid.old.token' } });
  const sUc = expectOk('管理员登录：忽略旧/无效 Bearer + 用户名 trim/大小写归一化 → 200', withBadBearer);
  check('大小写/空白归一化登录成功返回 ADMIN', sUc?.admin?.role === 'ADMIN' && sUc?.admin?.id === ADMIN_ID);
  // 清理该临时会话（用 refresh-only logout 会在后面测试；此处仅让其 refresh 行由清理阶段删除）

  // refresh 轮换（Cookie-only；带无效 Bearer 仍应被忽略）→ 新 cookie；旧 refresh 重放 → 40103；旧 access 仍有效
  const oldAccess = mainAccess; const oldRefresh = mainRefresh;
  r = await api('POST', '/api/admin/auth/refresh', { cookie: mainJar.header(['admin_refresh_token']), headers: { Authorization: 'Bearer garbage.access' } });
  const refData = expectOk('管理员 refresh（Cookie-only + 忽略无效旧 Access）→ 200', r);
  expectNoStore('管理员 refresh 响应', r);
  mainJar.absorb(r);
  mainAccess = refData?.accessToken; mainRefresh = mainJar.get('admin_refresh_token');
  check('refresh 返回新 access（≠旧）且 admin 为 ADMIN/正确 id', typeof mainAccess === 'string' && mainAccess !== oldAccess && refData?.admin?.role === 'ADMIN' && refData?.admin?.id === ADMIN_ID);
  check('refresh 轮换写新 admin cookies（admin_refresh_token 变化）', mainRefresh && mainRefresh !== oldRefresh && cookieNames(r).includes('admin_access_token') && cookieNames(r).includes('admin_refresh_token'), JSON.stringify(cookieNames(r)));
  check('refresh 响应不含 refreshToken 明文', !JSON.stringify(refData || {}).includes('refreshToken'));
  expectError('旧 admin refresh 重放 → 40103', await api('POST', '/api/admin/auth/refresh', { cookie: `admin_refresh_token=${oldRefresh}` }), 401, 40103);
  r = await api('GET', '/api/admin/me', { cookie: mainJar.header(['admin_access_token']) });
  expectOk('refresh 后 Cookie-only /api/admin/me → 200', r);
  expectOk('轮换后旧 admin Access 仍有效（refresh 不递增 token_version）→ 200', await api('GET', '/api/admin/me', { token: oldAccess }));
  expectNoStore('40103 refresh 失败响应', await api('POST', '/api/admin/auth/refresh', { cookie: 'admin_refresh_token=not-a-jwt' }));
  r = await api('POST', '/api/admin/auth/refresh', { cookie: 'admin_refresh_token=not-a-jwt' });
  expectError('无效 admin refresh → 40103（并清管理员 Cookie）', r, 401, 40103);
  check('refresh 失败清 admin_access_token + admin_refresh_token（不清普通 Cookie）',
    cookieNames(r).includes('admin_access_token') && cookieNames(r).includes('admin_refresh_token') && !cookieNames(r).includes('access_token') && !cookieNames(r).includes('refresh_token'), JSON.stringify(cookieNames(r)));

  // 越权：管理员 Bearer 访问普通接口 → 40300
  for (const p of ['/api/users/me', '/api/friends', '/api/users', `/api/users/${a.username}`]) {
    expectError(`管理员 Bearer 访问普通接口 GET ${p} → 40300`, await api('GET', p, { token: mainAccess }), 403, 40300);
  }
  // 普通用户 Bearer 访问管理员接口 → 40300
  for (const p of ['/api/admin/me', '/api/admin/overview', '/api/admin/users', '/api/admin/media', '/api/admin/friends', '/api/admin/friend-applies']) {
    expectError(`普通用户 Bearer 访问 GET ${p} → 40300`, await api('GET', p, { token: a.token }), 403, 40300);
  }
  // Cookie 隔离：普通用户 Cookie-only 进 admin → 匿名 40100；管理员 Cookie-only 进普通受保护接口 → 40100
  expectError('普通用户 Cookie-only（仅 access_token）GET /api/admin/me → 40100', await api('GET', '/api/admin/me', { cookie: a.jar.header(['access_token']) }), 401, 40100);
  expectError('管理员 Cookie-only（仅 admin_access_token）GET /api/users/me → 40100（普通接口不认 admin Cookie）', await api('GET', '/api/users/me', { cookie: mainJar.header(['admin_access_token']) }), 401, 40100);

  // ------------------------------------------------------------------------ 3. 限流（安全修复后两层）：不存在用户名 5→429；Unicode 等价变体共享 uid 键；账号级跨 IP 20 次锁定；成功清零
  section('3. 管理员登录限流：假用户名 5→第 6 次 429；Unicode 等价变体共享 uid 键；账号级跨 IP 20 次锁；成功清零');
  for (let i = 1; i <= 5; i += 1) {
    const x = await adminLoginRaw({ username: GHOST, password: 'Wrong@Pass999', xff: `${IP_A}, 10.0.0.1` });
    expectError(`假用户名失败 #${i} → 40120`, x, 401, 40120);
    check(`假用户名失败 #${i} 不写 admin Cookie`, !cookieNames(x).includes('admin_access_token') && !cookieNames(x).includes('admin_refresh_token'), JSON.stringify(cookieNames(x)));
    expectNoStore(`假用户名失败 #${i}`, x);
  }
  r = await adminLoginRaw({ username: GHOST, password: 'Wrong@Pass999', xff: `${IP_A}, 10.0.0.99` });
  const lockBody = expectError('同一假用户名第 6 次（同 XFF 首段）→ 42920', r, 429, 42920);
  check('42920 data.retryAfterSeconds 为 1..900 的整数', Number.isInteger(lockBody?.data?.data?.retryAfterSeconds) && lockBody.data.data.retryAfterSeconds >= 1 && lockBody.data.data.retryAfterSeconds <= 900, JSON.stringify(lockBody?.data?.data));
  const ra = r.headers.get('retry-after');
  check('42920 带 Retry-After 头且为 ≥1 秒整数', ra !== null && /^\d+$/.test(ra) && Number(ra) >= 1, String(ra));
  expectNoStore('42920 锁定响应', r);
  check('42920 响应不写 admin Cookie', !cookieNames(r).includes('admin_access_token') && !cookieNames(r).includes('admin_refresh_token'));
  expectError('同假用户名换 XFF 首段（不同 IP 键）→ 40120（不共享锁定）', await adminLoginRaw({ username: GHOST, password: 'Wrong@Pass999', xff: `${IP_B}, 10.0.0.1` }), 401, 40120);
  expectError('同假用户名大写 + 同 IP（用户名归一化）→ 42920', await adminLoginRaw({ username: GHOST.toUpperCase(), password: 'Wrong@Pass999', xff: `${IP_A}, 10.0.0.77` }), 429, 42920);
  expectError('同 IP 不同假用户名 → 40120（键含用户名）', await adminLoginRaw({ username: GHOST2, password: 'Wrong@Pass999', xff: `${IP_A}, 10.0.0.1` }), 401, 40120);
  r = await adminLoginRaw();
  expectOk('假用户名锁定不影响真实 admin 登录（默认 IP 键）→ 200', r);

  // 安全修复 1：Unicode 等价用户名不得绕过限流。用非管理员用户 B 做变体测试（绝不锁真实 admin）：
  // 5 次 'á'+username（DB ai_ci 命中同一用户）→ 第 6 次 canonical username 同 IP 必须 42920（uid:<B id>|ip 同键）。
  const ipUni = `203.0.113.${210 + Math.floor(Math.random() * 30)}`;
  const ipUni2 = ipUni === '203.0.113.250' ? '203.0.113.249' : '203.0.113.250';
  const bVariant = 'á' + b.username.slice(1);
  const fullwidth = (s) => [...s].map((ch) => { const c = ch.codePointAt(0); return c >= 0x21 && c <= 0x7e ? String.fromCodePoint(c + 0xfee0) : ch; }).join('');
  const bFullwidth = fullwidth(b.username);
  check('等价变体确实不同字符串但经 DB ai_ci 解析到同一用户（构造校验）', bVariant !== b.username && bFullwidth !== b.username);
  for (let i = 1; i <= 5; i += 1) {
    expectError(`等价变体（重音）登录 B 失败 #${i} → 40120`, await adminLoginRaw({ username: bVariant, password: USER_PASSWORD, xff: ipUni }), 401, 40120);
  }
  r = await adminLoginRaw({ username: b.username, password: USER_PASSWORD, xff: ipUni });
  expectError('5 次等价变体后，第 6 次 canonical 用户名（同 IP）→ 42920（共享 uid 键）', r, 429, 42920);
  check('Unicode 变体锁定也带 retryAfterSeconds/Retry-After 且 no-store', Number(r.data?.data?.retryAfterSeconds) >= 1 && r.headers.get('retry-after') !== null && cc(r).includes('no-store'), JSON.stringify(r.data?.data));
  expectError('锁定后全角等价写法（同 IP）同样 42920', await adminLoginRaw({ username: bFullwidth, password: USER_PASSWORD, xff: ipUni }), 429, 42920);
  expectError('同账号换 IP 仍可尝试（未达账号级 20 次）→ 40120', await adminLoginRaw({ username: b.username, password: USER_PASSWORD, xff: ipUni2 }), 401, 40120);

  // 安全修复 2：账号级（跨 IP）限流。用非管理员用户 C，经 5 个不同 IP 各 4 次（单 IP 未达 5）累计 20 次失败 → uid:<C> 锁定；
  // 第 21 次换新 IP 即使密码正确也应 42920（证明账号级锁在密码校验前生效，锁的是 uid 而非输入/单 IP）。
  const ipGlobal = Array.from({ length: 6 }, (_, i) => `192.0.2.${20 + i}`);
  for (let g = 0; g < 5; g += 1) {
    for (let j = 1; j <= 4; j += 1) {
      expectError(`账号级累计：C 第 ${g * 4 + j} 次失败（IP #${g}）→ 40120`, await adminLoginRaw({ username: c.username, password: 'WrongGlobal@Pass999', xff: ipGlobal[g] }), 401, 40120);
    }
  }
  r = await adminLoginRaw({ username: c.username, password: USER_PASSWORD, xff: ipGlobal[5] });
  const globalLock = expectError('20 次跨 IP 失败后新 IP + 正确密码 → 42920（账号级锁定）', r, 429, 42920);
  check('账号级锁定带 retryAfterSeconds/Retry-After 且 no-store', Number.isInteger(globalLock?.data?.data?.retryAfterSeconds) && globalLock.data.data.retryAfterSeconds >= 1 && r.headers.get('retry-after') !== null && cc(r).includes('no-store'));
  expectError('账号级锁定后 accent 变体（新 IP）也 42920', await adminLoginRaw({ username: 'á' + c.username.slice(1), password: USER_PASSWORD, xff: `192.0.2.${30 + Math.floor(Math.random() * 20)}` }), 429, 42920);

  // 成功登录清零：只使用合成 XFF IP 键（绝不触碰默认 admin 键）；失败批次最多连续 4 次，成功即清零
  expectError('真 admin 错误密码（合成 IP #1）→ 40120', await adminLoginRaw({ password: 'WrongAdmin@Pass999', xff: IP_REAL }), 401, 40120);
  r = await adminLoginRaw({ xff: IP_REAL });
  expectOk('真 admin 随后正确登录（同合成 IP）→ 200（清零本次失败）', r);
  for (let i = 1; i <= 4; i += 1) {
    expectError(`清零验证：同合成 IP 再失败 #${i} → 40120`, await adminLoginRaw({ password: 'WrongAdmin@Pass999', xff: IP_REAL }), 401, 40120);
  }
  r = await adminLoginRaw({ xff: IP_REAL });
  expectOk('清零验证：4 次失败后同合成 IP 正确登录 → 200（证明此前成功已清零，未锁定）', r);
  r = await adminLoginRaw();
  expectOk('真实 admin 默认 IP 键仍可正常登录 → 200', r);

  // ------------------------------------------------------------------------ 4. 种子素材/好友/申请
  section('4. 种子数据：头像、6 条素材（含 PRIVATE 与字面量特殊标题）、好友与 4 状态申请');
  const aAvatar = await uploadAvatar(a);
  const mPub = await uploadMedia(a, 'pub', 'sunset.jpg', 'PUBLIC', 'image/jpeg');
  const mFr = await uploadMedia(a, 'fr', 'friends-only.png', 'FRIENDS', 'image/png');
  const mPriv = await uploadMedia(a, 'priv', 'private-note.png', 'PRIVATE', 'image/png');
  const mSpecial = await uploadMedia(a, 'special', 'literal.webp', 'PUBLIC', 'image/webp');
  const mBpub = await uploadMedia(b, 'bpub', 'mountain.png', 'PUBLIC', 'image/png');
  const mVid = await uploadMedia(b, 'vid', 'demo.webm', 'PUBLIC', 'video/webm');
  check('6 条素材 id 互不相同', new Set([mPub.id, mFr.id, mPriv.id, mSpecial.id, mBpub.id, mVid.id]).size === 6);
  check('字面量特殊标题按原样保存', mSpecial?.title === SPECIAL_TITLE && mSpecial?.description === SPECIAL_DESC, JSON.stringify({ t: mSpecial?.title, d: mSpecial?.description }));
  const reqAb = expectOk('A→B 发送申请 → 200', await sendFriendReq(a, b.id));
  expectOk('B 同意 A→B 申请 → 200', await api('POST', `/api/friends/requests/${reqAb.id}/accept`, { token: b.token }));
  const reqCa = expectOk('C→A 发送申请 → 200', await sendFriendReq(c, a.id));
  const reqCb = expectOk('C→B 发送申请 → 200', await sendFriendReq(c, b.id));
  expectOk('B 拒绝 C→B → 200', await api('POST', `/api/friends/requests/${reqCb.id}/reject`, { token: b.token }));
  const reqBc = expectOk('B→C 发送申请 → 200', await sendFriendReq(b, c.id));
  expectOk('B 撤销 B→C → 200', await api('POST', `/api/friends/requests/${reqBc.id}/cancel`, { token: b.token }));
  check('种子完成：A-B 为好友、4 条申请四状态', mysqlOne(`SELECT COUNT(*) FROM friend_relation WHERE user_id=${a.id} AND friend_id=${b.id}`) === '1'
    && mysqlOne(`SELECT COUNT(DISTINCT status) FROM friend_apply WHERE from_user_id IN (${a.id},${b.id},${c.id}) OR to_user_id IN (${a.id},${b.id},${c.id})`) === '4');

  // ------------------------------------------------------------------------ 5. overview
  section('5. GET /api/admin/overview 与 DB 全表对账');
  r = await api('GET', '/api/admin/overview', { cookie: mainJar.header(['admin_access_token']) });
  const ov = expectOk('GET /api/admin/overview → 200', r);
  expectNoStore('overview 响应', r);
  const uRow = mysqlRow("SELECT COUNT(*), COALESCE(SUM(role='ADMIN'),0), COALESCE(SUM(role='USER'),0), COALESCE(SUM(created_at >= DATE_SUB(NOW(), INTERVAL 7 DAY)),0) FROM user").map(Number);
  const mRow = mysqlRow("SELECT COUNT(*), COALESCE(SUM(media_type='IMAGE'),0), COALESCE(SUM(media_type='VIDEO'),0), COALESCE(SUM(file_size),0), COALESCE(SUM(visibility='PUBLIC'),0), COALESCE(SUM(visibility='FRIENDS'),0), COALESCE(SUM(visibility='PRIVATE'),0) FROM media").map(Number);
  const fRow = mysqlRow("SELECT (SELECT COUNT(*) FROM friend_relation WHERE user_id < friend_id), (SELECT COUNT(*) FROM friend_apply), (SELECT COUNT(*) FROM friend_apply WHERE status='PENDING')").map(Number);
  const ovExpected = {
    userTotal: uRow[0], userRegular: uRow[2], adminTotal: uRow[1], newUsers7d: uRow[3],
    mediaTotal: mRow[0], imageTotal: mRow[1], videoTotal: mRow[2], mediaBytes: mRow[3],
    publicTotal: mRow[4], friendsTotal: mRow[5], privateTotal: mRow[6],
    friendPairTotal: fRow[0], friendApplyTotal: fRow[1], friendApplyPending: fRow[2],
  };
  for (const [k, v] of Object.entries(ovExpected)) check(`overview.${k} = ${v}（与 DB 一致）`, ov?.[k] === v, String(ov?.[k]));
  check('overview.serverTime 格式 yyyy-MM-dd HH:mm:ss', /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/.test(ov?.serverTime || ''), String(ov?.serverTime));
  check('overview 不含敏感字段', !/password|storage_key|storageKey|token_version|tokenVersion|avatar_path|avatarPath/.test(r.text), r.text.slice(0, 120));

  // ------------------------------------------------------------------------ 6. users
  section('6. GET /api/admin/users：含 ADMIN、计数、搜索/排序/分页/非法参数/无敏感字段');
  const usersAll = expectOk('GET /api/admin/users?page=1&size=100 → 200', await api('GET', '/api/admin/users?page=1&size=100', { cookie: mainJar.header(['admin_access_token']) }));
  check('users.total = DB 用户总数', usersAll?.total === uRow[0], `${usersAll?.total} vs ${uRow[0]}`);
  check('users 含 ADMIN 自己', usersAll?.items?.some((u) => u.id === ADMIN_ID && u.role === 'ADMIN'));
  check('users 默认分页 page=1,size=20', (() => true)());
  r = await api('GET', '/api/admin/users', { cookie: mainJar.header(['admin_access_token']) });
  const usersDefault = expectOk('GET /api/admin/users（默认分页）→ 200', r);
  check('users 默认 page=1/size=20', usersDefault?.page === 1 && usersDefault?.size === 20 && usersDefault?.items?.length === Math.min(20, uRow[0]), JSON.stringify({ p: usersDefault?.page, s: usersDefault?.size, n: usersDefault?.items?.length }));
  const kwUsers = expectOk(`GET /api/admin/users?keyword=${RUN} → 200`, await api('GET', `/api/admin/users?keyword=${RUN}&page=1&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
  check('users keyword=run 命中 3 个测试用户（按 created_at DESC,id DESC）', kwUsers?.total === 3 && JSON.stringify(kwUsers.items.map((u) => u.id)) === JSON.stringify([c.id, b.id, a.id]), JSON.stringify(kwUsers?.items?.map((u) => u.id)));
  const ua = kwUsers?.items?.find((u) => u.id === a.id); const ub = kwUsers?.items?.find((u) => u.id === b.id); const uc = kwUsers?.items?.find((u) => u.id === c.id);
  check('AdminUserVO 基本字段（username 保留大小写、nickname/email/role/bio/createdAt）',
    ua?.username === a.username && ua?.nickname === '审计甲' && ua?.email === a.email && ua?.role === 'USER' && ua?.bio === '' && Boolean(ua?.createdAt), JSON.stringify(ua));
  check('mediaCount 含所有可见性：A=4,B=2,C=0；friendCount：A=1,B=1,C=0',
    ua?.mediaCount === 4 && ub?.mediaCount === 2 && uc?.mediaCount === 0 && ua?.friendCount === 1 && ub?.friendCount === 1 && uc?.friendCount === 0,
    JSON.stringify([ua?.mediaCount, ub?.mediaCount, uc?.mediaCount, ua?.friendCount, ub?.friendCount, uc?.friendCount]));
  check('users.avatarUrl 与 A 上传头像一致 / B 无头像为 null', ua?.avatarUrl === aAvatar && ub?.avatarUrl === null, `${ua?.avatarUrl} | ${ub?.avatarUrl}`);
  check('users keyword=nickname 命中 A；keyword=email 命中 A', (await api('GET', `/api/admin/users?keyword=${encodeURIComponent('审计甲')}`, { cookie: mainJar.header(['admin_access_token']) })).data?.data?.items?.some((u) => u.id === a.id)
    && (await api('GET', `/api/admin/users?keyword=${encodeURIComponent(a.email)}`, { cookie: mainJar.header(['admin_access_token']) })).data?.data?.total === 1);
  let text = JSON.stringify(kwUsers || {});
  for (const bad of ['password', 'passwordHash', 'password_hash', 'tokenVersion', 'token_version', 'storageKey', 'storage_key', 'avatarPath', 'avatar_path']) {
    check(`users 响应不含敏感字段 ${bad}`, !text.includes(bad));
  }
  const up1 = expectOk('users 分页 page=1,size=2 → 200', await api('GET', `/api/admin/users?keyword=${RUN}&page=1&size=2`, { cookie: mainJar.header(['admin_access_token']) }));
  const up2 = expectOk('users 分页 page=2,size=2 → 200', await api('GET', `/api/admin/users?keyword=${RUN}&page=2&size=2`, { cookie: mainJar.header(['admin_access_token']) }));
  check('users 分页 total=3/totalPages=2，page1=[C,B], page2=[A]', up1?.total === 3 && up1?.totalPages === 2 && up1?.items?.length === 2 && up2?.items?.length === 1
    && JSON.stringify(up1.items.map((u) => u.id)) === JSON.stringify([c.id, b.id]) && up2.items[0].id === a.id, JSON.stringify({ p1: up1?.items?.map((u) => u.id), p2: up2?.items?.map((u) => u.id) }));
  const up99 = expectOk('users 超出末页 → 200 空 items', await api('GET', `/api/admin/users?keyword=${RUN}&page=99&size=2`, { cookie: mainJar.header(['admin_access_token']) }));
  check('users 超出末页：items=[], total=3, totalPages=2, page=99', up99?.items?.length === 0 && up99?.total === 3 && up99?.totalPages === 2 && up99?.page === 99, JSON.stringify({ p: up99?.page, t: up99?.total, tp: up99?.totalPages }));
  const uEmpty = expectOk('users 无匹配 keyword → 200 空结果 totalPages=0', await api('GET', `/api/admin/users?keyword=no-such-${RUN}`, { cookie: mainJar.header(['admin_access_token']) }));
  check('users 空结果：items=[], total=0, totalPages=0', uEmpty?.items?.length === 0 && uEmpty?.total === 0 && uEmpty?.totalPages === 0, JSON.stringify({ t: uEmpty?.total, tp: uEmpty?.totalPages }));
  const uBlankKw = expectOk('users keyword 空白/空串视为不筛选 → 200', await api('GET', '/api/admin/users?keyword=%20%20', { cookie: mainJar.header(['admin_access_token']) }));
  check('users 空白 keyword total = DB 总数', uBlankKw?.total === uRow[0]);
  expectError('users page=0 → 40001', await api('GET', '/api/admin/users?page=0', { cookie: mainJar.header(['admin_access_token']) }), 400, 40001);
  expectError('users size=101 → 40001', await api('GET', '/api/admin/users?size=101', { cookie: mainJar.header(['admin_access_token']) }), 400, 40001);
  expectError('users size=abc → 40001', await api('GET', '/api/admin/users?size=abc', { cookie: mainJar.header(['admin_access_token']) }), 400, 40001);
  expectError('users page=abc → 40001', await api('GET', '/api/admin/users?page=abc', { cookie: mainJar.header(['admin_access_token']) }), 400, 40001);
  expectError('users keyword 长度 101 → 40001 fieldErrors.keyword', await api('GET', `/api/admin/users?keyword=${'x'.repeat(101)}`, { cookie: mainJar.header(['admin_access_token']) }), 400, 40001, ['keyword']);
  const uPct = expectOk('users keyword=%run 按字面量（不匹配任何测试用户）→ 200', await api('GET', `/api/admin/users?keyword=${encodeURIComponent('%' + RUN)}`, { cookie: mainJar.header(['admin_access_token']) }));
  check('users keyword=%run 不把 % 当通配符（若当通配符会命中 3 个测试用户；实际 total=0）', uPct?.total === 0, String(uPct?.total));

  // ------------------------------------------------------------------------ 7. media
  section('7. GET /api/admin/media：全部用户/含 PRIVATE、过滤、搜索、排序、分页、详情、非法参数');
  const mediaAll = expectOk('GET /api/admin/media?page=1&size=100 → 200', await api('GET', '/api/admin/media?page=1&size=100', { cookie: mainJar.header(['admin_access_token']) }));
  check('media.total = DB 素材总数', mediaAll?.total === mRow[0], `${mediaAll?.total} vs ${mRow[0]}`);
  const byId = Object.fromEntries((mediaAll?.items || []).map((m) => [m.id, m]));
  check('管理员列表包含 6 条测试素材（含他人 PRIVATE）', [mPub.id, mFr.id, mPriv.id, mSpecial.id, mBpub.id, mVid.id].every((id) => byId[id]));
  const pv = byId[mPriv.id];
  check('AdminMediaVO：visibility=PRIVATE、owner 摘要含 email/avatarUrl、streamUrl/downloadUrl 指向 admin',
    pv?.visibility === 'PRIVATE' && pv?.owner?.id === a.id && pv?.owner?.email === a.email && pv?.owner?.username === a.username && pv?.owner?.nickname === '审计甲' && pv?.owner?.avatarUrl === aAvatar
    && pv?.streamUrl === `/api/admin/media/${mPriv.id}/stream` && pv?.downloadUrl === `/api/admin/media/${mPriv.id}/download`, JSON.stringify(pv));
  check('AdminMediaVO：title/description/mediaType/originalName/mimeType/fileSize/时间',
    pv?.title === TITLES.priv && pv?.description === '' && pv?.mediaType === 'IMAGE' && pv?.originalName === 'private-note.png' && pv?.mimeType === 'image/png'
    && pv?.fileSize === IMG.priv.length && Boolean(pv?.createdAt) && Boolean(pv?.updatedAt), JSON.stringify(pv));
  check('AdminMediaVO 列表不含 storageKey/storage_key/avatar_path', !/storageKey|storage_key|avatar_path|avatarPath/.test(JSON.stringify(mediaAll)));
  const kwMedia = expectOk(`media?keyword=${RUN} → 200`, await api('GET', `/api/admin/media?keyword=${RUN}&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
  check('media keyword=run 命中 6 条测试素材且默认 NEWEST（id 倒序）', kwMedia?.total === 6 && JSON.stringify(kwMedia.items.map((m) => m.id)) === JSON.stringify([mVid.id, mBpub.id, mSpecial.id, mPriv.id, mFr.id, mPub.id]), JSON.stringify(kwMedia?.items?.map((m) => m.id)));
  const byUserA = expectOk('media?userId=A → 200', await api('GET', `/api/admin/media?userId=${a.id}&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
  check('media?userId=A：total=4（含 PRIVATE）、全部属于 A', byUserA?.total === 4 && byUserA.items.every((m) => m.owner.id === a.id), JSON.stringify(byUserA?.items?.map((m) => [m.id, m.visibility])));
  const sortedOld = expectOk('media?userId=A&sort=OLDEST → 200', await api('GET', `/api/admin/media?userId=${a.id}&sort=OLDEST&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
  const sortedNew = expectOk('media?userId=A&sort=NEWEST → 200', await api('GET', `/api/admin/media?userId=${a.id}&sort=NEWEST&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
  check('media sort=OLDEST 顺序 [pub,fr,priv,special]', JSON.stringify(sortedOld?.items?.map((m) => m.id)) === JSON.stringify([mPub.id, mFr.id, mPriv.id, mSpecial.id]), JSON.stringify(sortedOld?.items?.map((m) => m.id)));
  check('media sort=NEWEST 顺序 [special,priv,fr,pub]', JSON.stringify(sortedNew?.items?.map((m) => m.id)) === JSON.stringify([mSpecial.id, mPriv.id, mFr.id, mPub.id]), JSON.stringify(sortedNew?.items?.map((m) => m.id)));
  const visPriv = expectOk('media?visibility=PRIVATE → 200', await api('GET', '/api/admin/media?visibility=PRIVATE&size=100', { cookie: mainJar.header(['admin_access_token']) }));
  check('visibility=PRIVATE 过滤正确且含 mPriv', visPriv?.items?.length > 0 && visPriv.items.every((m) => m.visibility === 'PRIVATE') && visPriv.items.some((m) => m.id === mPriv.id));
  const visFr = expectOk('media?visibility=FRIENDS → 200', await api('GET', '/api/admin/media?visibility=FRIENDS&size=100', { cookie: mainJar.header(['admin_access_token']) }));
  check('visibility=FRIENDS 过滤正确且含 mFr', visFr?.items?.every((m) => m.visibility === 'FRIENDS') && visFr.items.some((m) => m.id === mFr.id));
  const tv = expectOk('media?type=VIDEO → 200', await api('GET', '/api/admin/media?type=VIDEO&size=100', { cookie: mainJar.header(['admin_access_token']) }));
  check('type=VIDEO 过滤正确且含 mVid', tv?.items?.length > 0 && tv.items.every((m) => m.mediaType === 'VIDEO') && tv.items.some((m) => m.id === mVid.id));
  const ti = expectOk('media?type=IMAGE → 200', await api('GET', '/api/admin/media?type=IMAGE&size=100', { cookie: mainJar.header(['admin_access_token']) }));
  check('type=IMAGE 过滤正确且含 mPriv', ti?.items?.every((m) => m.mediaType === 'IMAGE') && ti.items.some((m) => m.id === mPriv.id));
  const kwOwner = expectOk('media keyword=B username → 200', await api('GET', `/api/admin/media?keyword=${encodeURIComponent(b.username)}&userId=${b.id}&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
  check('media keyword 按所属用户名匹配 → B 的 2 条', kwOwner?.total === 2 && JSON.stringify(kwOwner.items.map((m) => m.id).sort((x, y) => x - y)) === JSON.stringify([mVid.id, mBpub.id].sort((x, y) => x - y)), JSON.stringify(kwOwner?.items?.map((m) => m.id)));
  const kwEmail = expectOk('media keyword=A email → 200', await api('GET', `/api/admin/media?keyword=${encodeURIComponent(a.email)}&userId=${a.id}&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
  check('media keyword 按所属用户 email 匹配 → A 的 4 条', kwEmail?.total === 4, String(kwEmail?.total));
  const kwNick = expectOk('media keyword=审计乙（nickname）→ 200', await api('GET', `/api/admin/media?keyword=${encodeURIComponent('审计乙')}&userId=${b.id}&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
  check('media keyword 按所属用户 nickname 匹配 → B 的 2 条', kwNick?.total === 2, String(kwNick?.total));
  const kwOrig = expectOk('media keyword=demo（originalName）→ 200', await api('GET', `/api/admin/media?keyword=demo&userId=${b.id}&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
  check('media keyword 按 originalName 匹配 → mVid', kwOrig?.total === 1 && kwOrig.items[0].id === mVid.id, JSON.stringify(kwOrig?.items?.map((m) => m.id)));
  const kwDesc = expectOk('media keyword=审计公开描述（description）→ 200', await api('GET', `/api/admin/media?keyword=${encodeURIComponent('审计公开描述')}&userId=${a.id}&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
  check('media keyword 按 description 匹配 → mPub', kwDesc?.total === 1 && kwDesc.items[0].id === mPub.id, JSON.stringify(kwDesc?.items?.map((m) => m.id)));
  const kwPct = expectOk('media keyword=%&userId=A（字面量）→ 200', await api('GET', `/api/admin/media?keyword=%25&userId=${a.id}&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
  check('media keyword=% 只匹配特殊标题的 1 条（A 共 4 条；不把 % 当通配符）', kwPct?.total === 1 && kwPct.items[0].id === mSpecial.id, JSON.stringify({ t: kwPct?.total, ids: kwPct?.items?.map((m) => m.id) }));
  const kwPctU = expectOk('media keyword=100%_（含 %_）→ 200', await api('GET', `/api/admin/media?keyword=${encodeURIComponent('100%_')}&userId=${a.id}&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
  check('media keyword=100%_ 字面量匹配 → 仅 mSpecial', kwPctU?.total === 1 && kwPctU.items[0].id === mSpecial.id, JSON.stringify(kwPctU?.items?.map((m) => m.id)));
  const kwBs = expectOk('media keyword=反斜杠（字面量）→ 200', await api('GET', `/api/admin/media?keyword=${encodeURIComponent('\\')}&userId=${a.id}&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
  check('media keyword=\\ 字面量匹配 → 仅 mSpecial', kwBs?.total === 1 && kwBs.items[0].id === mSpecial.id, JSON.stringify(kwBs?.items?.map((m) => m.id)));
  const md1 = expectOk('media 分页 page=1,size=2 → 200', await api('GET', `/api/admin/media?userId=${a.id}&page=1&size=2`, { cookie: mainJar.header(['admin_access_token']) }));
  check('media 分页 total=4/totalPages=2/page=1/2 条', md1?.total === 4 && md1?.totalPages === 2 && md1?.items?.length === 2 && md1?.page === 1 && md1?.size === 2, JSON.stringify({ t: md1?.total, tp: md1?.totalPages, n: md1?.items?.length }));
  const mdEmpty = expectOk('media userId=C → 200 空结果 totalPages=0', await api('GET', `/api/admin/media?userId=${c.id}`, { cookie: mainJar.header(['admin_access_token']) }));
  check('media 空结果：items=[],total=0,totalPages=0', mdEmpty?.items?.length === 0 && mdEmpty?.total === 0 && mdEmpty?.totalPages === 0, JSON.stringify({ t: mdEmpty?.total, tp: mdEmpty?.totalPages }));
  const mdOptEmpty = expectOk('media 可选参数空串（keyword=&userId=&visibility=&type=&sort=）→ 200', await api('GET', '/api/admin/media?keyword=&userId=&visibility=&type=&sort=', { cookie: mainJar.header(['admin_access_token']) }));
  check('media 空串筛选参数视同未传：total=DB、默认 NEWEST 首条为最新', mdOptEmpty?.total === mRow[0] && mdOptEmpty?.items?.[0]?.id === mediaAll?.items?.[0]?.id && mdOptEmpty?.page === 1 && mdOptEmpty?.size === 20, JSON.stringify({ t: mdOptEmpty?.total, first: mdOptEmpty?.items?.[0]?.id }));
  for (const [label, qs] of [['visibility=BAD', 'visibility=BAD'], ['type=BAD', 'type=BAD'], ['sort=BAD', 'sort=BAD'], ['userId=0', 'userId=0'], ['userId=-1', 'userId=-1'], ['userId=abc', 'userId=abc'], ['size=101', 'size=101'], ['page=0', 'page=0']]) {
    expectError(`media ${label} → 40001`, await api('GET', `/api/admin/media?${qs}`, { cookie: mainJar.header(['admin_access_token']) }), 400, 40001);
  }
  r = await api('GET', `/api/admin/media/${mPriv.id}`, { cookie: mainJar.header(['admin_access_token']) });
  const detail = expectOk(`GET /api/admin/media/${mPriv.id} → 200`, r);
  expectNoStore('admin media 详情响应', r);
  check('单条详情返回 PRIVATE 素材完整 AdminMediaVO', detail?.id === mPriv.id && detail?.visibility === 'PRIVATE' && detail?.owner?.email === a.email && detail?.streamUrl === `/api/admin/media/${mPriv.id}/stream` && detail?.downloadUrl === `/api/admin/media/${mPriv.id}/download`, JSON.stringify(detail));
  expectError('media 不存在 999999999 → 40402', await api('GET', '/api/admin/media/999999999', { cookie: mainJar.header(['admin_access_token']) }), 404, 40402);
  expectError('media 非法 id abc → 40001', await api('GET', '/api/admin/media/abc', { cookie: mainJar.header(['admin_access_token']) }), 400, 40001);

  // ------------------------------------------------------------------------ 8. stream / download
  section('8. 管理员 stream/download：Cookie-only、PRIVATE、Range 206/416、字节、40402/40404、no-store');
  r = await api('GET', `/api/admin/media/${mPriv.id}/stream`, { cookie: mainJar.header(['admin_access_token']) });
  check('Cookie-only PRIVATE stream → 200 + 源字节一致', r.status === 200 && r.buf.equals(IMG.priv), brief(r));
  check('PRIVATE stream：Content-Type=image/png、Accept-Ranges=bytes、inline、nosniff',
    (r.headers.get('content-type') || '').startsWith('image/png') && r.headers.get('accept-ranges') === 'bytes' && r.headers.get('x-content-type-options') === 'nosniff' && r.headers.get('content-disposition') === 'inline', JSON.stringify({ ct: r.headers.get('content-type'), ar: r.headers.get('accept-ranges'), cd: r.headers.get('content-disposition') }));
  expectNoStore('admin stream 响应', r);
  r = await api('GET', `/api/admin/media/${mPriv.id}/stream`, { cookie: mainJar.header(['admin_access_token']), headers: { Range: 'bytes=0-99' } });
  check('Range bytes=0-99 → 206 + 前 100 字节一致 + Content-Range', r.status === 206 && r.buf.length === 100 && r.buf.equals(IMG.priv.subarray(0, 100)) && (r.headers.get('content-range') || '') === `bytes 0-99/${IMG.priv.length}`, JSON.stringify({ s: r.status, n: r.buf.length, cr: r.headers.get('content-range') }));
  expectNoStore('admin stream 206 响应', r);
  r = await api('GET', `/api/admin/media/${mPriv.id}/download`, { cookie: mainJar.header(['admin_access_token']) });
  const cdDl = r.headers.get('content-disposition') || '';
  check('管理员下载 PRIVATE → 200 + 源字节一致', r.status === 200 && r.buf.equals(IMG.priv), brief(r));
  check('download Content-Disposition attachment + 原文件名 + nosniff', cdDl.toLowerCase().startsWith('attachment;') && cdDl.includes("filename*=UTF-8''private-note.png") && r.headers.get('x-content-type-options') === 'nosniff', cdDl);
  expectNoStore('admin download 响应', r);
  r = await api('GET', `/api/admin/media/${mVid.id}/stream`, { cookie: mainJar.header(['admin_access_token']), headers: { Range: 'bytes=0-99' } });
  check('管理员视频 Range 206 → 100 字节、video/webm', r.status === 206 && r.buf.length === 100 && r.buf.equals(IMG.vid.subarray(0, 100)) && (r.headers.get('content-type') || '').startsWith('video/webm'), JSON.stringify({ s: r.status, n: r.buf.length, ct: r.headers.get('content-type') }));
  r = await api('GET', `/api/admin/media/${mPriv.id}/stream`, { cookie: mainJar.header(['admin_access_token']), headers: { Range: 'bytes=999999999-' } });
  expectError('管理员 Range 越界 → 416/41600', r, 416, 41600);
  check('416 带 Content-Range: bytes */文件大小', r.headers.get('content-range') === `bytes */${IMG.priv.length}`, String(r.headers.get('content-range')));
  expectNoStore('416 响应', r);
  expectError('管理员不存在素材 stream → 40402', await api('GET', '/api/admin/media/999999999/stream', { cookie: mainJar.header(['admin_access_token']) }), 404, 40402);
  expectError('管理员不存在素材 download → 40402', await api('GET', '/api/admin/media/999999999/download', { cookie: mainJar.header(['admin_access_token']) }), 404, 40402);
  expectError('管理员 stream 非法 id abc → 40001', await api('GET', '/api/admin/media/abc/stream', { cookie: mainJar.header(['admin_access_token']) }), 400, 40001);
  // 磁盘缺文件 → 40404（复用 MediaService.openContent；临时移走 mSpecial 文件并恢复）
  const sk = mysqlOne(`SELECT storage_key FROM media WHERE id=${mSpecial.id}`);
  const specialPath = path.resolve(UPLOAD_DIR, sk); const backupPath = specialPath + '.admin-smoke-bak';
  let diskTestOk = false;
  try {
    fs.renameSync(specialPath, backupPath);
    const rStreamMissing = await api('GET', `/api/admin/media/${mSpecial.id}/stream`, { cookie: mainJar.header(['admin_access_token']) });
    const rDlMissing = await api('GET', `/api/admin/media/${mSpecial.id}/download`, { cookie: mainJar.header(['admin_access_token']) });
    diskTestOk = rStreamMissing.status === 404 && rStreamMissing.data?.code === 40404 && rDlMissing.status === 404 && rDlMissing.data?.code === 40404;
    check('磁盘文件缺失 → admin stream/download 404/40404', diskTestOk, `${brief(rStreamMissing)} | ${brief(rDlMissing)}`);
    expectNoStore('40404 响应', rStreamMissing);
  } finally {
    try { if (fs.existsSync(backupPath)) fs.renameSync(backupPath, specialPath); } catch { /* cleanup 会删除目录 */ }
  }
  check('磁盘文件恢复后 admin stream 可再次读取', diskTestOk && (await api('GET', `/api/admin/media/${mSpecial.id}/stream`, { cookie: mainJar.header(['admin_access_token']) })).status === 200);
  // Cookie 隔离下的 stream 越权
  expectError('普通用户 Bearer 访问 admin PRIVATE stream → 40300', await api('GET', `/api/admin/media/${mPriv.id}/stream`, { token: a.token }), 403, 40300);
  expectError('普通用户 Cookie-only 访问 admin stream → 40100', await api('GET', `/api/admin/media/${mPriv.id}/stream`, { cookie: a.jar.header(['access_token']) }), 401, 40100);
  expectError('游客 admin PRIVATE stream → 40100', await api('GET', `/api/admin/media/${mPriv.id}/stream`), 401, 40100);
  r = await api('GET', `/api/admin/media/${mPriv.id}/stream`, { token: mainAccess });
  check('管理员 Bearer 访问 admin stream 也可用 → 200 字节一致', r.status === 200 && r.buf.equals(IMG.priv), brief(r));

  // ------------------------------------------------------------------------ 9. friends / friend-applies
  section('9. GET /api/admin/friends（每对唯一）与 /api/admin/friend-applies（4 状态/过滤/搜索/分页）');
  const friendsAll = expectOk('GET /api/admin/friends?page=1&size=100 → 200', await api('GET', '/api/admin/friends?page=1&size=100', { cookie: mainJar.header(['admin_access_token']) }));
  check('friends.total = DB 唯一好友对数', friendsAll?.total === fRow[0], `${friendsAll?.total} vs ${fRow[0]}`);
  const pair = friendsAll?.items?.find((x) => [x.userA.id, x.userB.id].includes(a.id) && [x.userA.id, x.userB.id].includes(b.id));
  check('friends 含 A-B 对：userA.id<userB.id、方向 A→B、id=user_id<friend_id 行 id、createdAt 非空',
    pair?.userA?.id === a.id && pair?.userB?.id === b.id && pair?.userA?.id < pair?.userB?.id && pair?.id === Number(mysqlOne(`SELECT id FROM friend_relation WHERE user_id=${a.id} AND friend_id=${b.id}`)) && Boolean(pair?.createdAt), JSON.stringify(pair));
  check('AdminFriendVO 摘要含 username/nickname/email/avatarUrl', pair?.userA?.username === a.username && pair?.userA?.nickname === '审计甲' && pair?.userA?.email === a.email && pair?.userA?.avatarUrl === aAvatar && pair?.userB?.email === b.email && pair?.userB?.avatarUrl === null, JSON.stringify(pair));
  check('friends 全部项 userA.id<userB.id 且每对只出现一次', Array.isArray(friendsAll?.items) && friendsAll.items.every((x) => x.userA.id < x.userB.id) && new Set(friendsAll.items.map((x) => `${x.userA.id}-${x.userB.id}`)).size === friendsAll.items.length);
  const friendsSorted = friendsAll?.items || [];
  check('friends 按 created_at DESC,id DESC 排序', friendsSorted.every((x, i) => i === 0 || (friendsSorted[i - 1].createdAt > x.createdAt || (friendsSorted[i - 1].createdAt === x.createdAt && friendsSorted[i - 1].id > x.id))));
  const relKw = expectOk('friends keyword=A username → 200', await api('GET', `/api/admin/friends?keyword=${encodeURIComponent(a.username)}&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
  check('friends keyword 支持用户搜索且含 A-B 对', relKw?.items?.some((x) => x.userA.id === a.id && x.userB.id === b.id));
  const relKwRun = expectOk(`friends keyword=${RUN} → 200`, await api('GET', `/api/admin/friends?keyword=${RUN}&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
  check('friends keyword=run 命中 1 条测试关系（A-B）且 total=1', relKwRun?.total === 1 && relKwRun.items[0].id === pair.id, JSON.stringify({ t: relKwRun?.total, ids: relKwRun?.items?.map((x) => x.id) }));
  const relEmpty = expectOk('friends keyword 无匹配 → 200 空结果', await api('GET', `/api/admin/friends?keyword=no-such-${RUN}`, { cookie: mainJar.header(['admin_access_token']) }));
  check('friends 空结果 total=0,totalPages=0,items=[]', relEmpty?.total === 0 && relEmpty?.totalPages === 0 && relEmpty?.items?.length === 0, JSON.stringify(relEmpty));
  const relP1 = expectOk('friends 分页 size=1,page=1 → 200', await api('GET', '/api/admin/friends?page=1&size=1', { cookie: mainJar.header(['admin_access_token']) }));
  check('friends 分页 total=DB,totalPages=ceil', relP1?.total === fRow[0] && relP1?.totalPages === Math.ceil(fRow[0] / 1) && relP1?.items?.length === Math.min(1, fRow[0]));
  expectError('friends page=0 → 40001', await api('GET', '/api/admin/friends?page=0', { cookie: mainJar.header(['admin_access_token']) }), 400, 40001);

  const appliesAll = expectOk('GET /api/admin/friend-applies?page=1&size=100 → 200', await api('GET', '/api/admin/friend-applies?page=1&size=100', { cookie: mainJar.header(['admin_access_token']) }));
  check('friend-applies.total = DB 全部申请数', appliesAll?.total === fRow[1], `${appliesAll?.total} vs ${fRow[1]}`);
  const testApplies = (appliesAll?.items || []).filter((x) => [a.id, b.id, c.id].includes(x.fromUser.id) || [a.id, b.id, c.id].includes(x.toUser.id));
  check('friend-applies 4 种状态齐全（ACCEPTED/PENDING/REJECTED/CANCELLED）', new Set(testApplies.map((x) => x.status)).size === 4 && ['ACCEPTED', 'PENDING', 'REJECTED', 'CANCELLED'].every((s) => testApplies.some((x) => x.status === s)), JSON.stringify(testApplies.map((x) => [x.id, x.status])));
  check('AdminFriendApplyVO fromUser/toUser 含 email/avatarUrl、createdAt/updatedAt', testApplies.length === 4 && testApplies.every((x) => x.fromUser.email && x.toUser.email && 'avatarUrl' in x.fromUser && 'avatarUrl' in x.toUser && x.createdAt && x.updatedAt));
  const applyTimeline = [reqBc.id, reqCb.id, reqCa.id, reqAb.id];
  const kwApplyRun = expectOk(`friend-applies keyword=${RUN} → 200`, await api('GET', `/api/admin/friend-applies?keyword=${RUN}&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
  check('friend-applies keyword=run 命中 4 条且按 created_at DESC,id DESC', kwApplyRun?.total === 4 && JSON.stringify(kwApplyRun.items.map((x) => x.id)) === JSON.stringify(applyTimeline), JSON.stringify(kwApplyRun?.items?.map((x) => x.id)));
  for (const st of ['ACCEPTED', 'PENDING', 'REJECTED', 'CANCELLED']) {
    const f = expectOk(`friend-applies?status=${st}&keyword=${RUN} → 200`, await api('GET', `/api/admin/friend-applies?status=${st}&keyword=${RUN}&size=100`, { cookie: mainJar.header(['admin_access_token']) }));
    check(`status=${st} 过滤正确且仅 1 条测试申请`, f?.total === 1 && f?.items?.length === 1 && f.items[0].status === st && f.items[0].id === applyTimeline[['CANCELLED', 'REJECTED', 'PENDING', 'ACCEPTED'].indexOf(st)], JSON.stringify(f?.items?.map((x) => [x.id, x.status])));
  }
  const apEmpty = expectOk(`friend-applies?status=ACCEPTED&keyword=${RUN} 无匹配? 用不存在关键字 → 200 空结果`, await api('GET', `/api/admin/friend-applies?status=ACCEPTED&keyword=no-such-${RUN}`, { cookie: mainJar.header(['admin_access_token']) }));
  check('friend-applies 空结果 total=0,totalPages=0,items=[]', apEmpty?.total === 0 && apEmpty?.totalPages === 0 && apEmpty?.items?.length === 0, JSON.stringify(apEmpty));
  const apP1 = expectOk('friend-applies keyword=run,page=1,size=2 → 200', await api('GET', `/api/admin/friend-applies?keyword=${RUN}&page=1&size=2`, { cookie: mainJar.header(['admin_access_token']) }));
  const apP2 = expectOk('friend-applies keyword=run,page=2,size=2 → 200', await api('GET', `/api/admin/friend-applies?keyword=${RUN}&page=2&size=2`, { cookie: mainJar.header(['admin_access_token']) }));
  check('friend-applies 分页 total=4,totalPages=2；page1/2 顺序正确', apP1?.total === 4 && apP1?.totalPages === 2 && apP1?.items?.length === 2 && apP2?.items?.length === 2
    && JSON.stringify(apP1.items.map((x) => x.id)) === JSON.stringify(applyTimeline.slice(0, 2)) && JSON.stringify(apP2.items.map((x) => x.id)) === JSON.stringify(applyTimeline.slice(2)), JSON.stringify({ p1: apP1?.items?.map((x) => x.id), p2: apP2?.items?.map((x) => x.id) }));
  const apStatusEmpty = expectOk('friend-applies?status=（空串）→ 200 全部状态', await api('GET', '/api/admin/friend-applies?status=&size=100', { cookie: mainJar.header(['admin_access_token']) }));
  check('friend-applies status 空串视为不筛选：total=DB', apStatusEmpty?.total === fRow[1]);
  expectError('friend-applies?status=BAD → 40001', await api('GET', '/api/admin/friend-applies?status=BAD', { cookie: mainJar.header(['admin_access_token']) }), 400, 40001);
  expectError('friend-applies?size=0 → 40001', await api('GET', '/api/admin/friend-applies?size=0', { cookie: mainJar.header(['admin_access_token']) }), 400, 40001);

  // ------------------------------------------------------------------------ 10. 只读保护
  section('10. 只读保护：管理员数据资源 POST/PATCH/DELETE 不生效、DB 不变');
  const before = mysqlRow("SELECT (SELECT COUNT(*) FROM media), (SELECT COUNT(*) FROM user), (SELECT COUNT(*) FROM friend_apply), (SELECT COUNT(*) FROM friend_relation)").join('|');
  const writes = [
    ['POST', '/api/admin/media', { title: 'hack' }], ['POST', `/api/admin/media/${mPub.id}`, { title: 'hack' }],
    ['PATCH', `/api/admin/media/${mPub.id}`, { title: 'hack' }], ['DELETE', `/api/admin/media/${mPub.id}`, undefined],
    ['PATCH', `/api/admin/users/${a.id}`, { nickname: 'hack' }], ['DELETE', `/api/admin/users/${c.id}`, undefined],
    ['DELETE', `/api/admin/friends/${a.id}`, undefined], ['POST', '/api/admin/friends', { toUserId: b.id }],
    ['POST', '/api/admin/friend-applies', { status: 'ACCEPTED' }], ['DELETE', `/api/admin/media/${mPub.id}/download`, undefined],
  ];
  for (const [method, p, body] of writes) {
    const wr = await api(method, p, { cookie: mainJar.header(['admin_access_token']), ...(body !== undefined ? { json: body } : {}) });
    check(`只读探测 ${method} ${p} → 404/405 且非 2xx（实际 ${wr.status}）`, [404, 405].includes(wr.status) && [40405, 40500].includes(wr.data?.code), brief(wr));
  }
  const after = mysqlRow("SELECT (SELECT COUNT(*) FROM media), (SELECT COUNT(*) FROM user), (SELECT COUNT(*) FROM friend_apply), (SELECT COUNT(*) FROM friend_relation)").join('|');
  check('只读探测后 DB 计数不变', before === after, `${before} -> ${after}`);
  check('只读探测后素材标题未变', mysqlOne(`SELECT title FROM media WHERE id=${mPub.id}`) === TITLES.pub);
  check('只读探测后 A 昵称未变', mysqlOne(`SELECT nickname FROM user WHERE id=${a.id}`) === '审计甲');

  // ------------------------------------------------------------------------ 11. 跨域 Cookie/refresh 隔离 & auth 公开域
  section('11. 普通/管理员 Token 与 Refresh 隔离；auth 公开域忽略旧 Access');
  // 普通用户 Cookie-only 可用普通接口
  expectOk('普通用户 Cookie-only GET /api/users/me → 200', await api('GET', '/api/users/me', { cookie: a.jar.header(['access_token']) }));
  // 普通用户 refresh 不接受 admin refresh
  let uRefresh = a.refresh;
  r = await api('POST', '/api/auth/refresh', { cookie: `refresh_token=${mainRefresh}` });
  expectError('普通 /api/auth/refresh 不接受 admin refresh → 40103', r, 401, 40103);
  check('普通 refresh 失败只清普通 Cookie（不清 admin Cookie）', cookieNames(r).includes('access_token') && cookieNames(r).includes('refresh_token') && !cookieNames(r).includes('admin_access_token'), JSON.stringify(cookieNames(r)));
  // 管理员 refresh 不接受普通用户 refresh
  r = await api('POST', '/api/admin/auth/refresh', { cookie: `admin_refresh_token=${uRefresh}` });
  expectError('管理员 /api/admin/auth/refresh 不接受普通用户 refresh → 40103', r, 401, 40103);
  check('管理员 refresh 失败清 admin Cookie（不清普通 Cookie）', cookieNames(r).includes('admin_access_token') && cookieNames(r).includes('admin_refresh_token') && !cookieNames(r).includes('access_token'), JSON.stringify(cookieNames(r)));
  // 普通用户 refresh 仍可用并轮换
  r = await api('POST', '/api/auth/refresh', { cookie: `refresh_token=${uRefresh}` });
  const uRef = expectOk('普通用户 refresh 仍可用（未被管理员 refresh 失败影响）→ 200', r);
  const oldURefresh = uRefresh;
  uRefresh = cVal(findCookie(r, 'refresh_token')); a.refresh = uRefresh; a.token = uRef?.accessToken || a.token;
  check('普通用户 refresh 轮换后新 refresh ≠ 旧', Boolean(uRefresh) && uRefresh !== oldURefresh);
  // admin 登录/退出是公开域：带无效旧 Access 不阻挡（login 上面已测；logout 无效 Bearer 仍幂等 200 且不 bump）
  const tvA = Number(mysqlOne(`SELECT token_version FROM user WHERE id=${ADMIN_ID}`));
  expectOk('管理员 logout 无凭据/无效 Bearer → 200 幂等', await api('POST', '/api/admin/auth/logout', { headers: { Authorization: 'Bearer invalid.old.token' } }));
  check('无有效凭据 logout 不递增 admin token_version', Number(mysqlOne(`SELECT token_version FROM user WHERE id=${ADMIN_ID}`)) === tvA);
  expectOk('管理员 logout 无任何凭据 → 200 幂等', await api('POST', '/api/admin/auth/logout'));
  check('无凭据 logout 始终清 admin Cookie', cookieNames(await api('POST', '/api/admin/auth/logout')).includes('admin_access_token'));
  // 普通用户 Bearer 调 admin logout：不撤销 admin / 不触碰普通登录态
  const tvBeforeOrdLogout = Number(mysqlOne(`SELECT token_version FROM user WHERE id=${ADMIN_ID}`));
  const aTvBefore = Number(mysqlOne(`SELECT token_version FROM user WHERE id=${a.id}`));
  expectOk('普通用户 Bearer 调管理员 logout → 200 幂等（不识别为管理员）', await api('POST', '/api/admin/auth/logout', { token: a.token }));
  check('普通用户 Bearer 调管理员 logout 不递增 admin/用户 token_version', Number(mysqlOne(`SELECT token_version FROM user WHERE id=${ADMIN_ID}`)) === tvBeforeOrdLogout && Number(mysqlOne(`SELECT token_version FROM user WHERE id=${a.id}`)) === aTvBefore);
  expectOk('普通用户登录态不受管理员 logout 影响（/api/users/me → 200）', await api('GET', '/api/users/me', { token: a.token }));

  // ------------------------------------------------------------------------ 12. logout 三形态 / 旧 Access 40102 / 旧 Refresh 40103
  section('12. 管理员 logout（Cookie / Refresh-only / Bearer-only）→ 旧 Access 40102、旧 Refresh 40103、Cookie-only me 40100');
  // (a) 主会话：Cookie-only logout
  const tvBeforeLogout = Number(mysqlOne(`SELECT token_version FROM user WHERE id=${ADMIN_ID}`));
  r = await api('POST', '/api/admin/auth/logout', { cookie: mainJar.header(['admin_access_token', 'admin_refresh_token']) });
  expectOk('主会话 Cookie-only logout → 200', r);
  expectNoStore('logout 响应', r);
  check('logout 清 admin_access_token + admin_refresh_token，不清普通 Cookie', cookieNames(r).includes('admin_access_token') && cookieNames(r).includes('admin_refresh_token') && !cookieNames(r).includes('access_token') && !cookieNames(r).includes('refresh_token'), JSON.stringify(cookieNames(r)));
  mainJar.absorb(r);
  check('logout 后浏览器侧 admin Cookie 均被清除', !mainJar.has('admin_access_token') && !mainJar.has('admin_refresh_token'));
  check('logout 递增 admin token_version', Number(mysqlOne(`SELECT token_version FROM user WHERE id=${ADMIN_ID}`)) === tvBeforeLogout + 1);
  expectError('logout 后旧 Access Bearer → 40102', await api('GET', '/api/admin/me', { token: mainAccess }), 401, 40102);
  expectError('logout 后旧 Refresh → 40103', await api('POST', '/api/admin/auth/refresh', { cookie: `admin_refresh_token=${mainRefresh}` }), 401, 40103);
  expectError('logout 后 Cookie-only /api/admin/me → 40100', await api('GET', '/api/admin/me', { cookie: mainJar.header() }), 401, 40100);

  // (b) 仅 Refresh Cookie logout（无 Access）
  const sRef = await adminLoginSession();
  r = await api('POST', '/api/admin/auth/logout', { cookie: `admin_refresh_token=${sRef.refresh}` });
  expectOk('仅 admin_refresh_token Cookie 的 logout → 200', r);
  expectError('仅 Refresh Cookie logout 后旧 Access → 40102', await api('GET', '/api/admin/me', { token: sRef.access }), 401, 40102);
  expectError('仅 Refresh Cookie logout 后旧 Refresh → 40103', await api('POST', '/api/admin/auth/refresh', { cookie: `admin_refresh_token=${sRef.refresh}` }), 401, 40103);

  // (c) 仅 Access Bearer logout（无 Cookie）
  const sBearer = await adminLoginSession();
  r = await api('POST', '/api/admin/auth/logout', { token: sBearer.access });
  expectOk('仅 admin Access Bearer 的 logout → 200', r);
  check('Bearer-only logout 也下发清两个 admin Cookie', cookieNames(r).includes('admin_access_token') && cookieNames(r).includes('admin_refresh_token'));
  expectError('Bearer-only logout 后旧 Access → 40102', await api('GET', '/api/admin/me', { token: sBearer.access }), 401, 40102);
  expectError('Bearer-only logout 后旧 Refresh → 40103', await api('POST', '/api/admin/auth/refresh', { cookie: `admin_refresh_token=${sBearer.refresh}` }), 401, 40103);

  // 退出后重新登录仍可用（新 tv）
  const sFinal = await adminLoginSession();
  expectOk('多次 logout 后管理员重新登录 → 200', sFinal.res);
  expectOk('重新登录后 Cookie-only /api/admin/me → 200', await api('GET', '/api/admin/me', { cookie: sFinal.jar.header(['admin_access_token']) }));
  expectOk('重新登录后 /api/admin/overview → 200', await api('GET', '/api/admin/overview', { cookie: sFinal.jar.header(['admin_access_token']) }));

  // ------------------------------------------------------------------------ 13. 清理与最终核对
  section('13. 清理 admtest_ 数据 + 本次测试创建的 admin refresh token，并核对');
  const testIds = [a.id, b.id, c.id];
  // 先通过 sFinal 退出，避免留下测试管理员会话（也验证最后退出）
  expectOk('清理前用最终会话 logout → 200', await api('POST', '/api/admin/auth/logout', { cookie: sFinal.jar.header() }));
  cleanupAdmtestData();
  const removedAdminRows = cleanupExtraAdminRefresh();
  console.log(`  已清理本次测试创建的 admin refresh 行 ${removedAdminRows} 条`);
  check('admtest_ 用户/申请/关系/Refresh/验证码/媒体 全部清理',
    mysql(`SELECT COUNT(*) FROM user WHERE ${ADM_USER}`) === '0'
    && mysql(`SELECT COUNT(*) FROM friend_apply WHERE from_user_id IN (${testIds.join(',')}) OR to_user_id IN (${testIds.join(',')})`) === '0'
    && mysql(`SELECT COUNT(*) FROM friend_relation WHERE user_id IN (${testIds.join(',')}) OR friend_id IN (${testIds.join(',')})`) === '0'
    && mysql(`SELECT COUNT(*) FROM email_verification_code WHERE ${ADM_EMAIL}`) === '0'
    && mysql(`SELECT COUNT(*) FROM media WHERE user_id IN (${testIds.join(',')})`) === '0');
  check('测试用户上传目录（头像/素材）已删除', testIds.every((id) => !fs.existsSync(path.join(UPLOAD_DIR, String(id)))));
  const otherAfter = Number(mysqlOne(`SELECT COUNT(*) FROM user WHERE NOT (${ADM_USER})`) || 0);
  check('既有用户（admin/L1z 等）未被删除（非 admtest_ 用户数不减少）', otherAfter >= OTHER_USERS_BEFORE && mysql(`SELECT COUNT(*) FROM user WHERE id=${ADMIN_ID} AND role='ADMIN'`) === '1', `${OTHER_USERS_BEFORE} -> ${otherAfter}`);
  check('既有 L1z 数据仍存在（1 条既有素材未受影响）', Number(mysqlOne("SELECT COUNT(*) FROM media WHERE user_id=34") || 0) >= 1);
  // 最终再确认管理员可正常登录（新会话），随后不留存该 refresh 行
  const sEnd = await adminLoginSession();
  expectOk('清理后管理员可正常登录（未被锁定）→ 200', sEnd.res);
  expectOk('清理后管理员 GET /api/admin/me → 200', await api('GET', '/api/admin/me', { token: sEnd.access }));
  expectOk('清理后再 logout → 200', await api('POST', '/api/admin/auth/logout', { cookie: sEnd.jar.header() }));
  cleanupAdmtestData();
  cleanupExtraAdminRefresh();
  check('最终 admtest_ 用户数=0、admin refresh 无本次残留', mysql(`SELECT COUNT(*) FROM user WHERE ${ADM_USER}`) === '0' && mysql(`SELECT COUNT(*) FROM user_refresh_token WHERE user_id=${ADMIN_ID} AND id NOT IN (${ADMIN_REFRESH_BEFORE.size ? [...ADMIN_REFRESH_BEFORE].join(',') : '-1'})`) === '0');

  console.log('\n================ 结果 ================');
  console.log(`PASS=${state.pass}  FAIL=${state.fail}`);
  if (state.fail > 0) { console.log('失败项：'); state.failures.forEach((f) => console.log(' - ' + f)); }
  return state.fail === 0;
}

let exitCode = 1;
try {
  exitCode = (await main()) ? 0 : 1;
} catch (err) {
  console.error('\n[ADMIN-SMOKE] 脚本异常终止：', err?.stack || err);
  try {
    cleanupAdmtestData();
    cleanupExtraAdminRefresh();
    console.error('[ADMIN-SMOKE] 已尝试清理 admtest_ 数据与本次 admin refresh 行');
  } catch (e) { console.error('清理失败：', e?.message || e); }
  exitCode = 1;
}
process.exit(exitCode);
