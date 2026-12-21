// ============================================================================
// SMTP 失败路径冒烟（可选）：需另起一个“SMTP 指向不可达地址”的实例，例如：
//   SERVER_PORT=8083 LOG_FILE=logs/smtp-test.log SMTP_ENABLED=true MAIL_HOST=127.0.0.1 MAIL_PORT=1 \
//   MAIL_SSL=false MAIL_FROM=no-reply@aaalife.local java -jar target/aaalife-backend.jar
// 然后： node scripts/smtp-failure-test.mjs --base-url http://127.0.0.1:8083 --log-file logs/smtp-test.log
//
// 验证：SMTP 发送失败 → HTTP 500 / code 50000（不暴露堆栈/主机），验证码记录已作废（used_at 非空），
//       且失败路径不把验证码打印到日志。
// ============================================================================
import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const backendDir = path.resolve(here, '..');
const repoDir = path.resolve(backendDir, '..');
const argv = (name, fallback) => { const i = process.argv.indexOf('--' + name); return i >= 0 && process.argv[i + 1] ? process.argv[i + 1] : fallback; };
const BASE = argv('base-url', 'http://127.0.0.1:8083').replace(/\/+$/, '');
const LOG_FILE = path.resolve(argv('log-file', path.join(backendDir, 'logs', 'smtp-test.log')));
const MYSQL = process.env.SMOKE_MYSQL || 'D:\\MySQL\\mysql-8.0.30-winx64\\mysql-8.0.30-winx64\\bin\\mysql.exe';
const env = Object.fromEntries(fs.readFileSync(path.join(repoDir, '.env'), 'utf8').split(/\r?\n/)
  .map((l) => l.trim()).filter((l) => l && !l.startsWith('#') && l.includes('='))
  .map((l) => [l.slice(0, l.indexOf('=')).trim(), l.slice(l.indexOf('=') + 1).trim()]));
const m = env.DB_URL.match(/^jdbc:mysql:\/\/([^:/?]+):(\d+)\/([^?]+)/);
const EMAIL = 'smtp_fail@example.test';
let pass = 0; let fail = 0; const failures = [];
function check(name, cond, detail = '') { if (cond) { pass += 1; console.log(`  [PASS] ${name}`); } else { fail += 1; failures.push(name + (detail ? ' :: ' + detail : '')); console.log(`  [FAIL] ${name}${detail ? ' :: ' + detail : ''}`); } }
function mysql(sql) {
  return execFileSync(MYSQL, [`--host=${m[1]}`, `--port=${m[2]}`, `--user=${env.DB_USERNAME}`, `--password=${env.DB_PASSWORD}`, '--default-character-set=utf8mb4', `--database=${m[3]}`, '--batch', '--raw', '--skip-column-names', '--connect-timeout=5', '-e', sql], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
}
const readLog = () => { try { return fs.readFileSync(LOG_FILE, 'utf8'); } catch { return ''; } };
const cleanup = () => { try { mysql(`DELETE FROM email_verification_code WHERE email='${EMAIL}'`); } catch { /* ignore */ } };

cleanup();
const before = readLog().length;
let res;
let text;
try {
  res = await fetch(BASE + '/api/auth/email-code', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ email: EMAIL, purpose: 'REGISTER' }) });
  text = await res.text();
} catch (err) {
  console.log('请求异常：', err?.message || err);
  process.exit(1);
}
let body = null;
try { body = JSON.parse(text); } catch { /* ignore */ }
check('SMTP 发送失败 → HTTP 500 / code 50000 / 统一错误体', res.status === 500 && body?.code === 50000 && body?.data === null && typeof body?.message === 'string', `HTTP ${res.status} ${text.slice(0, 200)}`);
check('500 响应不泄露堆栈/异常类/主机/路径', !/Exception|MailSend|127\.0\.0\.1|smtp|F:|at com\.|at org\./i.test(text), text.slice(0, 200));
check('500 响应不包含验证码', !/\b\d{6}\b/.test(JSON.stringify(body?.data ?? null)) && !text.includes('[AAALIFE_EMAIL_CODE]'));
const row = mysql(`SELECT CONCAT(attempts, ':', IF(used_at IS NULL,'unused','used')) FROM email_verification_code WHERE email='${EMAIL}' AND purpose='REGISTER' ORDER BY id DESC LIMIT 1`);
check('发送失败后验证码记录已作废（used_at 非空）', row.endsWith(':used'), row || '(no row)');
const appended = readLog().slice(before);
check('失败路径不把验证码打印到日志（无 AAALIFE_EMAIL_CODE 行）', !appended.includes('[AAALIFE_EMAIL_CODE]'));
check('后端日志记录了邮件发送失败', appended.includes('验证码邮件发送失败'), appended.slice(-200));
cleanup();
check('测试验证码记录已清理', mysql(`SELECT COUNT(*) FROM email_verification_code WHERE email='${EMAIL}'`) === '0');
console.log(`\nPASS=${pass} FAIL=${fail}`);
if (fail > 0) failures.forEach((f) => console.log(' - ' + f));
process.exit(fail === 0 ? 0 : 1);
