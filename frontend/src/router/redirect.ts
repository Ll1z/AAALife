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
