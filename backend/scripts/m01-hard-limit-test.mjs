// ============================================================================
// M-01 补充回归：容器级硬上限（UPLOAD_HARD_MAX_*）真实生效（可选，需小上限临时实例）
//
// 另起一个临时实例（不要用 8080）：
//   SERVER_PORT=8082 LOG_FILE=logs/m01-hard.log UPLOAD_HARD_MAX_BYTES=4096 UPLOAD_HARD_MAX_REQUEST_BYTES=8192 \
//   java -Djava.io.tmpdir=F:/AAALife-dev/tmp -jar target/aaalife-backend.jar
// 然后： node scripts/m01-hard-limit-test.mjs --base-url http://127.0.0.1:8082 --log-file logs/m01-hard.log
//
// 验证：
// - 业务上限（upload-rules 仍报 imageMaxBytes=50MiB）与容器硬上限相互独立；
// - 文件 3000B/4096B（≤硬上限）→ 200；4097B/5000B（>硬上限、但远小于业务 50MiB）→ 容器解析期 41300；
// - 文件 3000B + 6000 字符 title（multipart 总长 > max-request-size）→ 容器 41300（而非业务 40001）；
// - 匿名 6000B 上传仍在解析前 401（resolve-lazily 优先于硬上限）；
// - 测试后清理 sec_m01_* 用户/媒体/验证码/文件。
// ============================================================================
import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const backendDir = path.resolve(here, '..');
const repoDir = path.resolve(backendDir, '..');
function argv(name, fallback) { const i = process.argv.indexOf('--' + name); return i >= 0 && process.argv[i + 1] ? process.argv[i + 1] : fallback; }
const BASE = argv('base-url', 'http://127.0.0.1:8082').replace(/\/+$/, '');
const LOG_FILE = path.resolve(argv('log-file', path.join(backendDir, 'logs', 'm01-hard.log')));
const MYSQL = process.env.SMOKE_MYSQL || 'D:\\MySQL\\mysql-8.0.30-winx64\\mysql-8.0.30-winx64\\bin\\mysql.exe';
const env = Object.fromEntries(fs.readFileSync(path.join(repoDir, '.env'), 'utf8').split(/\r?\n/)
  .map((l) => l.trim()).filter((l) => l && !l.startsWith('#') && l.includes('='))
  .map((l) => [l.slice(0, l.indexOf('=')).trim(), l.slice(l.indexOf('=') + 1).trim()]));
const dbMatch = (env.DB_URL || '').match(/^jdbc:mysql:\/\/([^:/?]+):(\d+)\/([^?]+)/);
const DB = { host: dbMatch[1], port: dbMatch[2], database: dbMatch[3], user: env.DB_USERNAME, password: env.DB_PASSWORD };
const UPLOAD_DIR = path.resolve(backendDir, env.UPLOAD_DIR || './uploads');
const EMAIL = 'sec_m01_hard@example.test';
const USERNAME = 'sec_m01_hard';
const PASSWORD = 'Sec@HardPass1';

const state = { pass: 0, fail: 0, failures: [] };
function check(name, cond, detail = '') {
  if (cond) { state.pass += 1; console.log(`  [PASS] ${name}`); }
  else { state.fail += 1; state.failures.push(name + (detail ? ' :: ' + detail : '')); console.log(`  [FAIL] ${name}${detail ? ' :: ' + detail : ''}`); }
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const brief = (r) => `HTTP ${r.status} ${String(r.text || '').slice(0, 200).replace(/\s+/g, ' ')}`;
function mysql(sql) {
  return execFileSync(MYSQL, [`--host=${DB.host}`, `--port=${DB.port}`, `--user=${DB.user}`, `--password=${DB.password}`, '--default-character-set=utf8mb4', `--database=${DB.database}`, '--batch', '--raw', '--skip-column-names', '--connect-timeout=5', '-e', sql], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
}
function cleanup() {
  let ids = [];
  try { ids = mysql("SELECT id FROM user WHERE LEFT(username,8)='sec_m01_'").split(/\r?\n/).filter(Boolean).map(Number); } catch { /* ignore */ }
  for (const id of ids) {
    const dir = path.resolve(UPLOAD_DIR, String(id));
    if (dir.startsWith(UPLOAD_DIR + path.sep)) fs.rmSync(dir, { recursive: true, force: true });
  }
  mysql(`DELETE m FROM media m JOIN user u ON m.user_id=u.id WHERE LEFT(u.username,8)='sec_m01_';
    DELETE FROM friend_relation WHERE user_id IN (SELECT id FROM user WHERE LEFT(username,8)='sec_m01_') OR friend_id IN (SELECT id FROM user WHERE LEFT(username,8)='sec_m01_');
    DELETE FROM user_refresh_token WHERE user_id IN (SELECT id FROM user WHERE LEFT(username,8)='sec_m01_');
    DELETE FROM email_verification_code WHERE LEFT(email,8)='sec_m01_';
    DELETE FROM user WHERE LEFT(username,8)='sec_m01_';`);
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
async function api(method, pathname, opts = {}) {
  const headers = { ...(opts.headers || {}) };
  if (opts.token) headers.Authorization = `Bearer ${opts.token}`;
  let body;
  if (opts.json !== undefined) { headers['Content-Type'] = 'application/json'; body = JSON.stringify(opts.json); }
  else if (opts.form !== undefined) body = opts.form;
  const res = await fetch(BASE + pathname, { method, headers, body });
  const text = await res.text();
  let data = null;
  if ((res.headers.get('content-type') || '').includes('json') && text) { try { data = JSON.parse(text); } catch { /* ignore */ } }
  return { status: res.status, data, text, cookie: (res.headers.getSetCookie() || []).join('; ') };
}
function png(size) {
  const sig = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
  return Buffer.concat([sig, Buffer.alloc(size - sig.length, 0x44)]);
}
function formFor(buf, filename, extra = {}) {
  const f = new FormData();
  f.append('file', new Blob([buf], { type: 'image/png' }), filename);
  f.append('visibility', 'PUBLIC');
  for (const [k, v] of Object.entries(extra)) f.append(k, v);
  return f;
}

async function main() {
  console.log('=== M-01 容器硬上限补充回归 ===');
  const rules = await api('GET', '/api/meta/upload-rules');
  check('业务 upload-rules 仍报 imageMaxBytes=50MiB（业务上限独立于硬上限）', rules.status === 200 && rules.data?.data?.imageMaxBytes === 52428800, brief(rules));
  cleanup();
  const before = readLog().length;
  let r = await api('POST', '/api/auth/email-code', { json: { email: EMAIL, purpose: 'REGISTER' } });
  check('测试用户发码 200', r.status === 200, brief(r));
  const code = await waitForCode(EMAIL, 'REGISTER', before);
  check('日志取到验证码', /^\d{6}$/.test(code || ''), String(code));
  r = await api('POST', '/api/auth/register', { json: { username: USERNAME, nickname: '硬上限用户', email: EMAIL, password: PASSWORD, emailCode: code } });
  check('测试用户注册 200', r.status === 200, brief(r));
  const token = r.data?.data?.accessToken;
  const userId = r.data?.data?.user?.id;

  // 匿名 6000B（>硬上限 4096）仍应先 401（resolve-lazily 先鉴权）；不应因超硬上限而先 413
  r = await api('POST', '/api/media', { form: formFor(png(6000), 'anon6000.png') });
  check('匿名 6000B（>硬上限 4096）→ 401 / 40100（鉴权先于 multipart 解析/硬上限）', r.status === 401 && r.data?.code === 40100, brief(r));

  r = await api('POST', '/api/media', { token, form: formFor(png(3000), 'ok3000.png') });
  check('已登录 3000B 图片（≤硬上限 4096）→ 200', r.status === 200 && r.data?.data?.fileSize === 3000, brief(r));
  const id3000 = r.data?.data?.id;
  r = await api('POST', '/api/media', { token, form: formFor(png(4096), 'ok4096.png') });
  check('已登录 4096B 图片（=硬上限）→ 200', r.status === 200 && r.data?.data?.fileSize === 4096, brief(r));
  const id4096 = r.data?.data?.id;
  r = await api('POST', '/api/media', { token, form: formFor(png(4097), 'big4097.png') });
  check('已登录 4097B 图片（硬上限+1，但远小于业务 50MiB）→ 容器硬上限 413 / 41300', r.status === 413 && r.data?.code === 41300, brief(r));
  check('硬上限 413 响应不泄露堆栈/磁盘路径', !/Exception|at com\.|at org\.|F:/.test(r.text), r.text.slice(0, 160));
  r = await api('POST', '/api/media', { token, form: formFor(png(5000), 'big5000.png') });
  check('已登录 5000B 图片（>硬上限）→ 413 / 41300', r.status === 413 && r.data?.code === 41300, brief(r));
  // max-request-size：3000B 文件 + 6000 字符 title，multipart 总长 > 8192 → 应在解析期 41300（而非业务 40001 title）
  r = await api('POST', '/api/media', { token, form: formFor(png(3000), 'reqlimit.png', { title: 't'.repeat(6000) }) });
  check('multipart 总长超过 UPLOAD_HARD_MAX_REQUEST_BYTES=8192 → 容器 413 / 41300（先于业务 title 校验）', r.status === 413 && r.data?.code === 41300, brief(r));
  check('超限请求未入库（DB 仅 2 条：3000B 与 4096B）', mysql(`SELECT COUNT(*) FROM media WHERE user_id=${userId}`) === '2');
  const files = fs.readdirSync(path.join(UPLOAD_DIR, String(userId))).filter((n) => fs.statSync(path.join(UPLOAD_DIR, String(userId), n)).isFile());
  check('仅 2 个允许文件落盘（超限请求未留下文件）', files.length === 2, files.join(','));

  for (const id of [id3000, id4096]) {
    r = await api('DELETE', `/api/media/${id}`, { token });
    check(`清理已上传素材 #${id} → 200`, r.status === 200, brief(r));
  }
  const ids = cleanup();
  check('sec_m01_* 测试用户/媒体/验证码/上传目录全部清理', mysql("SELECT COUNT(*) FROM user WHERE LEFT(username,8)='sec_m01_'") === '0' && ids.every((id) => !fs.existsSync(path.join(UPLOAD_DIR, String(id)))));
  console.log(`\nPASS=${state.pass} FAIL=${state.fail}`);
  if (state.fail > 0) state.failures.forEach((f) => console.log(' - ' + f));
  return state.fail === 0;
}

let exitCode = 1;
try { exitCode = (await main()) ? 0 : 1; } catch (err) { console.error('硬上限回归异常：', err?.stack || err); try { cleanup(); } catch { /* ignore */ } exitCode = 1; }
process.exit(exitCode);
