// ============================================================================
// 半亩 第 4b 期 · 流畅播放版/封面/主文件语义 HTTP 验证（本地 legacy 模式可跑；不依赖 ffmpeg/ImageMagick）
//
// 前置：后端已启动，且本地 .env 设置 MEDIA_PROCESSING_ENABLED=false（legacy）。
//   本脚本用 SQL + 手写文件模拟 worker 已产出的 playback/cover（worker 关闭避免抢行），验证：
//   - upload-rules 含 mov / video/quicktime；.mov 上传接受（ftyp 魔数）/ 错误 MIME/魔数拒绝；
//   - legacy 上传 MediaVO 新字段存在且为 null（playbackSize=null, coverUrl=null）；旧行行为不变；
//   - playback：stream=playback（含 Range 206）、download=main；无 playback/复用 main 时 stream=main；
//   - cover：普通端 /api/media/{id}/cover（private,no-cache）、admin /api/admin/media/{id}/cover（no-store）；
//     权限与 detail 相同（40100/40301/40402）、非 READY 40930/40931、无封面 40404；
//   - MediaVO/AdminMediaVO：playbackSize、coverUrl（不暴露 key/storage）；复用 main 时 playbackSize=fileSize；
//   - admin overview mediaBytes = main +（playback_key<>storage_key 的 playback）+ cover（复用不计）；
//   - DELETE 清理 main + playback（去重）+ cover；overview 相应减少。
// 用法： node scripts/phase4b-smoke.mjs   （自动清理 p4b_* 测试数据）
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
const USER_PASSWORD = 'Phase4bTest@Pass123';
const RUN = String(Date.now()).slice(-6);
const PREFIX = 'p4b_';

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
  check(`注册 ${username} → 200（注册成功；SMTP=false 不发真实邮件）`, r2.status === 200 && r2.data?.code === 0, brief(r2));
  return { id: r2.data?.data?.user?.id, username, email, token: r2.data?.data?.accessToken };
}
function cleanupData() {
  const users = mysql(`SELECT id FROM user WHERE LEFT(username, 4) = '${PREFIX}'`).split(/\r?\n/).filter(Boolean).map(Number);
  for (const id of users) {
    const dir = path.resolve(UPLOAD_DIR, String(id));
    if (dir.startsWith(UPLOAD_DIR + path.sep)) fs.rmSync(dir, { recursive: true, force: true });
  }
  mysql(`
    DELETE m FROM media m JOIN user u ON m.user_id = u.id WHERE LEFT(u.username, 4) = '${PREFIX}';
    DELETE FROM friend_relation WHERE user_id IN (SELECT id FROM user WHERE LEFT(username, 4) = '${PREFIX}')
      OR friend_id IN (SELECT id FROM user WHERE LEFT(username, 4) = '${PREFIX}');
    DELETE FROM friend_apply WHERE from_user_id IN (SELECT id FROM user WHERE LEFT(username, 4) = '${PREFIX}')
      OR to_user_id IN (SELECT id FROM user WHERE LEFT(username, 4) = '${PREFIX}');
    DELETE FROM user_refresh_token WHERE user_id IN (SELECT id FROM user WHERE LEFT(username, 4) = '${PREFIX}');
    DELETE FROM email_verification_code WHERE LEFT(email, 4) = '${PREFIX}';
    DELETE FROM user WHERE LEFT(username, 4) = '${PREFIX}';
  `);
  return users;
}
function derivedKey(storageKey, suffix) {
  const slash = Math.max(storageKey.lastIndexOf('/'), storageKey.lastIndexOf('\\'));
  const dot = storageKey.lastIndexOf('.');
  const base = dot > slash ? storageKey.slice(0, dot) : storageKey;
  return base + suffix;
}
function writeUpload(relKey, buf) {
  const target = path.resolve(UPLOAD_DIR, relKey);
  if (!target.startsWith(UPLOAD_DIR + path.sep)) throw new Error('unsafe key ' + relKey);
  fs.mkdirSync(path.dirname(target), { recursive: true });
  fs.writeFileSync(target, buf);
  return target;
}
const existsUpload = (relKey) => fs.existsSync(path.resolve(UPLOAD_DIR, relKey));

async function main() {
  if (String(env.MEDIA_PROCESSING_ENABLED).trim().toLowerCase() !== 'false') {
    console.error('本脚本需 legacy 模式：请在本地 .env 设置 MEDIA_PROCESSING_ENABLED=false 后重启后端。');
    process.exit(2);
  }
  if (!ADMIN_PASSWORD) { console.error('缺少 .env 的 ADMIN_PASSWORD'); process.exit(2); }
  section('0. 环境 / 清理 / upload-rules（含 mov）');
  cleanupData();
  const rules = await api('GET', '/api/meta/upload-rules');
  check('upload-rules.videoExtensions = mp4,webm,mov', rules.status === 200 && JSON.stringify(rules.data?.data?.videoExtensions) === JSON.stringify(['mp4', 'webm', 'mov']), JSON.stringify(rules.data?.data?.videoExtensions));
  check('upload-rules.accept 含 video/quicktime', rules.status === 200 && rules.data?.data?.accept === 'image/jpeg,image/png,image/gif,image/webp,video/mp4,video/webm,video/quicktime', String(rules.data?.data?.accept));
  check('upload-rules 上限仍为 20MiB / 1GiB', rules.data?.data?.imageMaxBytes === 20971520 && rules.data?.data?.videoMaxBytes === 1073741824);

  let a, b, adminToken = null, adminId = null;
  const adminRefreshBefore = new Set();
  try {
    section('1. 测试用户 + 管理员登录（SMTP=false，不发真实邮件）');
    a = await registerUser('a'); b = await registerUser('b');
    check('A/B 注册成功', a.id > 0 && b.id > 0 && a.token && b.token);
    adminId = Number(mysqlOne("SELECT id FROM user WHERE role='ADMIN' LIMIT 1") || 0);
    for (const line of mysql(`SELECT id FROM user_refresh_token WHERE user_id=${adminId}`).split(/\r?\n/).filter(Boolean)) adminRefreshBefore.add(line);
    const adminLogin = await api('POST', '/api/admin/auth/login', { json: { username: ADMIN_USERNAME, password: ADMIN_PASSWORD } });
    check('管理员登录 → 200', adminLogin.status === 200 && !!adminLogin.data?.data?.accessToken, brief(adminLogin));
    adminToken = adminLogin.data?.data?.accessToken;

    const IMG = {
      pub: fs.readFileSync(path.join(ASSETS, 'sunset.jpg')),
      fri: fs.readFileSync(path.join(ASSETS, 'friends-only.png')),
      priv: fs.readFileSync(path.join(ASSETS, 'private-note.png')),
      nocover: fs.readFileSync(path.join(ASSETS, 'sample.webp')),
      vid: fs.readFileSync(path.join(ASSETS, 'demo.webm')),
      cover: fs.readFileSync(path.join(ASSETS, 'frame1.jpg')),
    };
    async function upload(key, filename, type, visibility, title) {
      const form = new FormData();
      form.append('file', new Blob([IMG[key]], { type }), filename);
      form.append('visibility', visibility);
      form.append('title', title);
      const r = await api('POST', '/api/media', { form, token: a.token });
      check(`上传 ${filename} (${visibility}) → 200 READY（legacy）`, r.status === 200 && r.data?.data?.processStatus === 'READY', brief(r));
      return r.data?.data;
    }
    async function uploadBuf(buf, filename, type, visibility, title) {
      const form = new FormData();
      form.append('file', new Blob([buf], { type }), filename);
      form.append('visibility', visibility);
      form.append('title', title);
      return api('POST', '/api/media', { form, token: a.token });
    }

    section('2. .mov 上传：ftyp 魔数接受 / 错误 MIME、魔数拒绝；legacy 新字段为 null');
    const movHeader = Buffer.alloc(64);
    movHeader.writeUInt32BE(0x14, 0); movHeader.write('ftyp', 4, 'ascii'); movHeader.write('qt  ', 8, 'ascii'); movHeader.write('qt  ', 12, 'ascii');
    let r = await uploadBuf(movHeader, 'clip.mov', 'video/quicktime', 'PUBLIC', 'MOV测试');
    const mMov = r.data?.data;
    check('H.264 .mov（ftyp qt 魔数）上传 → 200 video/quicktime', r.status === 200 && mMov?.mimeType === 'video/quicktime' && mMov?.mediaType === 'VIDEO', brief(r));
    check('legacy .mov 不处理：原文件名保持 .mov、playbackSize/coverUrl=null', mMov?.originalName === 'clip.mov' && mMov?.playbackSize === null && mMov?.coverUrl === null, JSON.stringify({ n: mMov?.originalName, ps: mMov?.playbackSize, cu: mMov?.coverUrl }));
    r = await uploadBuf(Buffer.from('GIF89a-not-a-mov'), 'fake.mov', 'video/quicktime', 'PUBLIC', '坏MOV');
    expectError('.mov 魔数不符（GIF 内容）→ 41500', r, 415, 41500);
    r = await uploadBuf(movHeader, 'badmime.mov', 'video/mp4', 'PUBLIC', '错MIME MOV');
    expectError('.mov 声明 video/mp4（MIME 不一致）→ 41500', r, 415, 41500);
    const classicMov = Buffer.alloc(64);
    classicMov.writeUInt32BE(0x20, 0); classicMov.write('moov', 4, 'ascii');
    r = await uploadBuf(classicMov, 'old.mov', 'video/quicktime', 'PUBLIC', '经典MOV');
    check('.mov 经典 QuickTime 顶层 atom（moov@4，无 ftyp）也接受 → 200', r.status === 200 && r.data?.data?.mimeType === 'video/quicktime', brief(r));

    section('3. 上传素材（图片 3 张 + 视频 + 复用视频 + 无封面图）');
    const mPub = await upload('pub', 'p4b-public.jpg', 'image/jpeg', 'PUBLIC', '四b公开图');
    const mFri = await upload('fri', 'p4b-friends.png', 'image/png', 'FRIENDS', '四b好友图');
    const mPriv = await upload('priv', 'p4b-private.png', 'image/png', 'PRIVATE', '四b私密图');
    const mNoCover = await upload('nocover', 'p4b-nocover.webp', 'image/webp', 'PUBLIC', '四b无封面');
    const mVideo = await upload('vid', 'p4b-legacy.webm', 'video/webm', 'PUBLIC', '四b视频');
    const mReuse = await upload('vid', 'p4b-reuse.webm', 'video/webm', 'PUBLIC', '四b复用视频');
    check('legacy 全部 READY 且 playbackSize/coverUrl 为 null（新字段存在）',
      [mPub, mFri, mPriv, mNoCover, mVideo, mReuse].every((m) => m && m.processStatus === 'READY' && m.playbackSize === null && m.coverUrl === null && Object.hasOwn(m, 'playbackSize') && Object.hasOwn(m, 'coverUrl')));
    check('MediaVO 不暴露 playbackKey/coverKey/storageKey', [mPub, mVideo].every((m) => !('playbackKey' in m) && !('coverKey' in m) && !('storageKey' in m)));

    const sk = {};
    for (const m of [mPub, mFri, mPriv, mNoCover, mVideo, mReuse]) sk[m.id] = mysqlOne(`SELECT storage_key FROM media WHERE id=${m.id}`);
    check('DB storage_key 均为 {userId}/{uuid}.{ext}', Object.values(sk).every((k) => k.startsWith(`${a.id}/`)));

    // 安装封面（模拟 worker 产出）：JPG 文件 + DB 字段
    function installCover(m, skey) {
      const coverKey = derivedKey(skey, '-cover.jpg');
      writeUpload(coverKey, IMG.cover);
      mysql(`UPDATE media SET cover_key='${coverKey}', cover_size=${IMG.cover.length}, cover_mime='image/jpeg', cover_width=640, cover_height=360 WHERE id=${m.id}`);
      return { coverKey, coverSize: IMG.cover.length };
    }
    const covPub = installCover(mPub, sk[mPub.id]);
    const covFri = installCover(mFri, sk[mFri.id]);
    const covPriv = installCover(mPriv, sk[mPriv.id]);
    // mVideo：模拟已处理新视频（main mime mp4/originalName .mp4；独立 720p playback 文件 + cover）
    const pbKey = derivedKey(sk[mVideo.id], '-playback.mp4');
    const pbBuf = IMG.vid.subarray(0, 12345);
    writeUpload(pbKey, pbBuf);
    const covVideo = installCover(mVideo, sk[mVideo.id]);
    mysql(`UPDATE media SET mime_type='video/mp4', original_name='p4b-legacy.mp4', width=1920, height=1080, duration_ms=6000, playback_key='${pbKey}', playback_size=${pbBuf.length}, playback_width=1280, playback_height=720 WHERE id=${mVideo.id}`);
    // mReuse：模拟 main 已 ≤720p 且 ≤1.5Mbps → playback_key=storage_key（复用 main，不加额外文件）
    const covReuse = installCover(mReuse, sk[mReuse.id]);
    mysql(`UPDATE media SET mime_type='video/mp4', original_name='p4b-reuse.mp4', playback_key='${sk[mReuse.id]}', playback_size=file_size, playback_width=1280, playback_height=720 WHERE id=${mReuse.id}`);
    check('DB 已写入 playback/cover 字段（mVideo 独立 playback；mReuse 复用 main）',
      mysqlOne(`SELECT CONCAT(playback_key,'|',playback_size,'|',cover_key) FROM media WHERE id=${mVideo.id}`) === `${pbKey}|${pbBuf.length}|${covVideo.coverKey}`
      && mysqlOne(`SELECT CONCAT(playback_key=storage_key,'|',playback_size=file_size) FROM media WHERE id=${mReuse.id}`) === '1|1');

    section('4. MediaVO 字段 / stream=播放版 / download=主文件（含 Range）');
    r = await api('GET', `/api/media/${mVideo.id}`, { token: a.token });
    const vDetail = r.data?.data;
    check('owner 详情：playbackSize=720p 文件大小、coverUrl=/api/media/{id}/cover、stream/download URL 不变',
      r.status === 200 && vDetail?.playbackSize === pbBuf.length && vDetail?.coverUrl === `/api/media/${mVideo.id}/cover`
      && vDetail?.streamUrl === `/api/media/${mVideo.id}/stream` && vDetail?.downloadUrl === `/api/media/${mVideo.id}/download`
      && vDetail?.width === 1920 && vDetail?.height === 1080 && vDetail?.mimeType === 'video/mp4' && vDetail?.originalName === 'p4b-legacy.mp4',
      JSON.stringify({ ps: vDetail?.playbackSize, cu: vDetail?.coverUrl, w: vDetail?.width, n: vDetail?.originalName }));
    r = await api('GET', `/api/media/${mVideo.id}/stream`, { token: a.token });
    check('stream owner → 200 字节=playback（非 main）', r.status === 200 && r.buf.equals(pbBuf) && r.headers.get('content-type') === 'video/mp4' && r.headers.get('accept-ranges') === 'bytes', `HTTP ${r.status} len=${r.buf.length}/${pbBuf.length} ct=${r.headers.get('content-type')}`);
    r = await api('GET', `/api/media/${mVideo.id}/stream`, { headers: { Range: 'bytes=0-9' } });
    check('stream 游客 Range 0-9 → 206 播放版前 10 字节 + Content-Range 按 playback 大小', r.status === 206 && r.buf.equals(pbBuf.subarray(0, 10)) && r.headers.get('content-range') === `bytes 0-9/${pbBuf.length}`, `HTTP ${r.status} len=${r.buf.length} cr=${r.headers.get('content-range')}`);
    r = await api('GET', `/api/media/${mVideo.id}/download`, { token: a.token });
    check('download owner → 200 字节=main（非 playback）', r.status === 200 && r.buf.equals(IMG.vid) && r.headers.get('content-type') === 'video/mp4' && (r.headers.get('content-disposition') || '').includes('attachment'), `HTTP ${r.status} len=${r.buf.length}/${IMG.vid.length}`);
    r = await api('GET', `/api/media/${mVideo.id}/download`);
    check('download 游客 PUBLIC → 200 main 字节', r.status === 200 && r.buf.equals(IMG.vid));
    r = await api('GET', `/api/media/${mReuse.id}`, { token: a.token });
    check('复用 main：playbackSize=fileSize、coverUrl 存在', r.data?.data?.playbackSize === r.data?.data?.fileSize && r.data?.data?.coverUrl === `/api/media/${mReuse.id}/cover`, JSON.stringify(r.data?.data));
    r = await api('GET', `/api/media/${mReuse.id}/stream`, { token: a.token });
    check('复用 main：stream 字节=main 文件', r.status === 200 && r.buf.equals(IMG.vid), `HTTP ${r.status} len=${r.buf.length}`);
    r = await api('GET', `/api/media/${mPub.id}`, { token: a.token });
    check('图片：playbackSize=null、coverUrl 存在', r.data?.data?.playbackSize === null && r.data?.data?.coverUrl === `/api/media/${mPub.id}/cover`, JSON.stringify(r.data?.data));
    r = await api('GET', `/api/media/${mNoCover.id}`);
    check('无封面旧图：coverUrl=null', r.status === 200 && r.data?.data?.coverUrl === null && r.data?.data?.playbackSize === null, brief(r));

    section('5. 封面端点：内容/头/权限/非 READY/无封面 40404/admin no-store');
    r = await api('GET', `/api/media/${mPub.id}/cover`);
    check('游客 PUBLIC 封面 → 200 image/jpeg、字节=cover、Content-Length、nosniff、private,no-cache',
      r.status === 200 && r.buf.equals(IMG.cover) && r.headers.get('content-type') === 'image/jpeg'
      && r.headers.get('content-length') === String(IMG.cover.length) && r.headers.get('x-content-type-options') === 'nosniff'
      && cc(r).includes('private') && cc(r).includes('no-cache'),
      `HTTP ${r.status} ct=${r.headers.get('content-type')} cl=${r.headers.get('content-length')} cc=${cc(r)}`);
    r = await api('GET', `/api/media/${mPriv.id}/cover`);
    expectError('游客 PRIVATE 封面 → 40100（同 assertCanView）', r, 401, 40100);
    r = await api('GET', `/api/media/${mPriv.id}/cover`, { token: b.token });
    expectError('B 非 owner 看 PRIVATE 封面 → 40301', r, 403, 40301);
    r = await api('GET', `/api/media/${mPriv.id}/cover`, { token: a.token });
    check('owner PRIVATE 封面 → 200 字节=cover', r.status === 200 && r.buf.equals(IMG.cover), brief(r));
    r = await api('GET', `/api/media/${mFri.id}/cover`, { token: b.token });
    expectError('B 非好友看 FRIENDS 封面 → 40301', r, 403, 40301);
    mysql(`INSERT INTO friend_relation (user_id, friend_id, created_at) VALUES (${a.id}, ${b.id}, NOW()), (${b.id}, ${a.id}, NOW())`);
    r = await api('GET', `/api/media/${mFri.id}/cover`, { token: b.token });
    check('成为好友后 B 看 FRIENDS 封面 → 200 字节=cover', r.status === 200 && r.buf.equals(IMG.cover), brief(r));
    r = await api('GET', `/api/admin/media/${mPriv.id}/cover`, { token: adminToken });
    check('admin 看 PRIVATE 封面 → 200 + no-store + nosniff', r.status === 200 && r.buf.equals(IMG.cover) && cc(r).includes('no-store') && r.headers.get('x-content-type-options') === 'nosniff', `HTTP ${r.status} cc=${cc(r)}`);
    r = await api('GET', `/api/admin/media/${mPriv.id}/cover`);
    expectError('游客 /api/admin/.../cover → 40100', r, 401, 40100);
    check('游客 admin cover 401 带 no-store', cc(r).includes('no-store'), cc(r));
    r = await api('GET', `/api/admin/media/${mPriv.id}/cover`, { token: a.token });
    expectError('普通用户 /api/admin/.../cover → 40300', r, 403, 40300);
    r = await api('GET', `/api/media/${mNoCover.id}/cover`, { token: a.token });
    expectError('READY 无封面（owner）→ 40404', r, 404, 40404);
    r = await api('GET', `/api/media/${mNoCover.id}/cover`);
    expectError('READY 无封面（游客 PUBLIC）→ 40404', r, 404, 40404);
    r = await api('GET', `/api/admin/media/${mNoCover.id}/cover`, { token: adminToken });
    expectError('READY 无封面（admin）→ 40404', r, 404, 40404);
    check('封面响应不暴露 key/路径', !r.text.includes('cover_key') && !r.text.includes(UPLOAD_DIR));

    // 非 READY：owner 40930/40931、非 owner 40402、admin 40930/40931；coverUrl=null
    mysql(`UPDATE media SET process_status='PENDING' WHERE id=${mVideo.id}`);
    r = await api('GET', `/api/media/${mVideo.id}`, { token: a.token });
    expectError('PENDING owner 详情 → 40930', r, 409, 40930);
    r = await api('GET', `/api/media/${mVideo.id}/cover`, { token: a.token });
    expectError('PENDING owner cover → 40930', r, 409, 40930);
    r = await api('GET', `/api/media/${mVideo.id}/cover`);
    expectError('PENDING 游客 cover → 40402', r, 404, 40402);
    r = await api('GET', `/api/admin/media/${mVideo.id}/cover`, { token: adminToken });
    expectError('PENDING admin cover → 40930', r, 409, 40930);
    mysql(`UPDATE media SET process_status='FAILED', process_error='模拟失败' WHERE id=${mVideo.id}`);
    r = await api('GET', `/api/media/${mVideo.id}/cover`, { token: a.token });
    expectError('FAILED owner cover → 40931', r, 409, 40931);
    r = await api('GET', `/api/media/${mVideo.id}/cover`, { token: b.token });
    expectError('FAILED 好友 cover → 40402', r, 404, 40402);
    r = await api('GET', `/api/admin/media/${mVideo.id}/cover`, { token: adminToken });
    expectError('FAILED admin cover → 40931', r, 409, 40931);
    r = await api('GET', `/api/admin/media/${mVideo.id}`, { token: adminToken });
    check('FAILED admin 详情：coverUrl=null、playbackSize 仍可读', r.status === 200 && r.data?.data?.coverUrl === null && r.data?.data?.playbackSize === pbBuf.length && r.data?.data?.processError === '模拟失败', brief(r));
    mysql(`UPDATE media SET process_status='READY', process_error=NULL WHERE id=${mVideo.id}`);

    section('6. AdminMediaVO / admin stream=playback / admin download=main');
    r = await api('GET', `/api/admin/media/${mVideo.id}`, { token: adminToken });
    check('admin 详情：coverUrl=/api/admin/media/{id}/cover、playbackSize、stream/download 指向 admin',
      r.status === 200 && r.data?.data?.coverUrl === `/api/admin/media/${mVideo.id}/cover` && r.data?.data?.playbackSize === pbBuf.length
      && r.data?.data?.streamUrl === `/api/admin/media/${mVideo.id}/stream` && r.data?.data?.downloadUrl === `/api/admin/media/${mVideo.id}/download`, brief(r));
    r = await api('GET', `/api/admin/media?keyword=${encodeURIComponent(a.username)}&size=20`, { token: adminToken });
    const admV = (r.data?.data?.items || []).find((m) => m.id === mVideo.id);
    check('admin 列表项含 playbackSize / coverUrl（admin 路径）', admV && admV.playbackSize === pbBuf.length && admV.coverUrl === `/api/admin/media/${mVideo.id}/cover` && !('playbackKey' in admV) && !('coverKey' in admV), JSON.stringify(admV && { ps: admV.playbackSize, cu: admV.coverUrl }));
    r = await api('GET', `/api/admin/media/${mVideo.id}/stream`, { token: adminToken });
    check('admin stream → 200 playback 字节 + no-store', r.status === 200 && r.buf.equals(pbBuf) && cc(r).includes('no-store'), `HTTP ${r.status} len=${r.buf.length} cc=${cc(r)}`);
    r = await api('GET', `/api/admin/media/${mVideo.id}/download`, { token: adminToken });
    check('admin download → 200 main 字节 + no-store', r.status === 200 && r.buf.equals(IMG.vid) && cc(r).includes('no-store'), `HTTP ${r.status} len=${r.buf.length}`);

    section('7. admin 概览 mediaBytes：main + 独立 playback + cover；复用 main 不重复计');
    async function overviewBytes() {
      const o = await api('GET', '/api/admin/overview', { token: adminToken });
      if (o.status !== 200) throw new Error('overview ' + brief(o));
      return o.data.data.mediaBytes;
    }
    const totalBefore = await overviewBytes();
    mysql(`UPDATE media SET cover_key=NULL, cover_size=NULL, cover_mime=NULL, cover_width=NULL, cover_height=NULL WHERE id IN (${mPub.id},${mFri.id},${mPriv.id},${mNoCover.id},${mVideo.id},${mReuse.id})`);
    mysql(`UPDATE media SET playback_key=NULL, playback_size=NULL, playback_width=NULL, playback_height=NULL WHERE id IN (${mVideo.id},${mReuse.id})`);
    const baseOverview = await overviewBytes();
    mysql(`UPDATE media SET cover_key='${covPub.coverKey}', cover_size=${covPub.coverSize}, cover_mime='image/jpeg', cover_width=640, cover_height=360 WHERE id=${mPub.id}`);
    check('安装 1 个封面 → overview.mediaBytes +cover_size', (await overviewBytes()) - baseOverview === covPub.coverSize);
    mysql(`UPDATE media SET cover_key='${covVideo.coverKey}', cover_size=${covVideo.coverSize}, cover_mime='image/jpeg', cover_width=640, cover_height=360, playback_key='${pbKey}', playback_size=${pbBuf.length}, playback_width=1280, playback_height=720 WHERE id=${mVideo.id}`);
    check('安装独立 playback + cover → mediaBytes +playback_size+cover_size', (await overviewBytes()) - baseOverview === covPub.coverSize + pbBuf.length + covVideo.coverSize);
    mysql(`UPDATE media SET cover_key='${covReuse.coverKey}', cover_size=${covReuse.coverSize}, cover_mime='image/jpeg', cover_width=640, cover_height=360, playback_key=storage_key, playback_size=file_size, playback_width=1280, playback_height=720 WHERE id=${mReuse.id}`);
    check('复用 main（playback_key=storage_key）→ mediaBytes 只 +cover_size，不重复计 playback', (await overviewBytes()) - baseOverview === covPub.coverSize + pbBuf.length + covVideo.coverSize + covReuse.coverSize);
    check('overview.mediaBytes 与 SQL 去重公式一致（全表）',
      (await overviewBytes()) === Number(mysqlOne("SELECT CAST(COALESCE(SUM(file_size + CASE WHEN playback_key IS NOT NULL AND playback_key <> storage_key THEN COALESCE(playback_size,0) ELSE 0 END + COALESCE(cover_size,0)),0) AS SIGNED) FROM media")));
    // 复原其它封面（mFri/mPriv 仍被权限测试使用过，恢复 cover 字段便于清理核对）
    mysql(`UPDATE media SET cover_key='${covFri.coverKey}', cover_size=${covFri.coverSize}, cover_mime='image/jpeg', cover_width=640, cover_height=360 WHERE id=${mFri.id}`);
    mysql(`UPDATE media SET cover_key='${covPriv.coverKey}', cover_size=${covPriv.coverSize}, cover_mime='image/jpeg', cover_width=640, cover_height=360 WHERE id=${mPriv.id}`);

    section('8. DELETE 清理：main + 独立 playback + cover；复用 main 不重复删/计');
    const beforeDel = await overviewBytes();
    r = await api('DELETE', `/api/media/${mVideo.id}`, { token: a.token });
    check('owner DELETE 带 playback+cover 的视频 → 200 {id}', r.status === 200 && r.data?.data?.id === mVideo.id, brief(r));
    check('DELETE 后 main/playback/cover 文件全部删除', !existsUpload(sk[mVideo.id]) && !existsUpload(pbKey) && !existsUpload(covVideo.coverKey));
    check('DELETE 后 overview.mediaBytes 减少 file_size+playback_size+cover_size', beforeDel - (await overviewBytes()) === IMG.vid.length + pbBuf.length + covVideo.coverSize, `before=${beforeDel}`);
    const beforeDelReuse = await overviewBytes();
    r = await api('DELETE', `/api/media/${mReuse.id}`, { token: a.token });
    check('owner DELETE 复用 main 的视频 → 200', r.status === 200 && r.data?.data?.id === mReuse.id, brief(r));
    check('复用 main DELETE：main 与 cover 删除（无独立 playback 文件）', !existsUpload(sk[mReuse.id]) && !existsUpload(covReuse.coverKey));
    check('复用 main DELETE：overview.mediaBytes 只减少 file_size+cover_size（playback 未重复计）', beforeDelReuse - (await overviewBytes()) === IMG.vid.length + covReuse.coverSize);
  } catch (err) {
    state.fail += 1;
    state.failures.push(`[unexpected] ${err?.stack || err}`);
    console.error('\n[UNEXPECTED]', err);
  } finally {
    section('9. 清理');
    try {
      const cleaned = cleanupData();
      check('已清理 p4b_ 测试用户/素材/文件', mysqlOne(`SELECT COUNT(*) FROM user WHERE LEFT(username, 4) = '${PREFIX}'`) === '0', `cleaned=${cleaned.length}`);
      if (adminId) {
        const before = [...adminRefreshBefore];
        const where = before.length ? ` AND id NOT IN (${before.join(',')})` : '';
        mysql(`DELETE FROM user_refresh_token WHERE user_id=${adminId}${where}`);
      }
    } catch (e) {
      console.error('清理失败：', e.message);
    }
  }

  section('10. 结果');
  console.log(`通过 ${state.pass} 项，失败 ${state.fail} 项`);
  if (state.failures.length) {
    console.log('失败明细：');
    for (const f of state.failures) console.log('  - ' + f);
    process.exitCode = 1;
  }
}

await main();
