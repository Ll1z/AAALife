// ============================================================================
// AAALife 第 2 期 · 好友体系端到端冒烟（真实 HTTP + MySQL + 日志取码）
//
// 用法（后端已启动，默认 http://127.0.0.1:8080；SMTP_ENABLED=false 时从日志取码）：
//   node scripts/friend-smoke.mjs
//   node scripts/friend-smoke.mjs --base-url http://127.0.0.1:8080 --log-file logs/aaalife-backend.log
//
// 覆盖：游客/管理员拦截；friend status 参数校验；发送申请（自己/管理员/不存在/40910/40912/40911）；
//       accept/reject/cancel 完整状态机与 40321/40322/40410/40913 顺序；重复申请/被拒/撤销后可重发；
//       好友列表/申请列表/状态/倒序；好友关系双向两行（同一 created_at）；删除好友 40411 与历史保留；
//       删除后重加；多好友排序；FRIENDS 权限即时生效（列表/详情/stream/download/主页 isFriend）；
//       PRIVATE 对好友始终不可见；并发双向发送只产生一个 PENDING；并发 accept 仅一个成功。
//
// 仅操作 fr_ 前缀（Fr_Alice/Fr_Bob/Fr_Carol/Fr_Dave）的测试用户并在开始与结束（异常也）清理；
// 不触碰 admin、既有用户（如 L1z）与前端数据。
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
const ALLOWED_ORIGIN = (env.CORS_ALLOWED_ORIGINS || '').split(',').map((s) => s.trim()).filter(Boolean)[0] || 'http://localhost:5173';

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
function brief(r) { return `HTTP ${r.status} ${String(r.text || '').slice(0, 240).replace(/\s+/g, ' ')}`; }
function fieldError(r, field) { return r?.data?.data?.fieldErrors?.[field]; }
function expectError(name, r, status, code, fields = []) {
  const shapeOk = r.data && typeof r.data === 'object' && typeof r.data.code === 'number' && typeof r.data.message === 'string' && 'data' in r.data;
  check(`${name} → HTTP ${status} / code ${code}`, r.status === status && r.data?.code === code && shapeOk, brief(r));
  for (const f of fields) {
    check(`${name} → data.fieldErrors.${f}`, typeof fieldError(r, f) === 'string' && fieldError(r, f).length > 0, JSON.stringify(r.data?.data?.fieldErrors ?? null));
  }
  return r;
}
function expectOk(name, r, status = 200) {
  check(name, r.status === status && r.data?.code === 0, brief(r));
  return r.data?.data;
}
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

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
const FR_USER = "LOWER(LEFT(username, 3)) = 'fr_'";
const FR_EMAIL = "LOWER(LEFT(email, 3)) = 'fr_'";

function cleanupFriendData() {
  let ids = [];
  try {
    const out = mysql(`SELECT id FROM user WHERE ${FR_USER}`);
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
    DELETE m FROM media m JOIN user u ON m.user_id = u.id WHERE ${FR_USER.replaceAll('username', 'u.username')};
    DELETE FROM friend_apply WHERE from_user_id IN (SELECT id FROM user WHERE ${FR_USER}) OR to_user_id IN (SELECT id FROM user WHERE ${FR_USER});
    DELETE FROM friend_relation WHERE user_id IN (SELECT id FROM user WHERE ${FR_USER}) OR friend_id IN (SELECT id FROM user WHERE ${FR_USER});
    DELETE FROM user_refresh_token WHERE user_id IN (SELECT id FROM user WHERE ${FR_USER});
    DELETE FROM email_verification_code WHERE ${FR_EMAIL};
    DELETE FROM user WHERE ${FR_USER};
  `);
  return ids;
}

// ---------------------------------------------------------------------------- log / email code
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

// ---------------------------------------------------------------------------- HTTP
async function api(method, pathname, opts = {}) {
  const headers = { ...(opts.headers || {}) };
  if (opts.token) headers.Authorization = `Bearer ${opts.token}`;
  let body;
  if (opts.json !== undefined) { headers['Content-Type'] = 'application/json'; body = JSON.stringify(opts.json); }
  else if (opts.raw !== undefined) { headers['Content-Type'] = headers['Content-Type'] || 'application/json'; body = opts.raw; }
  else if (opts.form !== undefined) body = opts.form;
  const res = await fetch(BASE + pathname, { method, headers, body, redirect: 'manual' });
  const buf = Buffer.from(await res.arrayBuffer());
  const text = buf.toString('utf8');
  let data = null;
  if ((res.headers.get('content-type') || '').includes('json') && text) { try { data = JSON.parse(text); } catch { /* keep text */ } }
  return { status: res.status, headers: res.headers, buf, text, data };
}

// ---------------------------------------------------------------------------- JWT (admin token)
const b64url = (v) => Buffer.from(v).toString('base64url');
function signJwt(payload) {
  const header = b64url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
  const body = b64url(JSON.stringify(payload));
  const sig = crypto.createHmac('sha256', Buffer.from(env.JWT_SECRET, 'utf8')).update(`${header}.${body}`).digest('base64url');
  return `${header}.${body}.${sig}`;
}

// ---------------------------------------------------------------------------- fixtures
function pngBuf(size, seed) {
  const sig = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
  const body = Buffer.alloc(Math.max(0, size - sig.length));
  for (let i = 0; i < body.length; i += 1) body[i] = (i * 31 + seed * 17) & 0xff;
  return Buffer.concat([sig, body]);
}
const avatarA = pngBuf(1400, 1);
const avatarB = pngBuf(1500, 2);
const mediaFriends = pngBuf(5000, 11);
const mediaPrivate = pngBuf(4500, 12);
const mediaPublic = pngBuf(6000, 13);
const mediaBobFriends = pngBuf(5200, 14);

// ---------------------------------------------------------------------------- user helpers
async function registerUser(username, nickname, email) {
  const before = logLength();
  const send = await api('POST', '/api/auth/email-code', { json: { email, purpose: 'REGISTER' } });
  check(`${username} 注册发码 200`, send.status === 200 && send.data?.code === 0, brief(send));
  const code = await waitForCode(email, 'REGISTER', before);
  check(`${username} 验证码从日志取到`, /^\d{6}$/.test(code || ''), String(code));
  const reg = await api('POST', '/api/auth/register', { json: { username, nickname, email, password: 'Friend@Pass123', emailCode: code } });
  const auth = reg.data?.data;
  check(`${username} 注册 200 并保留用户名大小写`, reg.status === 200 && auth?.user?.username === username && typeof auth?.user?.id === 'number', brief(reg));
  return { id: auth?.user?.id, username: auth?.user?.username, token: auth?.accessToken, email, nickname };
}

async function uploadAvatar(user, buf, filename) {
  const form = new FormData();
  form.append('file', new Blob([buf], { type: 'image/png' }), filename);
  const r = await api('POST', '/api/users/me/avatar', { form, token: user.token });
  const data = expectOk(`${user.username} 上传头像 → 200`, r);
  check(`${user.username} 头像 URL 非空`, typeof data?.avatarUrl === 'string' && data.avatarUrl.startsWith(`/api/users/${user.username}/avatar?v=`), String(data?.avatarUrl));
  return data?.avatarUrl;
}

async function uploadMedia(user, buf, filename, title, visibility) {
  const form = new FormData();
  form.append('file', new Blob([buf], { type: 'image/png' }), filename);
  form.append('visibility', visibility);
  form.append('title', title);
  const r = await api('POST', '/api/media', { form, token: user.token });
  const data = expectOk(`${user.username} 上传 ${visibility} 素材 ${filename} → 200`, r);
  check(`${user.username} 上传返回 visibility=${visibility}`, data?.visibility === visibility, brief(r));
  return data;
}

async function listFriends(user) {
  return api('GET', '/api/friends', { token: user.token });
}
async function getRequests(user) {
  return api('GET', '/api/friends/requests', { token: user.token });
}
async function getStatus(user, targetId) {
  return api('GET', `/api/friends/status/${targetId}`, { token: user.token });
}
async function sendReq(user, body, opts = {}) {
  return api('POST', '/api/friends/requests', { token: user.token, json: body, ...opts });
}
const idsOf = (arr) => (arr || []).map((x) => x.id);
const usernamesOf = (data) => (data?.items || []).map((x) => x.username);

// ============================================================================ main
async function main() {
  section('0. 环境 / 清理 / 登记');
  check('后端日志可读', fs.existsSync(LOG_FILE), LOG_FILE);
  const adminId = Number(mysqlOne("SELECT id FROM user WHERE role='ADMIN' LIMIT 1") || 0);
  const adminUsername = mysqlOne("SELECT username FROM user WHERE role='ADMIN' LIMIT 1");
  check('存在唯一管理员（用于 40401/40300 校验）', adminId > 0 && mysqlOne("SELECT COUNT(*) FROM user WHERE role='ADMIN'") === '1', `adminId=${adminId}`);
  const otherBefore = Number(mysqlOne(`SELECT COUNT(*) FROM user WHERE NOT (${FR_USER})`) || 0);
  const leftover = cleanupFriendData();
  console.log(`  清理了 ${leftover.length} 个上次遗留的 fr_ 测试用户；非 fr_ 用户 ${otherBefore} 个（admin/L1z 等，必须保持不动）`);
  // 第 3 期：管理员 logout 会递增 admin.token_version，自签 admin Access 必须带 DB 当前 tv（否则 40102 而非 40300）
  const adminTv = Number(mysqlOne(`SELECT token_version FROM user WHERE id=${adminId}`) || 0);
  const adminToken = signJwt({ sub: String(adminId), username: adminUsername, role: 'ADMIN', type: 'access', tv: adminTv, jti: crypto.randomUUID(), iat: Math.floor(Date.now() / 1000), exp: Math.floor(Date.now() / 1000) + 1800 });

  const a = await registerUser('Fr_Alice', '爱丽丝', 'fr_alice@example.test');
  const b = await registerUser('Fr_Bob', '鲍勃', 'fr_bob@example.test');
  const c = await registerUser('Fr_Carol', '卡罗尔', 'fr_carol@example.test');
  const d = await registerUser('Fr_Dave', '戴夫', 'fr_dave@example.test');
  check('四个测试用户 id 互不相同', new Set([a.id, b.id, c.id, d.id]).size === 4, `${a.id},${b.id},${c.id},${d.id}`);

  // -------------------------------------------------------------------------- 1. 鉴权拦截
  section('1. 游客 40100 / 管理员 Token 40300（全部好友接口）');
  const guestCalls = [
    ['GET', '/api/friends'], ['GET', '/api/friends/requests'], ['GET', `/api/friends/status/${b.id}`],
    ['POST', '/api/friends/requests', { json: { toUserId: b.id } }], ['POST', '/api/friends/requests/1/accept'],
    ['POST', '/api/friends/requests/1/reject'], ['POST', '/api/friends/requests/1/cancel'], ['DELETE', `/api/friends/${a.id}`],
  ];
  for (const [m, p, extra = {}] of guestCalls) {
    const r = await api(m, p, extra);
    expectError(`游客 ${m} ${p}`, r, 401, 40100);
  }
  const adminCalls = [
    ['GET', '/api/friends'], ['GET', '/api/friends/requests'], ['GET', `/api/friends/status/${b.id}`],
    ['POST', '/api/friends/requests', { json: { toUserId: b.id } }], ['POST', '/api/friends/requests/1/accept'],
    ['POST', '/api/friends/requests/1/reject'], ['POST', '/api/friends/requests/1/cancel'], ['DELETE', `/api/friends/${a.id}`],
  ];
  for (const [m, p, extra = {}] of adminCalls) {
    const r = await api(m, p, { ...extra, token: adminToken });
    expectError(`管理员 Token ${m} ${p} → 40300`, r, 403, 40300);
  }

  // -------------------------------------------------------------------------- 2. 初始状态/参数校验
  section('2. 初始状态 / status 参数 / 发送申请入参校验');
  let r = await listFriends(a);
  expectOk('Alice 初始 GET /api/friends → 200', r);
  check('初始好友列表 {items:[],total:0}', Array.isArray(r.data?.data?.items) && r.data.data.items.length === 0 && r.data?.data?.total === 0, JSON.stringify(r.data?.data));
  r = await getRequests(b);
  expectOk('Bob 初始 GET /api/friends/requests → 200', r);
  check('初始申请列表 incoming/outgoing 均为 []', Array.isArray(r.data?.data?.incoming) && r.data.data.incoming.length === 0 && Array.isArray(r.data?.data?.outgoing) && r.data.data.outgoing.length === 0, JSON.stringify(r.data?.data));
  r = await getStatus(a, b.id);
  expectOk('初始 A→B 状态 200', r);
  check('初始状态 NONE / pendingRequestId=null / becameFriendsAt=null（字段存在）',
    r.data?.data?.status === 'NONE' && r.data?.data?.pendingRequestId === null && r.data?.data?.becameFriendsAt === null
    && 'pendingRequestId' in (r.data?.data || {}) && 'becameFriendsAt' in (r.data?.data || {}), JSON.stringify(r.data?.data));
  r = await getStatus(a, a.id);
  expectOk('查询自己状态 200', r);
  check('自己 → NONE（pending/became 均 null）', r.data?.data?.status === 'NONE' && r.data?.data?.pendingRequestId === null && r.data?.data?.becameFriendsAt === null, JSON.stringify(r.data?.data));
  expectError('status 目标不存在 → 40401', await getStatus(a, 99999999), 404, 40401);
  expectError('status 目标是管理员 → 40401', await getStatus(a, adminId), 404, 40401);
  expectError('status userId=0 → 40001', await getStatus(a, 0), 400, 40001, ['userId']);
  expectError('status userId=-1 → 40001', await getStatus(a, -1), 400, 40001, ['userId']);
  expectError('status userId=abc → 40001', await api('GET', '/api/friends/status/abc', { token: a.token }), 400, 40001);

  const badBodies = [
    ['缺 toUserId（{}）', {}], ['toUserId=null', { toUserId: null }], ['toUserId=0', { toUserId: 0 }], ['toUserId=-5', { toUserId: -5 }],
    ['toUserId="abc"', { toUserId: 'abc' }], ['toUserId="3"（字符串）', { toUserId: '3' }], ['toUserId=3.5（小数）', { toUserId: 3.5 }],
    ['toUserId=true（布尔）', { toUserId: true }], ['toUserId={}（对象）', { toUserId: {} }], ['toUserId 超过 long 范围', { toUserId: 999999999999999999999999 }],
  ];
  for (const [label, body] of badBodies) {
    expectError(`POST requests 非法入参：${label} → 40001 toUserId`, await sendReq(a, body), 400, 40001, ['toUserId']);
  }
  r = await api('POST', '/api/friends/requests', { token: a.token });
  expectError('POST requests 无请求体 → 40001 toUserId', r, 400, 40001, ['toUserId']);
  expectError('向自己发申请 → 40020', await sendReq(a, { toUserId: a.id }), 400, 40020);
  expectError('向管理员发申请 → 40401', await sendReq(a, { toUserId: adminId }), 404, 40401);
  expectError('向不存在用户发申请 → 40401', await sendReq(a, { toUserId: 99999999 }), 404, 40401);
  check('以上校验未产生任何 PENDING/好友关系', mysql(`SELECT COUNT(*) FROM friend_apply WHERE from_user_id IN (${a.id},${b.id},${c.id},${d.id}) AND status='PENDING'`) === '0' && mysql(`SELECT COUNT(*) FROM friend_relation WHERE user_id IN (${a.id},${b.id},${c.id},${d.id})`) === '0');

  // -------------------------------------------------------------------------- 3. 资料/头像/素材
  section('3. 头像/资料/三档素材 与 非好友权限基线');
  const aAvatar = await uploadAvatar(a, avatarA, 'avatar-a.png');
  const bAvatar = await uploadAvatar(b, avatarB, 'avatar-b.png');
  r = await api('PATCH', '/api/users/me', { token: b.token, json: { bio: '记录日常' } });
  expectOk('Bob 设置 bio → 200', r);
  check('Bob bio 已保存', r.data?.data?.bio === '记录日常', brief(r));

  const mFriends = await uploadMedia(a, mediaFriends, 'friends-only.png', '仅好友可见', 'FRIENDS');
  const mPrivate = await uploadMedia(a, mediaPrivate, 'private-note.png', '仅自己可见', 'PRIVATE');
  const mPublic = await uploadMedia(a, mediaPublic, 'sunset.png', '公开', 'PUBLIC');
  const mbFriends = await uploadMedia(b, mediaBobFriends, 'bob-friends.png', 'Bob 仅好友可见', 'FRIENDS');
  check('Alice 三条素材 id 互不相同', new Set([mFriends.id, mPrivate.id, mPublic.id]).size === 3);

  r = await api('GET', `/api/users/${a.username}/media?size=50`, { token: b.token });
  expectOk('非好友 Bob 看 Alice 列表 200', r);
  check('非好友列表仅 PUBLIC（1 条）', JSON.stringify(idsOf(r.data?.data?.items)) === JSON.stringify([mPublic.id]), JSON.stringify(idsOf(r.data?.data?.items)));
  expectError('非好友看 FRIENDS 详情 → 40301', await api('GET', `/api/media/${mFriends.id}`, { token: b.token }), 403, 40301);
  expectError('非好友看 PRIVATE 详情 → 40301', await api('GET', `/api/media/${mPrivate.id}`, { token: b.token }), 403, 40301);
  expectError('非好友 FRIENDS stream → 40301', await api('GET', `/api/media/${mFriends.id}/stream`, { token: b.token }), 403, 40301);
  expectError('非好友 FRIENDS download → 40301', await api('GET', `/api/media/${mFriends.id}/download`, { token: b.token }), 403, 40301);
  r = await api('GET', `/api/users/${a.username}`, { token: b.token });
  check('非好友主页 isSelf=false / isFriend=false', r.status === 200 && r.data?.data?.isSelf === false && r.data?.data?.isFriend === false, brief(r));
  // 反向：Alice 非好友时看不到 Bob 的 FRIENDS 素材
  r = await api('GET', `/api/users/${b.username}/media?size=50`, { token: a.token });
  check('非好友 Alice 看 Bob 列表：仅 FRIENDS 素材不可见 → 0 条', r.status === 200 && r.data?.data?.total === 0, brief(r));
  expectError('非好友 Alice 看 Bob 的 FRIENDS 详情 → 40301', await api('GET', `/api/media/${mbFriends.id}`, { token: a.token }), 403, 40301);
  r = await api('GET', `/api/users/${a.username}/media?size=50`, { token: a.token });
  check('Alice 本人列表包含全部 3 条', r.status === 200 && r.data?.data?.total === 3, brief(r));

  // -------------------------------------------------------------------------- 4. 发送申请 / 状态 / 列表
  section('4. A→B 发送申请 / 状态 / 申请列表 / 重复与反向冲突');
  const sent = await sendReq(a, { toUserId: b.id, fromUserId: b.id, role: 'ADMIN' });
  const reqAb = expectOk('A→B 发送好友申请（带多余 fromUserId/role 被忽略）→ 200', sent);
  const reqAbId = reqAb?.id;
  check('返回 FriendApplyVO：id、status=PENDING、fromUser=A、toUser=B（用户 ID 取自 JWT）',
    typeof reqAbId === 'number' && reqAb?.status === 'PENDING' && reqAb?.fromUser?.id === a.id && reqAb?.toUser?.id === b.id, JSON.stringify(reqAb));
  check('申请用户摘要 username 保留注册大小写（Fr_Alice / Fr_Bob）',
    reqAb?.fromUser?.username === 'Fr_Alice' && reqAb?.toUser?.username === 'Fr_Bob', JSON.stringify({ from: reqAb?.fromUser, to: reqAb?.toUser }));
  check('申请用户摘要 nickname/avatarUrl 正确',
    reqAb?.fromUser?.nickname === '爱丽丝' && reqAb?.toUser?.nickname === '鲍勃'
    && reqAb?.fromUser?.avatarUrl === aAvatar && reqAb?.toUser?.avatarUrl === bAvatar, JSON.stringify(reqAb));
  check('FriendApplyVO 含 createdAt/updatedAt（yyyy-MM-dd HH:mm:ss）',
    /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/.test(reqAb?.createdAt || '') && /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/.test(reqAb?.updatedAt || ''), `${reqAb?.createdAt}/${reqAb?.updatedAt}`);
  check('FriendApplyVO 不泄露 email/role/存储路径', !sent.text.includes('email') && !sent.text.includes('@example.test') && !sent.text.includes('avatarPath') && !sent.text.includes('F:/AAALife-dev'), sent.text.slice(0, 240));
  check('DB：friend_apply from/to/status=PENDING 正确', mysql(`SELECT CONCAT(from_user_id,':',to_user_id,':',status) FROM friend_apply WHERE id=${reqAbId}`) === `${a.id}:${b.id}:PENDING`);
  check('发送申请后尚未写入 friend_relation', mysql(`SELECT COUNT(*) FROM friend_relation WHERE (user_id=${a.id} AND friend_id=${b.id}) OR (user_id=${b.id} AND friend_id=${a.id})`) === '0');

  r = await getStatus(a, b.id);
  check('A→B 状态 PENDING_OUTGOING + pendingRequestId + becameFriendsAt=null',
    r.data?.data?.status === 'PENDING_OUTGOING' && r.data?.data?.pendingRequestId === reqAbId && r.data?.data?.becameFriendsAt === null, JSON.stringify(r.data?.data));
  r = await getStatus(b, a.id);
  check('B→A 状态 PENDING_INCOMING + pendingRequestId + becameFriendsAt=null',
    r.data?.data?.status === 'PENDING_INCOMING' && r.data?.data?.pendingRequestId === reqAbId && r.data?.data?.becameFriendsAt === null, JSON.stringify(r.data?.data));
  r = await getStatus(c, a.id);
  check('第三人 Carol 看 A 的状态 NONE（不暴露他人关系）', r.data?.data?.status === 'NONE' && r.data?.data?.pendingRequestId === null, JSON.stringify(r.data?.data));

  r = await getRequests(a);
  check('A 申请列表：outgoing=[reqAb], incoming=[]', JSON.stringify(idsOf(r.data?.data?.outgoing)) === JSON.stringify([reqAbId]) && r.data?.data?.incoming?.length === 0, JSON.stringify(r.data?.data));
  r = await getRequests(b);
  check('B 申请列表：incoming=[reqAb], outgoing=[]', JSON.stringify(idsOf(r.data?.data?.incoming)) === JSON.stringify([reqAbId]) && r.data?.data?.outgoing?.length === 0, JSON.stringify(r.data?.data));
  const incItem = r.data?.data?.incoming?.[0];
  check('B incoming 项含 fromUser/toUser 摘要、status、createdAt/updatedAt 且无 email',
    incItem?.fromUser?.id === a.id && incItem?.toUser?.id === b.id && incItem?.fromUser?.avatarUrl === aAvatar && incItem?.toUser?.avatarUrl === bAvatar
    && incItem?.status === 'PENDING' && Boolean(incItem?.createdAt) && Boolean(incItem?.updatedAt) && !JSON.stringify(incItem).includes('email'), JSON.stringify(incItem));
  r = await getRequests(c);
  check('C 申请列表为空（只返回与当前用户相关的申请）', r.data?.data?.incoming?.length === 0 && r.data?.data?.outgoing?.length === 0, brief(r));
  r = await listFriends(a);
  check('发送申请后 A 好友列表仍为空', r.data?.data?.items?.length === 0 && r.data?.data?.total === 0);

  expectError('A 重复发送同一申请 → 40910', await sendReq(a, { toUserId: b.id }), 409, 40910);
  expectError('B 反向发送（已有 incoming pending）→ 40912', await sendReq(b, { toUserId: a.id }), 409, 40912);
  const reqAc = expectOk('A→C 发送第二条申请（不同对象）→ 200', await sendReq(a, { toUserId: c.id }));
  r = await getRequests(a);
  check('A outgoing 按 created_at/id 倒序：C 最新在前', r.data?.data?.outgoing?.length === 2 && r.data.data.outgoing[0].id === reqAc.id && r.data.data.outgoing[1].id === reqAbId, JSON.stringify(idsOf(r.data?.data?.outgoing)));
  r = await api('POST', `/api/friends/requests/${reqAc.id}/cancel`, { token: a.token });
  const cancelledAc = expectOk('A 撤销给 C 的申请 → 200', r);
  check('撤销返回 CANCELLED 且 id/updatedAt 正确', cancelledAc?.status === 'CANCELLED' && cancelledAc?.id === reqAc.id && Boolean(cancelledAc?.updatedAt) && cancelledAc?.updatedAt >= cancelledAc?.createdAt, JSON.stringify(cancelledAc));
  r = await getRequests(a);
  check('撤销后 A outgoing 只剩给 B 的申请', JSON.stringify(idsOf(r.data?.data?.outgoing)) === JSON.stringify([reqAbId]), JSON.stringify(idsOf(r.data?.data?.outgoing)));
  check('DB：已撤销申请保留为 CANCELLED', mysql(`SELECT status FROM friend_apply WHERE id=${reqAc.id}`) === 'CANCELLED');

  // -------------------------------------------------------------------------- 5. 拒绝 / 重发 / 撤销 / 越权
  section('5. 拒绝 / 重发 / 撤销（C→B）与角色越权、40410、40913');
  const reqCb = expectOk('C→B 发送申请 → 200', await sendReq(c, { toUserId: b.id }));
  r = await getRequests(b);
  check('B incoming 倒序：[C 的新申请, A 的申请]', JSON.stringify(idsOf(r.data?.data?.incoming)) === JSON.stringify([reqCb.id, reqAbId]), JSON.stringify(idsOf(r.data?.data?.incoming)));
  r = await getStatus(c, b.id);
  check('C→B 状态 PENDING_OUTGOING + pendingRequestId', r.data?.data?.status === 'PENDING_OUTGOING' && r.data?.data?.pendingRequestId === reqCb.id, JSON.stringify(r.data?.data));
  r = await getStatus(b, c.id);
  check('B→C 状态 PENDING_INCOMING + pendingRequestId', r.data?.data?.status === 'PENDING_INCOMING' && r.data?.data?.pendingRequestId === reqCb.id, JSON.stringify(r.data?.data));

  const rejected = expectOk('B 拒绝 C 的申请 → 200', await api('POST', `/api/friends/requests/${reqCb.id}/reject`, { token: b.token }));
  check('拒绝返回 FriendApplyVO(status=REJECTED, id, updatedAt)', rejected?.status === 'REJECTED' && rejected?.id === reqCb.id && Boolean(rejected?.updatedAt) && rejected?.fromUser?.id === c.id && rejected?.toUser?.id === b.id, JSON.stringify(rejected));
  check('DB：被拒申请 status=REJECTED 历史保留，不写 friend_relation',
    mysql(`SELECT status FROM friend_apply WHERE id=${reqCb.id}`) === 'REJECTED' && mysql(`SELECT COUNT(*) FROM friend_relation WHERE (user_id=${b.id} AND friend_id=${c.id}) OR (user_id=${c.id} AND friend_id=${b.id})`) === '0');
  r = await getRequests(b);
  check('拒绝后 B incoming 只剩 A 的申请', JSON.stringify(idsOf(r.data?.data?.incoming)) === JSON.stringify([reqAbId]), JSON.stringify(idsOf(r.data?.data?.incoming)));
  r = await getRequests(c);
  check('被拒后 C 申请列表为空', r.data?.data?.incoming?.length === 0 && r.data?.data?.outgoing?.length === 0);
  r = await getStatus(c, b.id);
  check('被拒后 C→B 状态 NONE', r.data?.data?.status === 'NONE', JSON.stringify(r.data?.data));
  expectError('B 同意已拒绝的申请 → 40913', await api('POST', `/api/friends/requests/${reqCb.id}/accept`, { token: b.token }), 409, 40913);
  expectError('C（发送方）同意已拒绝的申请仍先按角色 → 40321', await api('POST', `/api/friends/requests/${reqCb.id}/accept`, { token: c.token }), 403, 40321);
  expectError('C（发送方）拒绝已拒绝的申请仍先按角色 → 40321', await api('POST', `/api/friends/requests/${reqCb.id}/reject`, { token: c.token }), 403, 40321);

  const reqCb2 = expectOk('被拒后 C 可重新发送申请 → 200', await sendReq(c, { toUserId: b.id }));
  check('重新申请生成新的 FriendApply id', reqCb2.id !== reqCb.id, `${reqCb2.id} vs ${reqCb.id}`);
  r = await getRequests(b);
  check('B incoming 再次为 [C 新申请, A 申请]', JSON.stringify(idsOf(r.data?.data?.incoming)) === JSON.stringify([reqCb2.id, reqAbId]), JSON.stringify(idsOf(r.data?.data?.incoming)));
  const cancelledCb = expectOk('C 撤销自己发出的申请 → 200', await api('POST', `/api/friends/requests/${reqCb2.id}/cancel`, { token: c.token }));
  check('撤销返回 CANCELLED', cancelledCb?.status === 'CANCELLED' && cancelledCb?.id === reqCb2.id, JSON.stringify(cancelledCb));
  r = await getRequests(b);
  check('撤销后 B incoming 只剩 A 的申请', JSON.stringify(idsOf(r.data?.data?.incoming)) === JSON.stringify([reqAbId]));
  expectError('B 同意已撤销的申请 → 40913', await api('POST', `/api/friends/requests/${reqCb2.id}/accept`, { token: b.token }), 409, 40913);
  check('DB：撤销申请 status=CANCELLED', mysql(`SELECT status FROM friend_apply WHERE id=${reqCb2.id}`) === 'CANCELLED');

  // 角色越权（对仍 PENDING 的 reqAb）
  expectError('发送方 A 越权同意 reqAb → 40321', await api('POST', `/api/friends/requests/${reqAbId}/accept`, { token: a.token }), 403, 40321);
  expectError('发送方 A 越权拒绝 reqAb → 40321', await api('POST', `/api/friends/requests/${reqAbId}/reject`, { token: a.token }), 403, 40321);
  expectError('接收方 B 越权撤销 reqAb → 40322', await api('POST', `/api/friends/requests/${reqAbId}/cancel`, { token: b.token }), 403, 40322);
  expectError('第三方 C 越权同意 reqAb → 40321', await api('POST', `/api/friends/requests/${reqAbId}/accept`, { token: c.token }), 403, 40321);
  expectError('第三方 C 越权拒绝 reqAb → 40321', await api('POST', `/api/friends/requests/${reqAbId}/reject`, { token: c.token }), 403, 40321);
  expectError('第三方 C 越权撤销 reqAb → 40322', await api('POST', `/api/friends/requests/${reqAbId}/cancel`, { token: c.token }), 403, 40322);
  expectError('第三方 D 越权同意 reqAb → 40321', await api('POST', `/api/friends/requests/${reqAbId}/accept`, { token: d.token }), 403, 40321);
  for (const action of ['accept', 'reject', 'cancel']) {
    expectError(`${action} 不存在的申请 999999999 → 40410`, await api('POST', `/api/friends/requests/999999999/${action}`, { token: a.token }), 404, 40410);
  }
  expectError('cancel 已处理的申请（接收方 B）仍先 40322', await api('POST', `/api/friends/requests/${reqCb2.id}/cancel`, { token: b.token }), 403, 40322);
  check('越权/失败操作后 reqAb 仍为 PENDING、无好友关系', mysql(`SELECT status FROM friend_apply WHERE id=${reqAbId}`) === 'PENDING' && mysql(`SELECT COUNT(*) FROM friend_relation WHERE (user_id=${a.id} AND friend_id=${b.id}) OR (user_id=${b.id} AND friend_id=${a.id})`) === '0');

  // -------------------------------------------------------------------------- 6. 同意 / 好友列表 / FRIENDS 生效
  section('6. B 同意 A 的申请 / 好友列表 / FRIENDS 权限生效 / 分享列表清空');
  const accepted = expectOk('B 同意 A 的申请 → 200', await api('POST', `/api/friends/requests/${reqAbId}/accept`, { token: b.token }));
  check('同意返回 FriendApplyVO(status=ACCEPTED, id, updatedAt, from/to 摘要)',
    accepted?.status === 'ACCEPTED' && accepted?.id === reqAbId && Boolean(accepted?.updatedAt) && accepted?.fromUser?.id === a.id && accepted?.toUser?.id === b.id
    && accepted?.fromUser?.avatarUrl === aAvatar && accepted?.toUser?.avatarUrl === bAvatar, JSON.stringify(accepted));
  check('DB：申请 status=ACCEPTED', mysql(`SELECT status FROM friend_apply WHERE id=${reqAbId}`) === 'ACCEPTED');
  const relRows = mysql(`SELECT CONCAT(user_id, ':', friend_id, ':', DATE_FORMAT(created_at, '%Y-%m-%d %H:%i:%s')) FROM friend_relation WHERE (user_id=${a.id} AND friend_id=${b.id}) OR (user_id=${b.id} AND friend_id=${a.id}) ORDER BY user_id`);
  const relArr = relRows ? relRows.split(/\r?\n/).map((s) => s.split(':').slice(0, 2).join(':') + ':' + s.split(':').slice(2).join(':')) : [];
  check('DB：friend_relation 恰好双向两行', relRows.split(/\r?\n/).length === 2 && relRows.includes(`${a.id}:${b.id}:`) && relRows.includes(`${b.id}:${a.id}:`), relRows);
  const times = relRows.split(/\r?\n/).map((x) => x.split(':').slice(2).join(':'));
  check('DB：双向两行 created_at 完全相同', times.length === 2 && times[0] === times[1], times.join(' | '));

  r = await getStatus(a, b.id);
  const stA = r.data?.data;
  check('A 状态 FRIEND + pendingRequestId=null + becameFriendsAt 非空', stA?.status === 'FRIEND' && stA?.pendingRequestId === null && Boolean(stA?.becameFriendsAt), JSON.stringify(stA));
  r = await getStatus(b, a.id);
  const stB = r.data?.data;
  check('B 状态 FRIEND 且双方 becameFriendsAt 一致', stB?.status === 'FRIEND' && stB?.pendingRequestId === null && stB?.becameFriendsAt === stA?.becameFriendsAt, JSON.stringify(stB));

  r = await listFriends(a);
  expectOk('A 好友列表 200', r);
  const aFriends1 = r.data?.data;
  check('A 好友列表 {items:[Bob],total:1}', aFriends1?.total === 1 && aFriends1?.items?.length === 1 && aFriends1.items[0].id === b.id, JSON.stringify(aFriends1));
  const fa = aFriends1?.items?.[0];
  check('FriendVO 字段完整：id/username/nickname/avatarUrl/bio/becameFriendsAt',
    fa?.id === b.id && fa?.username === 'Fr_Bob' && fa?.nickname === '鲍勃' && fa?.avatarUrl === bAvatar && fa?.bio === '记录日常' && fa?.becameFriendsAt === stA?.becameFriendsAt, JSON.stringify(fa));
  check('FriendVO 不含 email/role（不泄露）', !JSON.stringify(fa).includes('email') && !('email' in (fa || {})) && !('role' in (fa || {})), JSON.stringify(fa));
  r = await listFriends(b);
  check('B 好友列表 {items:[Alice],total:1}，becameFriendsAt 与状态一致',
    r.data?.data?.total === 1 && r.data.data.items[0].id === a.id && r.data.data.items[0].username === 'Fr_Alice' && r.data.data.items[0].becameFriendsAt === stA?.becameFriendsAt, JSON.stringify(r.data?.data));
  r = await getRequests(a);
  check('同意后 A 申请列表为空（仅 PENDING）', r.data?.data?.incoming?.length === 0 && r.data?.data?.outgoing?.length === 0);
  r = await getRequests(b);
  check('同意后 B 申请列表为空（仅 PENDING）', r.data?.data?.incoming?.length === 0 && r.data?.data?.outgoing?.length === 0);

  r = await api('GET', `/api/users/${a.username}`, { token: b.token });
  check('成为好友后公开主页 isFriend=true', r.status === 200 && r.data?.data?.isFriend === true, brief(r));
  r = await api('GET', `/api/users/${b.username}`, { token: a.token });
  check('双向：Alice 看 Bob 公开主页 isFriend=true', r.status === 200 && r.data?.data?.isFriend === true, brief(r));

  // 好友可见性（A 的素材）
  r = await api('GET', `/api/users/${a.username}/media?size=50`, { token: b.token });
  check('好友 Bob 列表 = PUBLIC + FRIENDS（2 条），不含 PRIVATE',
    r.status === 200 && r.data?.data?.total === 2 && JSON.stringify([...idsOf(r.data?.data?.items)].sort((x, y) => x - y)) === JSON.stringify([mPublic.id, mFriends.id].sort((x, y) => x - y)), JSON.stringify(idsOf(r.data?.data?.items)));
  r = await api('GET', `/api/media/${mFriends.id}`, { token: b.token });
  expectOk('好友可看 FRIENDS 详情 → 200', r);
  check('FRIENDS 详情 visibility=FRIENDS、owner=Alice', r.data?.data?.visibility === 'FRIENDS' && r.data?.data?.owner?.id === a.id, brief(r));
  r = await api('GET', `/api/media/${mFriends.id}/stream`, { token: b.token });
  check('好友 FRIENDS stream → 200，字节一致 + inline/nosniff', r.status === 200 && r.buf.equals(mediaFriends) && r.headers.get('content-disposition') === 'inline' && r.headers.get('x-content-type-options') === 'nosniff', brief(r));
  r = await api('GET', `/api/media/${mFriends.id}/download`, { token: b.token });
  check('好友 FRIENDS download → 200，字节一致 + attachment', r.status === 200 && r.buf.equals(mediaFriends) && (r.headers.get('content-disposition') || '').startsWith("attachment; filename*=UTF-8''"), brief(r));
  expectError('好友仍不可看 PRIVATE 详情 → 40301', await api('GET', `/api/media/${mPrivate.id}`, { token: b.token }), 403, 40301);
  expectError('好友不可看 PRIVATE stream → 40301', await api('GET', `/api/media/${mPrivate.id}/stream`, { token: b.token }), 403, 40301);
  expectError('好友不可看 PRIVATE download → 40301', await api('GET', `/api/media/${mPrivate.id}/download`, { token: b.token }), 403, 40301);
  r = await api('GET', `/api/users/${a.username}/media?size=50`, { token: c.token });
  check('Carol 仍非好友：列表仅 PUBLIC（1 条）', r.status === 200 && r.data?.data?.total === 1 && r.data.data.items[0].id === mPublic.id, brief(r));
  expectError('Carol 非好友看 FRIENDS → 40301', await api('GET', `/api/media/${mFriends.id}`, { token: c.token }), 403, 40301);
  // 反向：Alice 成为好友后可见 Bob 的 FRIENDS 素材
  r = await api('GET', `/api/users/${b.username}/media?size=50`, { token: a.token });
  check('好友 Alice 看 Bob 列表：可见 Bob 的 FRIENDS 素材（1 条）', r.status === 200 && r.data?.data?.total === 1 && r.data.data.items[0].id === mbFriends.id, brief(r));
  r = await api('GET', `/api/media/${mbFriends.id}`, { token: a.token });
  expectOk('好友 Alice 看 Bob FRIENDS 详情 → 200', r);
  r = await api('GET', `/api/media/${mbFriends.id}/stream`, { token: a.token });
  check('好友 Alice 看 Bob FRIENDS stream → 200 字节一致', r.status === 200 && r.buf.equals(mediaBobFriends), brief(r));

  expectError('已同意申请再次 accept → 40913', await api('POST', `/api/friends/requests/${reqAbId}/accept`, { token: b.token }), 409, 40913);
  expectError('已同意申请再 reject → 40913', await api('POST', `/api/friends/requests/${reqAbId}/reject`, { token: b.token }), 409, 40913);
  expectError('已同意申请再 cancel → 40913', await api('POST', `/api/friends/requests/${reqAbId}/cancel`, { token: a.token }), 409, 40913);
  expectError('已是好友 A 再发送 → 40911', await sendReq(a, { toUserId: b.id }), 409, 40911);
  expectError('已是好友 B 再发送 → 40911', await sendReq(b, { toUserId: a.id }), 409, 40911);

  // -------------------------------------------------------------------------- 7. 多好友/多申请排序
  section('7. 多好友列表排序 / incoming、outgoing 多申请倒序');
  const reqCa = expectOk('C→A 发送申请 → 200', await sendReq(c, { toUserId: a.id }));
  const reqDa = expectOk('D→A 发送申请 → 200', await sendReq(d, { toUserId: a.id }));
  r = await getRequests(a);
  check('A incoming 倒序：[D 最新, C]', JSON.stringify(idsOf(r.data?.data?.incoming)) === JSON.stringify([reqDa.id, reqCa.id]), JSON.stringify(idsOf(r.data?.data?.incoming)));
  const reqCd = expectOk('C→D 发送申请 → 200', await sendReq(c, { toUserId: d.id }));
  r = await getRequests(c);
  check('C outgoing 倒序：[C→D 最新, C→A]', JSON.stringify(idsOf(r.data?.data?.outgoing)) === JSON.stringify([reqCd.id, reqCa.id]), JSON.stringify(idsOf(r.data?.data?.outgoing)));
  r = await getRequests(d);
  check('D incoming=[C→D]，outgoing=[D→A]（D 此前向 A 发出的申请仍待处理）',
    JSON.stringify(idsOf(r.data?.data?.incoming)) === JSON.stringify([reqCd.id])
    && JSON.stringify(idsOf(r.data?.data?.outgoing)) === JSON.stringify([reqDa.id]), JSON.stringify(r.data?.data));
  expectError('A 对已有 incoming（D→A）再反向发送 → 40912', await sendReq(a, { toUserId: d.id }), 409, 40912);

  const acceptedCa = expectOk('A 同意 C 的申请 → 200', await api('POST', `/api/friends/requests/${reqCa.id}/accept`, { token: a.token }));
  check('同意 C 申请返回 ACCEPTED', acceptedCa?.status === 'ACCEPTED' && acceptedCa?.id === reqCa.id);
  r = await listFriends(a);
  const aFriends2 = r.data?.data;
  check('A 好友列表按 becameFriendsAt 倒序：[Carol, Bob]', aFriends2?.total === 2 && JSON.stringify(aFriends2.items.map((f) => f.id)) === JSON.stringify([c.id, b.id]), JSON.stringify(aFriends2?.items?.map((f) => ({ id: f.id, at: f.becameFriendsAt }))));
  check('好友列表 becameFriendsAt 倒序（C >= B）', aFriends2?.items?.[0]?.becameFriendsAt >= aFriends2?.items?.[1]?.becameFriendsAt, `${aFriends2?.items?.[0]?.becameFriendsAt} vs ${aFriends2?.items?.[1]?.becameFriendsAt}`);
  r = await getRequests(a);
  check('A 同意 C 后 incoming 只剩 D 的申请', JSON.stringify(idsOf(r.data?.data?.incoming)) === JSON.stringify([reqDa.id]), JSON.stringify(idsOf(r.data?.data?.incoming)));
  r = await getRequests(c);
  check('C 同意后 outgoing 只剩 C→D（C→A 已不在 PENDING）', JSON.stringify(idsOf(r.data?.data?.outgoing)) === JSON.stringify([reqCd.id]), JSON.stringify(idsOf(r.data?.data?.outgoing)));
  r = await listFriends(c);
  check('C 好友列表恰有 A', r.data?.data?.total === 1 && r.data.data.items[0].id === a.id, brief(r));
  r = await api('GET', `/api/users/${a.username}/media?size=50`, { token: c.token });
  check('新好友 C 可见 Alice 的 PUBLIC + FRIENDS（2 条），PRIVATE 不可见', r.data?.data?.total === 2 && r.data.data.items.every((m) => m.visibility !== 'PRIVATE'), brief(r));
  expectError('新好友 C 仍不可看 PRIVATE → 40301', await api('GET', `/api/media/${mPrivate.id}`, { token: c.token }), 403, 40301);
  r = await api('GET', `/api/media/${mFriends.id}/download`, { token: c.token });
  check('新好友 C 可下载 FRIENDS → 200 字节一致', r.status === 200 && r.buf.equals(mediaFriends), brief(r));

  const rejectedDa = expectOk('A 拒绝 D 的申请 → 200', await api('POST', `/api/friends/requests/${reqDa.id}/reject`, { token: a.token }));
  check('拒绝 D 返回 REJECTED', rejectedDa?.status === 'REJECTED');
  const rejectedCd = expectOk('D 拒绝 C 的申请 → 200', await api('POST', `/api/friends/requests/${reqCd.id}/reject`, { token: d.token }));
  check('拒绝 C→D 返回 REJECTED', rejectedCd?.status === 'REJECTED');
  r = await getRequests(a);
  check('A 申请列表恢复为空', r.data?.data?.incoming?.length === 0 && r.data?.data?.outgoing?.length === 0);
  r = await getRequests(c);
  check('C 申请列表恢复为空', r.data?.data?.incoming?.length === 0 && r.data?.data?.outgoing?.length === 0);

  // -------------------------------------------------------------------------- 8. 删除 / 权限收回 / 重加
  section('8. 删除好友：40411 各分支 / 立即失去 FRIENDS / 历史保留 / 重新加好友');
  expectError('非好友 B 删除 C → 40411', await api('DELETE', `/api/friends/${c.id}`, { token: b.token }), 404, 40411);
  expectError('删除自己 → 40411', await api('DELETE', `/api/friends/${a.id}`, { token: a.token }), 404, 40411);
  expectError('删除管理员 → 40411', await api('DELETE', `/api/friends/${adminId}`, { token: a.token }), 404, 40411);
  expectError('删除不存在用户 → 40411', await api('DELETE', '/api/friends/99999999', { token: a.token }), 404, 40411);
  const applyCountBeforeDelete = Number(mysqlOne(`SELECT COUNT(*) FROM friend_apply WHERE (from_user_id=${a.id} AND to_user_id=${b.id}) OR (from_user_id=${b.id} AND to_user_id=${a.id})`));
  const mediaCountBeforeDelete = Number(mysqlOne(`SELECT COUNT(*) FROM media WHERE user_id IN (${a.id},${b.id})`));
  r = await api('DELETE', `/api/friends/${b.id}`, { token: a.token });
  const removedAb = expectOk('A 删除好友 B → 200', r);
  check('删除好友返回 {friendId: b.id}（仅此字段）', removedAb?.friendId === b.id && Object.keys(removedAb || {}).length === 1, JSON.stringify(removedAb));
  check('DB：双向 friend_relation 两行均已删除', mysql(`SELECT COUNT(*) FROM friend_relation WHERE (user_id=${a.id} AND friend_id=${b.id}) OR (user_id=${b.id} AND friend_id=${a.id})`) === '0');
  check('DB：ACCEPTED 申请历史保留（apply 行数不变）', Number(mysqlOne(`SELECT COUNT(*) FROM friend_apply WHERE (from_user_id=${a.id} AND to_user_id=${b.id}) OR (from_user_id=${b.id} AND to_user_id=${a.id})`)) === applyCountBeforeDelete
    && mysql(`SELECT status FROM friend_apply WHERE id=${reqAbId}`) === 'ACCEPTED');
  check('删除好友不删素材', Number(mysqlOne(`SELECT COUNT(*) FROM media WHERE user_id IN (${a.id},${b.id})`)) === mediaCountBeforeDelete);

  r = await listFriends(a);
  check('删除后 A 好友列表只剩 Carol（total=1）', r.data?.data?.total === 1 && r.data.data.items[0].id === c.id, JSON.stringify(usernamesOf(r.data?.data)));
  r = await listFriends(b);
  check('删除后 B 好友列表为空', r.data?.data?.total === 0 && r.data?.data?.items?.length === 0, brief(r));
  r = await getStatus(a, b.id);
  check('删除后 A→B 状态 NONE + becameFriendsAt=null', r.data?.data?.status === 'NONE' && r.data?.data?.becameFriendsAt === null, JSON.stringify(r.data?.data));
  r = await getStatus(b, a.id);
  check('删除后 B→A 状态 NONE', r.data?.data?.status === 'NONE', JSON.stringify(r.data?.data));
  r = await api('GET', `/api/users/${a.username}`, { token: b.token });
  check('删除好友后主页 isFriend=false', r.status === 200 && r.data?.data?.isFriend === false, brief(r));

  r = await api('GET', `/api/users/${a.username}/media?size=50`, { token: b.token });
  check('删除好友后 Bob 列表立即只剩 PUBLIC（1 条）', r.status === 200 && r.data?.data?.total === 1 && r.data.data.items[0].id === mPublic.id, brief(r));
  expectError('删除后 Bob 看 FRIENDS 详情 → 40301', await api('GET', `/api/media/${mFriends.id}`, { token: b.token }), 403, 40301);
  expectError('删除后 Bob FRIENDS stream → 40301', await api('GET', `/api/media/${mFriends.id}/stream`, { token: b.token }), 403, 40301);
  expectError('删除后 Bob FRIENDS download → 40301', await api('GET', `/api/media/${mFriends.id}/download`, { token: b.token }), 403, 40301);
  expectError('删除后 Bob 看 PRIVATE → 40301', await api('GET', `/api/media/${mPrivate.id}`, { token: b.token }), 403, 40301);
  r = await api('GET', `/api/users/${b.username}/media?size=50`, { token: a.token });
  check('删除后 Alice 看 Bob 列表为空（FRIENDS 收回）', r.status === 200 && r.data?.data?.total === 0, brief(r));
  expectError('删除后 Alice 看 Bob FRIENDS 详情 → 40301', await api('GET', `/api/media/${mbFriends.id}`, { token: a.token }), 403, 40301);

  expectError('重复删除 B → 40411', await api('DELETE', `/api/friends/${b.id}`, { token: a.token }), 404, 40411);
  expectError('B 重复删除 A → 40411', await api('DELETE', `/api/friends/${a.id}`, { token: b.token }), 404, 40411);

  // 删除后重新申请（B→A，反向）
  const reqBa = expectOk('删除后 B→A 重新发送申请 → 200', await sendReq(b, { toUserId: a.id }));
  r = await getStatus(a, b.id);
  check('A 收到 B 新申请：PENDING_INCOMING + 新 pendingRequestId', r.data?.data?.status === 'PENDING_INCOMING' && r.data?.data?.pendingRequestId === reqBa.id, JSON.stringify(r.data?.data));
  const acceptedBa = expectOk('A 同意 B 的新申请 → 200', await api('POST', `/api/friends/requests/${reqBa.id}/accept`, { token: a.token }));
  check('重新加好友同意返回 ACCEPTED', acceptedBa?.status === 'ACCEPTED');
  check('DB：删除后重加，friend_relation 再次为双向两行', mysql(`SELECT COUNT(*) FROM friend_relation WHERE (user_id=${a.id} AND friend_id=${b.id}) OR (user_id=${b.id} AND friend_id=${a.id})`) === '2'
    && mysql(`SELECT COUNT(*) FROM friend_apply WHERE (from_user_id=${a.id} AND to_user_id=${b.id}) OR (from_user_id=${b.id} AND to_user_id=${a.id}) AND status='ACCEPTED'`) === '2');
  r = await listFriends(a);
  check('重新成为好友后 A 列表按时间倒序 [Bob（刚重加）, Carol]', r.data?.data?.total === 2 && JSON.stringify(r.data.data.items.map((f) => f.id)) === JSON.stringify([b.id, c.id]), JSON.stringify(r.data?.data?.items?.map((f) => f.id)));
  r = await api('GET', `/api/users/${a.username}/media?size=50`, { token: b.token });
  check('重新成为好友后 Bob 再次可见 PUBLIC + FRIENDS（2 条）', r.status === 200 && r.data?.data?.total === 2, brief(r));
  r = await api('GET', `/api/media/${mFriends.id}`, { token: b.token });
  expectOk('重新成为好友后 Bob 可看 FRIENDS 详情 → 200', r);
  r = await api('GET', `/api/media/${mbFriends.id}`, { token: a.token });
  expectOk('重新成为好友后 Alice 可看 Bob FRIENDS 详情 → 200', r);

  // 删除 C：仅移除 A-C，保留 A-B
  const removedC = expectOk('A 删除好友 C → 200', await api('DELETE', `/api/friends/${c.id}`, { token: a.token }));
  check('删除 C 返回 friendId=c.id', removedC?.friendId === c.id);
  r = await listFriends(a);
  check('删除 C 后 A 好友列表只剩 B', r.data?.data?.total === 1 && r.data.data.items[0].id === b.id, JSON.stringify(usernamesOf(r.data?.data)));
  r = await api('GET', `/api/users/${a.username}/media?size=50`, { token: c.token });
  check('C 被删后列表立即仅 PUBLIC', r.status === 200 && r.data?.data?.total === 1 && r.data.data.items[0].id === mPublic.id, brief(r));
  expectError('C 被删后 FRIENDS 详情 → 40301', await api('GET', `/api/media/${mFriends.id}`, { token: c.token }), 403, 40301);

  // 由另一方 B 删除 A
  const removedByB = expectOk('B 删除好友 A（另一方发起）→ 200', await api('DELETE', `/api/friends/${a.id}`, { token: b.token }));
  check('另一方删除返回 friendId=a.id', removedByB?.friendId === a.id);
  r = await listFriends(a);
  const aFinal = r.data?.data;
  r = await listFriends(b);
  check('任意一方删除后双方好友列表均为空', aFinal?.total === 0 && r.data?.data?.total === 0, `${JSON.stringify(aFinal)} / ${JSON.stringify(r.data?.data)}`);
  r = await api('GET', `/api/users/${a.username}/media?size=50`, { token: b.token });
  check('B 最终列表仅 PUBLIC', r.data?.data?.total === 1 && r.data.data.items[0].id === mPublic.id, brief(r));
  expectError('B 最终 FRIENDS 详情 → 40301', await api('GET', `/api/media/${mFriends.id}`, { token: b.token }), 403, 40301);
  r = await getStatus(a, b.id);
  check('A→B 最终状态 NONE', r.data?.data?.status === 'NONE');

  // 历史记录：ACCEPTED / REJECTED / CANCELLED 均在表中
  const histAb = mysql(`SELECT DISTINCT status FROM friend_apply WHERE (from_user_id=${a.id} AND to_user_id=${b.id}) OR (from_user_id=${b.id} AND to_user_id=${a.id}) ORDER BY status`);
  check('DB：A-B 申请历史保留 ACCEPTED（两次）', histAb.split(/\r?\n/).includes('ACCEPTED'), histAb);
  const histBc = mysql(`SELECT DISTINCT status FROM friend_apply WHERE (from_user_id=${b.id} AND to_user_id=${c.id}) OR (from_user_id=${c.id} AND to_user_id=${b.id}) ORDER BY status`);
  check('DB：B-C 申请历史保留 REJECTED 与 CANCELLED', histBc.includes('REJECTED') && histBc.includes('CANCELLED'), histBc);
  check('删除好友后素材仍在（Alice 3 条 / Bob 1 条）', mysql(`SELECT COUNT(*) FROM media WHERE user_id=${a.id}`) === '3' && mysql(`SELECT COUNT(*) FROM media WHERE user_id=${b.id}`) === '1');

  // -------------------------------------------------------------------------- 9. 并发边界
  section('9. 并发边界：双向同时发送只产生一个 PENDING；同一申请并发 accept 只有一个成功');
  // 此刻 C、D 均无好友/无 PENDING（此前的 C→D 已被拒绝）
  const [r1, r2] = await Promise.all([sendReq(c, { toUserId: d.id }), sendReq(d, { toUserId: c.id })]);
  const okOnes = [r1, r2].filter((x) => x.status === 200);
  const confl = [r1, r2].filter((x) => x.status === 409);
  check('C→D 与 D→C 并发发送：恰好一个 200、一个 40912', okOnes.length === 1 && confl.length === 1 && confl[0]?.data?.code === 40912, `r1=${r1.status}/${r1.data?.code} r2=${r2.status}/${r2.data?.code}`);
  const pendingCd = Number(mysqlOne(`SELECT COUNT(*) FROM friend_apply WHERE ((from_user_id=${c.id} AND to_user_id=${d.id}) OR (from_user_id=${d.id} AND to_user_id=${c.id})) AND status='PENDING'`));
  check('DB：并发后 C-D 之间仅 1 条 PENDING（不会双向并存）', pendingCd === 1, String(pendingCd));
  const winner = okOnes[0];
  const winnerToken = winner === r1 ? c.token : d.token;
  if (winner?.data?.data?.id) {
    const cancelled = await api('POST', `/api/friends/requests/${winner.data.data.id}/cancel`, { token: winnerToken });
    expectOk('清理并发 PENDING（胜者撤销）→ 200', cancelled);
  }
  // 串行 Carol→Dave，再并发 accept
  const reqCd2 = expectOk('C→D 重新发送申请 → 200', await sendReq(c, { toUserId: d.id }));
  const [acc1, acc2] = await Promise.all([
    api('POST', `/api/friends/requests/${reqCd2.id}/accept`, { token: d.token }),
    api('POST', `/api/friends/requests/${reqCd2.id}/accept`, { token: d.token }),
  ]);
  const accOk = [acc1, acc2].filter((x) => x.status === 200);
  const accConflict = [acc1, acc2].filter((x) => x.status === 409);
  check('同一申请并发 accept：恰好一个 200、一个 40913', accOk.length === 1 && accConflict.length === 1 && accConflict[0]?.data?.code === 40913, `a1=${acc1.status}/${acc1.data?.code} a2=${acc2.status}/${acc2.data?.code}`);
  check('DB：并发 accept 后 friend_relation 恰为两行且只一条 ACCEPTED 申请', mysql(`SELECT COUNT(*) FROM friend_relation WHERE (user_id=${c.id} AND friend_id=${d.id}) OR (user_id=${d.id} AND friend_id=${c.id})`) === '2'
    && mysql(`SELECT COUNT(*) FROM friend_apply WHERE id=${reqCd2.id} AND status='ACCEPTED'`) === '1');
  r = await getStatus(c, d.id);
  check('并发 accept 后 C→D 状态 FRIEND', r.data?.data?.status === 'FRIEND', JSON.stringify(r.data?.data));
  const delCd = await api('DELETE', `/api/friends/${d.id}`, { token: c.token });
  expectOk('清理并发好友关系 C 删除 D → 200', delCd);

  // -------------------------------------------------------------------------- 10. 清理
  section('10. 清理 fr_* 测试数据并核对');
  const testIds = [a.id, b.id, c.id, d.id];
  cleanupFriendData();
  check('fr_* 用户/申请/关系/Refresh/验证码/媒体 全部清理',
    mysql(`SELECT COUNT(*) FROM user WHERE ${FR_USER}`) === '0'
    && mysql(`SELECT COUNT(*) FROM friend_apply WHERE from_user_id IN (${testIds.join(',')}) OR to_user_id IN (${testIds.join(',')})`) === '0'
    && mysql(`SELECT COUNT(*) FROM friend_relation WHERE user_id IN (${testIds.join(',')}) OR friend_id IN (${testIds.join(',')})`) === '0'
    && mysql(`SELECT COUNT(*) FROM email_verification_code WHERE ${FR_EMAIL}`) === '0'
    && mysql(`SELECT COUNT(*) FROM media WHERE user_id IN (${testIds.join(',')})`) === '0');
  check('测试用户上传目录（头像/素材）已删除', testIds.every((id) => !fs.existsSync(path.join(UPLOAD_DIR, String(id)))));
  const otherAfter = Number(mysqlOne(`SELECT COUNT(*) FROM user WHERE NOT (${FR_USER})`) || 0);
  check('admin 与既有用户（L1z 等）未被触碰（非 fr_ 用户数不减少）', otherAfter >= otherBefore && mysql(`SELECT COUNT(*) FROM user WHERE id=${adminId} AND role='ADMIN'`) === '1', `${otherBefore} -> ${otherAfter}`);

  console.log(`\n================ 结果 ================`);
  console.log(`PASS=${state.pass}  FAIL=${state.fail}`);
  if (state.fail > 0) { console.log('失败项：'); state.failures.forEach((f) => console.log(' - ' + f)); }
  return state.fail === 0;
}

let exitCode = 1;
try {
  exitCode = (await main()) ? 0 : 1;
} catch (err) {
  console.error('\n[FRIEND-SMOKE] 脚本异常终止：', err?.stack || err);
  try { cleanupFriendData(); console.error('[FRIEND-SMOKE] 已尝试清理 fr_* 测试数据'); } catch (e) { console.error('清理失败：', e?.message || e); }
  exitCode = 1;
}
process.exit(exitCode);
