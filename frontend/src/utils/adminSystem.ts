import type {
  AdminSystemAlertLevel,
  AdminSystemThresholdsVO,
} from '@/types/admin'

/** 第 4 期 · 服务器资源 / 告警展示格式化（纯函数，无副作用）。 */

export type SystemMeterTone = 'ok' | 'warn' | 'critical'

export function isFiniteNumber(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value)
}

/** 百分比展示：1 位小数 + %，非法值回退 — */
export function formatPercent(value?: number | null, digits = 1): string {
  if (!isFiniteNumber(value)) return '—'
  const clamped = Math.max(0, Math.min(100, value))
  return `${clamped.toFixed(digits)}%`
}

/** 进度条宽度（0–100） */
export function clampPercent(value?: number | null): number {
  if (!isFiniteNumber(value)) return 0
  return Math.max(0, Math.min(100, value))
}

/** 运行时长：3 天 4 小时 12 分钟 / 2 小时 5 分钟 / 42 秒 */
export function formatUptime(seconds?: number | null): string {
  if (!isFiniteNumber(seconds) || seconds < 0) return '—'
  const total = Math.floor(seconds)
  const days = Math.floor(total / 86400)
  const hours = Math.floor((total % 86400) / 3600)
  const minutes = Math.floor((total % 3600) / 60)
  const secs = total % 60
  if (days > 0) return `${days} 天 ${hours} 小时 ${minutes} 分钟`
  if (hours > 0) return `${hours} 小时 ${minutes} 分钟`
  if (minutes > 0) return `${minutes} 分钟 ${secs} 秒`
  return `${secs} 秒`
}

/** 负载：保留 2 位小数，用 / 分隔（1 / 5 / 15 分钟） */
export function formatLoadAverage(loadAverage?: readonly number[] | null): string {
  if (!Array.isArray(loadAverage) || loadAverage.length === 0) return '—'
  return loadAverage
    .slice(0, 3)
    .map((item) => (isFiniteNumber(item) ? item.toFixed(2) : '—'))
    .join(' / ')
}

/** 告警等级 → 中文标签 */
export function alertLevelLabel(level: AdminSystemAlertLevel | string): string {
  if (level === 'CRITICAL') return '严重'
  if (level === 'WARNING') return '警告'
  return String(level || '告警')
}

/** 告警等级 → 样式类（is-critical / is-warning） */
export function alertLevelClass(level: AdminSystemAlertLevel | string): string {
  if (level === 'CRITICAL') return 'is-critical'
  if (level === 'WARNING') return 'is-warning'
  return 'is-warning'
}

/** 依据阈值判断进度条语气：≥ critical → critical；≥ warn → warn；否则 ok */
export function meterTone(
  percent: number | null | undefined,
  warnPercent?: number | null,
  criticalPercent?: number | null,
): SystemMeterTone {
  if (!isFiniteNumber(percent)) return 'ok'
  if (isFiniteNumber(criticalPercent) && percent >= criticalPercent) return 'critical'
  if (isFiniteNumber(warnPercent) && percent >= warnPercent) return 'warn'
  return 'ok'
}

/** 带秒的时间展示：2026-12-22 16:40:00（后端返回 ISO 字符串，按字面时间展示） */
export function formatSystemTime(value?: string | null): string {
  if (!value) return '—'
  const match = /^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2})(?::(\d{2}))?/.exec(value.trim())
  if (!match) return value
  return `${match[1]}-${match[2]}-${match[3]} ${match[4]}:${match[5]}:${match[6] ?? '00'}`
}

/** 阈值对象缺省时的安全访问 */
export function thresholdValue(
  thresholds: AdminSystemThresholdsVO | null | undefined,
  key: keyof AdminSystemThresholdsVO,
): number | null {
  const value = thresholds?.[key]
  return isFiniteNumber(value) ? value : null
}
