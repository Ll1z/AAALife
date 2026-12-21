/**
 * 展示格式化工具。
 * 后端时间统一为 Asia/Shanghai 的 "yyyy-MM-dd HH:mm:ss" 字符串，
 * 这里直接按字符串解析展示，避免浏览器按本地时区二次换算造成偏差。
 */

interface DateParts {
  year: number
  month: number
  day: number
  hour: string
  minute: string
}

function splitDateTime(value?: string | null): DateParts | null {
  if (!value) return null
  const match = /^(\d{4})-(\d{2})-(\d{2})(?:[ T](\d{2}):(\d{2}))?/.exec(value.trim())
  if (!match) return null
  return {
    year: Number(match[1]),
    month: Number(match[2]),
    day: Number(match[3]),
    hour: match[4] ?? '00',
    minute: match[5] ?? '00',
  }
}

/** 2026年12月21日 */
export function formatDateCN(value?: string | null): string {
  const parts = splitDateTime(value)
  if (!parts) return '—'
  return `${parts.year}年${parts.month}月${parts.day}日`
}

/** 2026年12月21日 18:10 */
export function formatDateTimeCN(value?: string | null): string {
  const parts = splitDateTime(value)
  if (!parts) return '—'
  return `${parts.year}年${parts.month}月${parts.day}日 ${parts.hour}:${parts.minute}`
}

/** 2026.12.21 */
export function formatDateDot(value?: string | null): string {
  const parts = splitDateTime(value)
  if (!parts) return '—'
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${parts.year}.${pad(parts.month)}.${pad(parts.day)}`
}

/** 2026.12.21 18:10 */
export function formatDateTimeDot(value?: string | null): string {
  const parts = splitDateTime(value)
  if (!parts) return '—'
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${parts.year}.${pad(parts.month)}.${pad(parts.day)} ${parts.hour}:${parts.minute}`
}

/** 文件大小：B / KB / MB / GB，自动去掉多余的小数 0 */
export function formatFileSize(bytes?: number | null): string {
  if (bytes === null || bytes === undefined || !Number.isFinite(bytes) || bytes < 0) return '—'
  if (bytes < 1024) return `${Math.round(bytes)} B`
  const units = ['KB', 'MB', 'GB', 'TB']
  let value = bytes / 1024
  let unitIndex = 0
  while (value >= 1024 && unitIndex < units.length - 1) {
    value /= 1024
    unitIndex += 1
  }
  const digits = value >= 100 ? 0 : value >= 10 ? 1 : 2
  return `${parseFloat(value.toFixed(digits))} ${units[unitIndex]}`
}

/** 取文件扩展名（小写，不含点）；没有扩展名返回空串 */
export function getExtension(filename: string): string {
  const name = (filename || '').trim()
  const lastDot = name.lastIndexOf('.')
  if (lastDot <= 0 || lastDot === name.length - 1) return ''
  return name.slice(lastDot + 1).toLowerCase()
}

/** 去掉最后一个扩展名（"海边.jpg" -> "海边"） */
export function stripExtension(filename: string): string {
  const name = (filename || '').trim()
  const lastDot = name.lastIndexOf('.')
  if (lastDot <= 0) return name
  return name.slice(0, lastDot)
}

/** 上传时默认标题：原文件名去扩展名，按字符截断至 100 */
export function defaultMediaTitle(filename: string): string {
  const stripped = stripExtension(filename).trim() || filename.trim() || '未命名拾光'
  return Array.from(stripped).slice(0, 100).join('')
}

/** 昵称/头像缺省时取首字符作为文字头像 */
export function getInitials(name?: string | null): string {
  const trimmed = (name || '').trim()
  if (!trimmed) return '拾'
  return Array.from(trimmed).slice(0, 2).join('').toUpperCase()
}

/** 把 URL 或路径转成绝对地址（用于复制主页链接） */
export function toAbsoluteUrl(path: string): string {
  try {
    return new URL(path, window.location.origin).toString()
  } catch {
    return `${window.location.origin}${path.startsWith('/') ? '' : '/'}${path}`
  }
}

/** 按用户名字符生成稳定的配色索引（用于封面/头像占位） */
export function hashString(value: string): number {
  let hash = 0
  for (let i = 0; i < value.length; i += 1) {
    hash = (hash * 31 + value.charCodeAt(i)) >>> 0
  }
  return hash
}
