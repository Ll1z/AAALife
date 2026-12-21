/**
 * 仅允许站内相对路径作为登录后的跳转目标，避免开放重定向（//evil.com、javascript: 等）。
 * 同时排除登录/重置页与根路径，避免守卫循环。
 */
const BLOCKED_PATHS = new Set(['/login', '/reset-password', '/'])

export function resolveSafeRedirect(raw: unknown): string | null {
  const value = Array.isArray(raw) ? raw[0] : raw
  if (typeof value !== 'string') return null

  const candidate = value.trim()
  if (!candidate.startsWith('/') || candidate.startsWith('//') || candidate.includes('\\')) return null
  // 控制字符一律拒绝
  // eslint-disable-next-line no-control-regex
  if (/[\u0000-\u001f\u007f]/.test(candidate)) return null

  const path = candidate.split(/[?#]/)[0] || '/'
  if (BLOCKED_PATHS.has(path)) return null

  return candidate
}

/**
 * 第 3 期：管理员登录后的安全回跳 —— 只接受站内 `/admin` 开头路径。
 * 拒绝外部地址、协议相对地址、反斜杠、控制字符、`/admin/login`（避免循环）以及其他用户前台路径。
 */
export function resolveSafeAdminRedirect(raw: unknown): string | null {
  const value = Array.isArray(raw) ? raw[0] : raw
  if (typeof value !== 'string') return null

  const candidate = value.trim()
  if (!candidate || candidate.length > 2048) return null
  if (!candidate.startsWith('/') || candidate.startsWith('//') || candidate.includes('\\')) return null
  // 控制字符一律拒绝
  // eslint-disable-next-line no-control-regex
  if (/[\u0000-\u001f\u007f]/.test(candidate)) return null

  let parsed: URL
  try {
    parsed = new URL(candidate, 'http://aaalife-admin.local')
  } catch {
    return null
  }
  if (parsed.origin !== 'http://aaalife-admin.local') return null
  const { pathname } = parsed
  // 仅允许 /admin 本身或 /admin/...；排除 /administrator 之类同前缀路径
  if (pathname !== '/admin' && !pathname.startsWith('/admin/')) return null
  if (pathname === '/admin/login' || pathname.startsWith('/admin/login/')) return null
  return `${parsed.pathname}${parsed.search}${parsed.hash}`
}
