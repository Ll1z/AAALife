// ============================================================================
// 半亩 第 4 期 · 新特性 HTTP 逻辑验证（本地 legacy 模式可跑；不依赖 ffmpeg/ImageMagick）
//
// 前置：后端已启动，且本地 .env 设置 MEDIA_PROCESSING_ENABLED=false（legacy）。
//   本脚本通过 SQL 把素材手动置为 PENDING/PROCESSING/FAILED 来验证访问语义，
//   如果 worker 开启会把这些行抢走，所以只支持 legacy 模式。
// 用法（在 backend 目录）：
//   node scripts/phase4-smoke.mjs
//   node scripts/phase4-smoke.mjs --base-url http://127.0.0.1:8080 --log-file logs/aaalife-backend.log
//
// 覆盖：
//   - 旧上传在 legacy 下直接 READY + MediaVO 新字段（无 processError）；
//   - 列表：owner 全部状态，游客/好友仅 READY；
//   - 详情/stream/download：非 owner 非 READY → 40402；owner/admin → 40930/40931；
//   - 管理员素材列表/详情：全部状态 + processError；admin stream 同样 40930/40931；
//   - PENDING/PROCESSING/FAILED 可 PATCH/DELETE（owner-only 不变）；
//   - /api/admin/system：@AdminApi 40100/40300、no-store、结构与阈值、无敏感路径、
//     traffic.json 缺失 → available=false，写入 85%/92% → WARNING/CRITICAL 告警；
//   - 注册欢迎邮件在 SMTP=false 时只写跳过日志（不真实发信）。
// 清理：自动删除 p4test_ 测试用户/素材/文件/验证码/好友关系；恢复 traffic.json 原状。
// ============================================================================
import fs from 'node:fs';
import path from 'node:path';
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
const ASSETS = path.join(repoDir, 'test-assets');

function parseEnv(file) {
  const r = {};
  for (const line of fs.readFileSync(file, 'utf8').split(/\r?\n/)) {
    const t = line.trim();
    if (!t || t.startsWith('#')) continue;
    const eq = t.indexOf('=');
    if (eq > 0) r[t.slice(0, eq).trim()] = t.slice(eq + 1).trim();
  }
  return r;
}
const env = parseEnv(path.join(repoDir, '.env'));
const DB = (() => {
  const m = (env.DB_URL || '').match(/^jdbc:mysql:\/\/([^:/?]+):(\d+)\/([^?]+)/);
  if (!m) throw new Error('无法从 .env 解析 DB_URL');
  return { host: m[1], port: m[2], database: m[3], user: env.DB_USERNAME, password: env.DB_PASSWORD };
})();
const UPLOAD_DIR = path.resolve(backendDir, env.UPLOAD_DIR || './uploads');
const ADMIN_USERNAME = env.ADMIN_USERNAME || 'admin';
const ADMIN_PASSWORD = env.ADMIN_PASSWORD || '';
const USER_PASSWORD = 'Phase4Test@Pass123';
const RUN = String(Date.now()).slice(-6);
const PREFIX = 'p4test_';
const trafficPath = env.TRAFFIC_STATE_FILE
  ? (path.isAbsolute(env.TRAFFIC_STATE_FILE) ? env.TRAFFIC_STATE_FILE : path.resolve(repoDir, env.TRAFFIC_STATE_FILE))
  : null;

const state = { pass: 0, fail: 0, failures: [] };
let sectionName = '';
function section(t) { sectionName = t; console.log(`\n=== ${t} ===`); }
function check(name, cond, detail = '') {
  if (cond) { state.pass++; console.log(`  [PASS] ${name}`); }
  else { state.fail++; state.failures.push(`[${sectionName}] ${name} :: ${detail}`); console.log(`  [FAIL] ${name}${detail ? ' :: ' + detail : ''}`); }
}
const brief = (r) => `HTTP ${r.status} ${String(r.text || '').slice(0, 200).replace(/\s+/g, ' ')}`;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const cc = (r) => (r.headers.get('cache-control') || '').toLowerCase();

// ---------------------------------------------------------------------------- DB
function mysql(sql) {
  try {
    return execFileSync(MYSQL, [`--host=${DB.host}`, `--port=${DB.port}`, `--user=${DB.user}`, `--password=${DB.password}`,
      '--default-character-set=utf8mb4', `--database=${DB.database}`, '--batch', '--raw', '--skip-column-names',
      '--connect-timeout=5', '-e', sql], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
  } catch (e) {
    throw new Error(`mysql 调用失败: ${e.message}\n${(e.stderr || '').toString().slice(0, 300)}`);
  }
}
const mysqlOne = (sql) => { const o = mysql(sql); return o ? o.split(/\r?\n/)[0].split('\t')[0] : ''; };

// ---------------------------------------------------------------------------- HTTP
async function api(method, pathname, opts = {}) {
  const headers = { ...(opts.headers || {}) };
  if (opts.token) headers.Authorization = `Bearer ${opts.token}`;
  let body;
  if (opts.json !== undefined) { headers['Content-Type'] = 'application/json'; body = JSON.stringify(opts.json); }
  else if (opts.form !== undefined) body = opts.form;
  const res = await fetch(BASE + pathname, { method, headers, body, redirect: 'manual' });
  const buf = Buffer.from(await res.arrayBuffer());
  const text = buf.toString('utf8');
  let data = null;
  if ((res.headers.get('content-type') || '').includes('json') && text) { try { data = JSON.parse(text); } catch { /* ignore */ } }
  const setCookies = typeof res.headers.getSetCookie === 'function' ? res.headers.getSetCookie() : [];
  return { status: res.status, headers: res.headers, buf, text, data, setCookies };
}
class Jar {
  constructor() { this.map = new Map(); }
  absorb(r) {
    for (const line of (r.setCookies || [])) {
      const part = line.split(';')[0]; const n = part.slice(0, part.indexOf('=')).trim(); const v = part.slice(part.indexOf('=') + 1);
      if (/max-age=0/i.test(line) || v === '') this.map.delete(n); else this.map.set(n, v);
    }
    return this;
  }
  header() { return [...this.map].map(([k, v]) => `${k}=${v}`).join('; '); }
}
const expectError = (name, r, status, code) => check(`${name} → HTTP ${status} / code ${code}`, r.status === status && r.data?.code === code, brief(r));
const readLog = () => { try { return fs.readFileSync(LOG_FILE, 'utf8'); } catch { return ''; } };
async function waitForCode(email, offset) {
  const esc = email.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const re = new RegExp(`\\[AAALIFE_EMAIL_CODE\\]\\s+purpose=REGISTER\\s+email=${esc}\\s+code=(\\d{6})`);
  const end = Date.now() + 8000;
  while (Date.now() < end) {
    const m = readLog().slice(offset).match(re);
    if (m) return m[1];
    await sleep(80);
  }
  return null;
}
async function registerUser(suffix) {
  const username = `${PREFIX}${RUN}${suffix}`;
  const email = `${PREFIX}${RUN}.${suffix.toLowerCase()}@example.test`;
  const offset = readLog().length;
  const r1 = await api('POST', '/api/auth/email-code', { json: { email, purpose: 'REGISTER' } });
  check(`注册发码 ${username} → 200`, r1.status === 200 && r1.data?.code === 0, brief(r1));
  const code = await waitForCode(email, offset);
  check(`日志取到 ${username} 验证码`, /^\d{6}$/.test(code || ''), String(code));
  const r2 = await api('POST', '/api/auth/register', {
    json: { username, nickname: `测试${suffix}`, email, password: USER_PASSWORD, emailCode: code },
  });
  check(`注册 ${username} → 200（注册成功）`, r2.status === 200 && r2.data?.code === 0, brief(r2));
  return { id: r2.data?.data?.user?.id, username, email, token: r2.data?.data?.accessToken, jar: new Jar().absorb(r2) };
}
function cleanupData() {
  const users = mysql(`SELECT id FROM user WHERE LEFT(username, 7) = '${PREFIX}'`).split(/\r?\n/).filter(Boolean).map(Number);
  for (const id of users) {
    const dir = path.resolve(UPLOAD_DIR, String(id));
    if (dir.startsWith(UPLOAD_DIR + path.sep)) fs.rmSync(dir, { recursive: true, force: true });
  }
  mysql(`
    DELETE m FROM media m JOIN user u ON m.user_id = u.id WHERE LEFT(u.username, 7) = '${PREFIX}';
    DELETE FROM friend_relation WHERE user_id IN (SELECT id FROM user WHERE LEFT(username, 7) = '${PREFIX}')
      OR friend_id IN (SELECT id FROM user WHERE LEFT(username, 7) = '${PREFIX}');
    DELETE FROM friend_apply WHERE from_user_id IN (SELECT id FROM user WHERE LEFT(username, 7) = '${PREFIX}')
      OR to_user_id IN (SELECT id FROM user WHERE LEFT(username, 7) = '${PREFIX}');
    DELETE FROM user_refresh_token WHERE user_id IN (SELECT id FROM user WHERE LEFT(username, 7) = '${PREFIX}');
    DELETE FROM email_verification_code WHERE LEFT(email, 7) = '${PREFIX}';
    DELETE FROM user WHERE LEFT(username, 7) = '${PREFIX}';
  `);
  return users;
}

// ---------------------------------------------------------------------------- main
async function main() {
  if (String(env.MEDIA_PROCESSING_ENABLED).trim().toLowerCase() !== 'false') {
    console.error('本脚本需 legacy 模式：请在本地 .env 设置 MEDIA_PROCESSING_ENABLED=false 后重启后端。');
    process.exit(2);
  }
  if (!ADMIN_PASSWORD) { console.error('缺少 .env 的 ADMIN_PASSWORD'); process.exit(2); }
  section('0. 环境 / 清理 / 旧行为兼容（legacy）');
  check('日志文件可读', fs.existsSync(LOG_FILE), LOG_FILE);
  cleanupData();
  const rules = await api('GET', '/api/meta/upload-rules');
  check('upload-rules 返回第 4 期新上限（image 20MiB / video 1GiB）',
    rules.status === 200 && rules.data?.data?.imageMaxBytes === 20971520 && rules.data?.data?.videoMaxBytes === 1073741824,
    brief(rules));
  check('检测到 MEDIA_PROCESSING_ENABLED=false（legacy）', String(env.MEDIA_PROCESSING_ENABLED).toLowerCase() === 'false');

  let a, b, adminToken = null, adminId = null;
  const adminRefreshBefore = new Set();
  const backupTraffic = trafficPath && fs.existsSync(trafficPath) ? fs.readFileSync(trafficPath, 'utf8') : null;
  let trafficTouched = false;
  let adminIdForCleanup = null;
  try {
    // ------------------------------------------------------------------ users
    section('1. 注册测试用户（SMTP=false：欢迎邮件只跳过）');
    const logBefore = readLog().length;
    a = await registerUser('a'); b = await registerUser('b');
    check('两个测试用户注册成功并拿到 id/token', a.id > 0 && b.id > 0 && a.token && b.token);
    await sleep(400);
    const regLog = readLog().slice(logBefore);
    check('SMTP=false 时欢迎邮件跳过日志出现（a）', regLog.includes('[AAALIFE_WELCOME_EMAIL]') && regLog.includes(`username=${a.username}`));
    check('SMTP=false 时欢迎邮件跳过日志出现（b）', regLog.includes(`username=${b.username}`));
    mysql(`INSERT INTO friend_relation (user_id, friend_id, created_at) VALUES (${a.id}, ${b.id}, NOW()), (${b.id}, ${a.id}, NOW())`);
    check('已写入 A↔B 好友关系（用于验证好友非 owner 规则）', mysqlOne(`SELECT COUNT(*) FROM friend_relation WHERE user_id=${a.id} AND friend_id=${b.id}`) === '1');

    // admin login
    adminId = Number(mysqlOne("SELECT id FROM user WHERE role='ADMIN' LIMIT 1") || 0);
    adminIdForCleanup = adminId;
    for (const line of mysql(`SELECT id FROM user_refresh_token WHERE user_id=${adminId}`).split(/\r?\n/).filter(Boolean)) adminRefreshBefore.add(line);
    const adminLogin = await api('POST', '/api/admin/auth/login', { json: { username: ADMIN_USERNAME, password: ADMIN_PASSWORD } });
    check('管理员登录 → 200', adminLogin.status === 200 && adminLogin.data?.code === 0 && !!adminLogin.data?.data?.accessToken, brief(adminLogin));
    adminToken = adminLogin.data?.data?.accessToken;

    // ------------------------------------------------------------------ upload legacy
    section('2. legacy 上传：直接 READY + MediaVO 新字段');
    const IMG = {
      pub: fs.readFileSync(path.join(ASSETS, 'sunset.jpg')),
      fri: fs.readFileSync(path.join(ASSETS, 'friends-only.png')),
      priv: fs.readFileSync(path.join(ASSETS, 'private-note.png')),
    };
    async function upload(key, filename, type, visibility, title) {
      const form = new FormData();
      form.append('file', new Blob([IMG[key]], { type }), filename);
      form.append('visibility', visibility);
      form.append('title', title);
      const r = await api('POST', '/api/media', { form, token: a.token });
      check(`上传 ${filename} (${visibility}) → 200 PENDING/READY`, r.status === 200 && r.data?.code === 0, brief(r));
      return r.data?.data;
    }
    const mPub = await upload('pub', 'p4-public.jpg', 'image/jpeg', 'PUBLIC', '四期公开图');
    const mFri = await upload('fri', 'p4-friends.png', 'image/png', 'FRIENDS', '四期好友图');
    const mPriv = await upload('priv', 'p4-private.png', 'image/png', 'PRIVATE', '四期私密图');
    check('legacy 上传 processStatus=READY', [mPub, mFri, mPriv].every((m) => m?.processStatus === 'READY'));
    check('legacy 上传 originalSize=fileSize、processedAt 非空、宽高/时长为 null',
      [mPub, mFri, mPriv].every((m) => m && m.originalSize === m.fileSize && typeof m.processedAt === 'string' && m.width === null && m.height === null && m.durationMs === null),
      JSON.stringify([mPub, mFri, mPriv].map((m) => ({ id: m.id, processStatus: m.processStatus, originalSize: m.originalSize, fileSize: m.fileSize }))));
    check('MediaVO 不含 processError（仅 AdminMediaVO 暴露）', [mPub, mFri, mPriv].every((m) => m && !('processError' in m)));

    // ------------------------------------------------------------------ list filter
    section('3. 列表：owner 全部状态；游客/好友只 READY');
    mysql(`UPDATE media SET process_status='PENDING', process_error=NULL WHERE id=${mPub.id};
           UPDATE media SET process_status='PROCESSING' WHERE id=${mFri.id};
           UPDATE media SET process_status='FAILED', process_error='模拟处理失败（测试）', processed_at=NOW() WHERE id=${mPriv.id};`);
    check('SQL 已把素材置为 PENDING / PROCESSING / FAILED',
      mysqlOne(`SELECT CONCAT(process_status,',',IFNULL(process_error,'')) FROM media WHERE id=${mPub.id}`) === 'PENDING,'
      && mysqlOne(`SELECT process_status FROM media WHERE id=${mFri.id}`) === 'PROCESSING'
      && mysqlOne(`SELECT process_status FROM media WHERE id=${mPriv.id}`) === 'FAILED');
    let r = await api('GET', `/api/users/${a.username}/media?size=20`, { token: a.token });
    check('owner 列表含全部 3 条状态（PENDING/PROCESSING/FAILED）',
      r.status === 200 && r.data?.data?.total === 3 && JSON.stringify(r.data.data.items.map((m) => m.processStatus).sort()) === JSON.stringify(['FAILED', 'PENDING', 'PROCESSING']),
      brief(r));
    r = await api('GET', `/api/users/${a.username}/media?size=20`);
    check('游客列表只返回 READY → 0 条', r.status === 200 && r.data?.data?.total === 0, brief(r));
    r = await api('GET', `/api/users/${a.username}/media?size=20`, { token: b.token });
    check('好友列表只返回 READY → 0 条（非 READY 不泄露）', r.status === 200 && r.data?.data?.total === 0, brief(r));
    mysql(`UPDATE media SET process_status='READY' WHERE id=${mPub.id}`);
    r = await api('GET', `/api/users/${a.username}/media?size=20`);
    check('游客列表恢复后仅见 READY 的 mPub（1 条）', r.status === 200 && r.data?.data?.total === 1 && r.data.data.items[0].id === mPub.id, brief(r));
    r = await api('GET', `/api/users/${a.username}/media?size=20`, { token: b.token });
    check('好友列表恢复后仅见 READY 的 mPub（1 条）', r.status === 200 && r.data?.data?.total === 1 && r.data.data.items[0].id === mPub.id, brief(r));
    mysql(`UPDATE media SET process_status='PENDING' WHERE id=${mPub.id}`);

    // ------------------------------------------------------------------ detail / stream / download
    section('4. 详情/stream/download 状态规则：非 owner 40402；owner/admin 40930/40931');
    expectError('PENDING：游客详情', await api('GET', `/api/media/${mPub.id}`), 404, 40402);
    expectError('PENDING：好友详情', await api('GET', `/api/media/${mPub.id}`, { token: b.token }), 404, 40402);
    expectError('PENDING：游客 stream', await api('GET', `/api/media/${mPub.id}/stream`), 404, 40402);
    expectError('PENDING：好友 stream', await api('GET', `/api/media/${mPub.id}/stream`, { token: b.token }), 404, 40402);
    expectError('PENDING：游客 download', await api('GET', `/api/media/${mPub.id}/download`), 404, 40402);
    expectError('PENDING：owner 详情', await api('GET', `/api/media/${mPub.id}`, { token: a.token }), 409, 40930);
    expectError('PENDING：owner stream', await api('GET', `/api/media/${mPub.id}/stream`, { token: a.token }), 409, 40930);
    expectError('PENDING：owner download', await api('GET', `/api/media/${mPub.id}/download`, { token: a.token }), 409, 40930);
    r = await api('GET', `/api/media/${mPub.id}`, { token: a.token });
    check('40930 文案为「素材正在处理中，请稍后再试」', r.data?.message === '素材正在处理中，请稍后再试', brief(r));
    mysql(`UPDATE media SET process_status='PROCESSING' WHERE id=${mPub.id}`);
    expectError('PROCESSING：owner 详情', await api('GET', `/api/media/${mPub.id}`, { token: a.token }), 409, 40930);
    expectError('PROCESSING：游客详情', await api('GET', `/api/media/${mPub.id}`), 404, 40402);
    mysql(`UPDATE media SET process_status='FAILED', process_error='模拟处理失败（测试）', processed_at=NOW() WHERE id=${mPub.id}`);
    expectError('FAILED：owner 详情', await api('GET', `/api/media/${mPub.id}`, { token: a.token }), 409, 40931);
    expectError('FAILED：owner stream', await api('GET', `/api/media/${mPub.id}/stream`, { token: a.token }), 409, 40931);
    expectError('FAILED：owner download', await api('GET', `/api/media/${mPub.id}/download`, { token: a.token }), 409, 40931);
    expectError('FAILED：游客详情', await api('GET', `/api/media/${mPub.id}`), 404, 40402);
    expectError('FAILED：好友详情', await api('GET', `/api/media/${mPub.id}`, { token: b.token }), 404, 40402);
    r = await api('GET', `/api/media/${mPub.id}`, { token: a.token });
    check('40931 文案为「素材处理失败，请删除后重新上传」', r.data?.message === '素材处理失败，请删除后重新上传', brief(r));
    r = await api('GET', `/api/media/${mPub.id}/stream`, { token: a.token });
    check('40931 响应为 JSON 且不返回文件字节', (r.headers.get('content-type') || '').includes('application/json') && !r.buf.equals(IMG.pub), `ct=${r.headers.get('content-type')} len=${r.buf.length}`);

    section('5. 管理员素材：全部状态 + processError；admin stream/download 同规则');
    r = await api('GET', `/api/admin/media/${mPub.id}`, { token: adminToken });
    check('admin 详情：FAILED + processError + 新字段',
      r.status === 200 && r.data?.data?.processStatus === 'FAILED' && r.data?.data?.processError === '模拟处理失败（测试）'
      && r.data?.data?.originalSize === IMG.pub.length && r.data?.data?.width === null && r.data?.data?.durationMs === null && 'processedAt' in r.data.data,
      brief(r));
    expectError('admin FAILED stream → 40931', await api('GET', `/api/admin/media/${mPub.id}/stream`, { token: adminToken }), 409, 40931);
    expectError('admin FAILED download → 40931', await api('GET', `/api/admin/media/${mPub.id}/download`, { token: adminToken }), 409, 40931);
    expectError('admin PENDING stream → 40930', await api('GET', `/api/admin/media/${mFri.id}/stream`, { token: adminToken }), 409, 40930);
    r = await api('GET', `/api/admin/media?keyword=${encodeURIComponent(a.username)}&size=20`, { token: adminToken });
    const admItems = r.data?.data?.items || [];
    check('admin 素材列表含全部 3 条（含 PRIVATE）及状态/错误', admItems.length === 3
      && admItems.some((m) => m.id === mPub.id && m.processStatus === 'FAILED' && m.processError === '模拟处理失败（测试）')
      && admItems.some((m) => m.id === mFri.id && m.processStatus === 'PROCESSING' && m.processError === null)
      && admItems.some((m) => m.id === mPriv.id && m.processStatus === 'FAILED'),
      JSON.stringify(admItems.map((m) => ({ id: m.id, s: m.processStatus, e: m.processError }))));
    mysql(`UPDATE media SET process_status='READY', process_error=NULL WHERE id=${mFri.id}`);
    r = await api('GET', `/api/admin/media/${mFri.id}/stream`, { token: adminToken });
    check('admin READY stream → 200 字节一致 + no-store', r.status === 200 && r.buf.equals(IMG.fri) && cc(r).includes('no-store'), `HTTP ${r.status} len=${r.buf.length} cc=${cc(r)}`);
    mysql(`UPDATE media SET process_status='PENDING' WHERE id=${mFri.id}`);

    section('6. PENDING/PROCESSING/FAILED 仍可 PATCH/DELETE（仅 owner）');
    r = await api('PATCH', `/api/media/${mPub.id}`, { token: a.token, json: { title: '四期失败素材改名', description: '仍可编辑', visibility: 'PUBLIC' } });
    check('owner PATCH FAILED 素材 → 200，状态保持 FAILED', r.status === 200 && r.data?.data?.title === '四期失败素材改名' && r.data?.data?.processStatus === 'FAILED', brief(r));
    r = await api('PATCH', `/api/media/${mPub.id}`, { token: b.token, json: { title: '越权改名', description: '', visibility: 'PUBLIC' } });
    check('好友 PATCH 他人 FAILED 素材 → 40302（owner-only 不变）', r.status === 403 && r.data?.code === 40302, brief(r));
    r = await api('DELETE', `/api/media/${mPub.id}`, { token: a.token });
    check('owner DELETE FAILED 素材 → 200 {id}', r.status === 200 && r.data?.data?.id === mPub.id && Object.keys(r.data?.data || {}).length === 1, brief(r));
    check('DELETE FAILED 后 DB 行删除', mysqlOne(`SELECT COUNT(*) FROM media WHERE id=${mPub.id}`) === '0');
    r = await api('DELETE', `/api/media/${mFri.id}`, { token: a.token });
    check('owner DELETE PENDING 素材 → 200', r.status === 200 && r.data?.data?.id === mFri.id, brief(r));

    // ------------------------------------------------------------------ admin system
    section('7. GET /api/admin/system：权限、no-store、结构、traffic 缺失/告警');
    r = await api('GET', '/api/admin/system');
    expectError('游客 /api/admin/system → 40100', r, 401, 40100);
    check('游客 401 响应带 no-store', cc(r).includes('no-store'), cc(r));
    r = await api('GET', '/api/admin/system', { token: a.token });
    expectError('普通用户 /api/admin/system → 40300', r, 403, 40300);
    if (trafficPath && fs.existsSync(trafficPath)) fs.rmSync(trafficPath, { force: true });
    r = await api('GET', '/api/admin/system', { token: adminToken });
    const sys = r.data?.data;
    check('管理员 /api/admin/system → 200 + no-store', r.status === 200 && r.data?.code === 0 && cc(r).includes('no-store'), `HTTP ${r.status} cc=${cc(r)}`);
    check('serverCount=1；server 基础信息齐全；loadAverage 为 3 个数字',
      sys?.serverCount === 1 && typeof sys?.generatedAt === 'string' && typeof sys.server?.hostname === 'string'
      && typeof sys.server?.os === 'string' && typeof sys.server?.kernel === 'string' && typeof sys.server?.architecture === 'string'
      && typeof sys.server?.cpuModel === 'string' && Number.isInteger(sys.server?.cpuCores) && sys.server.cpuCores >= 1
      && Array.isArray(sys.server?.loadAverage) && sys.server.loadAverage.length === 3 && sys.server.loadAverage.every((n) => typeof n === 'number')
      && typeof sys.server?.uptimeSeconds === 'number' && sys.server.uptimeSeconds >= 0
      && typeof sys.server?.javaVersion === 'string' && typeof sys.server?.appVersion === 'string',
      JSON.stringify(sys?.server));
    check('memory/storage 字段齐全且数值自洽',
      sys?.memory && sys.memory.totalBytes >= 0 && sys.memory.usedBytes >= 0 && sys.memory.availableBytes >= 0
      && typeof sys.memory.usedPercent === 'number' && sys.memory.usedBytes + sys.memory.availableBytes <= sys.memory.totalBytes + 1
      && sys?.storage && sys.storage.totalBytes > 0 && sys.storage.freeBytes >= 0 && sys.storage.usedBytes + sys.storage.freeBytes === sys.storage.totalBytes
      && typeof sys.storage.usedPercent === 'number' && sys.storage.uploadsBytes >= 0 && sys.storage.uploadsFiles >= 0
      && typeof sys.memory.swapTotalBytes === 'number' && typeof sys.memory.swapUsedBytes === 'number' && typeof sys.memory.swapUsedPercent === 'number',
      JSON.stringify({ mem: sys?.memory, storage: sys?.storage }));
    check('traffic.json 缺失 → available=false，数值 0 / 时间为 null，接口仍 200',
      sys?.traffic?.available === false && sys.traffic.usedBytes === 0 && sys.traffic.quotaBytes === 0 && sys.traffic.remainingBytes === 0
      && sys.traffic.usedPercent === 0 && sys.traffic.cycleStart === null && sys.traffic.cycleEnd === null && sys.traffic.measuredAt === null && typeof sys.traffic.note === 'string',
      JSON.stringify(sys?.traffic));
    check('thresholds 来自配置（80/90/80/90）',
      sys?.thresholds?.storageWarnPercent === 80 && sys.thresholds.storageCriticalPercent === 90
      && sys.thresholds.trafficWarnPercent === 80 && sys.thresholds.trafficCriticalPercent === 90, JSON.stringify(sys?.thresholds));
    check('alerts 为数组；无 traffic 时不产生 traffic 告警', Array.isArray(sys?.alerts) && !sys.alerts.some((x) => x.key === 'traffic'), JSON.stringify(sys?.alerts));
    const sysText = JSON.stringify(sys || {});
    check('响应不泄露磁盘路径/环境变量/密钥',
      !/storageKey|storage_key|UPLOAD_DIR|DB_PASSWORD|JWT_SECRET|MAIL_PASSWORD|TRAFFIC_STATE_FILE|ADMIN_PASSWORD/i.test(sysText)
      && !sysText.includes(UPLOAD_DIR) && !sysText.includes('F:') && !sysText.includes('/opt/banmu'), sysText.slice(0, 300));
    if (trafficPath && path.dirname(trafficPath)) {
      fs.mkdirSync(path.dirname(trafficPath), { recursive: true });
      const quota = 107374182400;
      const writeTraffic = (pct) => {
        trafficTouched = true;
        const used = Math.round(quota * pct / 100);
        fs.writeFileSync(trafficPath, JSON.stringify({
          version: 1, cycleStart: '2026-12-22T13:00:00+08:00', cycleEnd: '2027-01-23T00:00:00+08:00',
          quotaBytes: quota, usedBytes: used, remainingBytes: quota - used, usedPercent: pct,
          measuredAt: '2026-12-22T16:39:00+08:00', source: 'local-net-counter',
          note: '本地网卡计数统计，仅供参考；实际以华为云控制台为准',
        }), 'utf8');
      };
      writeTraffic(85);
      r = await api('GET', '/api/admin/system', { token: adminToken });
      const t85 = r.data?.data;
      const ta = (t85?.alerts || []).find((x) => x.key === 'traffic');
      check('traffic.json 85% → available=true + 字段映射正确',
        t85?.traffic?.available === true && t85.traffic.quotaBytes === quota && t85.traffic.usedBytes === Math.round(quota * 0.85)
        && t85.traffic.usedPercent === 85 && t85.traffic.cycleStart === '2026-12-22T13:00:00+08:00'
        && t85.traffic.cycleEnd === '2027-01-23T00:00:00+08:00' && t85.traffic.measuredAt === '2026-12-22T16:39:00+08:00'
        && t85.traffic.source === 'local-net-counter' && typeof t85.traffic.note === 'string' && !('interfaces' in t85.traffic),
        JSON.stringify(t85?.traffic));
      check('85% → traffic WARNING 告警（阈值 80、percent 85、remainingBytes）',
        ta && ta.level === 'WARNING' && ta.title === '流量使用接近上限' && ta.percent === 85 && ta.thresholdPercent === 80
        && ta.remainingBytes === quota - Math.round(quota * 0.85) && typeof ta.message === 'string' && ta.message.includes('85.0%'),
        JSON.stringify(ta));
      check('alerts 顺序 storage → traffic（若 storage 也有告警）',
        t85.alerts.every((x, i) => i === 0 || t85.alerts[i - 1].key !== 'traffic' || x.key === 'traffic'), JSON.stringify(t85.alerts.map((x) => x.key)));
      writeTraffic(92);
      r = await api('GET', '/api/admin/system', { token: adminToken });
      const ta92 = (r.data?.data?.alerts || []).find((x) => x.key === 'traffic');
      check('92% → traffic CRITICAL 告警（阈值 90）', ta92 && ta92.level === 'CRITICAL' && ta92.thresholdPercent === 90 && ta92.percent === 92, JSON.stringify(ta92));
      writeTraffic(50);
      r = await api('GET', '/api/admin/system', { token: adminToken });
      check('50% → 无 traffic 告警', r.status === 200 && !(r.data?.data?.alerts || []).some((x) => x.key === 'traffic'), JSON.stringify(r.data?.data?.alerts));
      fs.rmSync(trafficPath, { force: true });
      r = await api('GET', '/api/admin/system', { token: adminToken });
      check('删除 traffic.json 后恢复 available=false', r.status === 200 && r.data?.data?.traffic?.available === false, brief(r));
    } else {
      console.log('  [SKIP] 未配置可写的 TRAFFIC_STATE_FILE，跳过流量文件注入用例');
    }
  } catch (err) {
    state.fail += 1;
    state.failures.push(`[unexpected] ${err?.stack || err}`);
    console.error('\n[UNEXPECTED]', err);
  } finally {
    section('8. 清理');
    try {
      if (trafficTouched && trafficPath) {
        if (backupTraffic !== null) fs.writeFileSync(trafficPath, backupTraffic, 'utf8');
        else fs.rmSync(trafficPath, { force: true });
      }
      const cleaned = cleanupData();
      check('已清理 p4test_ 测试用户/素材/文件', mysqlOne(`SELECT COUNT(*) FROM user WHERE LEFT(username, 7) = '${PREFIX}'`) === '0',
        `cleaned=${cleaned.length}`);
      if (adminIdForCleanup) {
        const before = [...adminRefreshBefore];
        const where = before.length ? ` AND id NOT IN (${before.join(',')})` : '';
        mysql(`DELETE FROM user_refresh_token WHERE user_id=${adminIdForCleanup}${where}`);
      }
    } catch (e) {
      console.error('清理失败：', e.message);
    }
  }

  section('9. 结果');
  console.log(`通过 ${state.pass} 项，失败 ${state.fail} 项`);
  if (state.failures.length) {
    console.log('失败明细：');
    for (const f of state.failures) console.log('  - ' + f);
    process.exitCode = 1;
  }
}

await main();
