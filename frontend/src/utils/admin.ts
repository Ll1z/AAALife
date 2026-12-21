import type { FriendApplyStatus, MediaType, Visibility } from '@/types/api'
import type { AdminMediaSort } from '@/types/admin'

/** 管理端展示用标签/样式映射（只读审计台）。 */

export const ADMIN_VISIBILITY_LABEL: Record<Visibility, string> = {
  PUBLIC: '公开',
  FRIENDS: '仅好友',
  PRIVATE: '私密',
}

export const ADMIN_VISIBILITY_CLASS: Record<Visibility, string> = {
  PUBLIC: 'is-public',
  FRIENDS: 'is-friends',
  PRIVATE: 'is-private',
}

export const ADMIN_MEDIA_TYPE_LABEL: Record<MediaType, string> = {
  IMAGE: '图片',
  VIDEO: '视频',
}

export const ADMIN_ROLE_LABEL: Record<'USER' | 'ADMIN', string> = {
  USER: '普通用户',
  ADMIN: '管理员',
}

export const ADMIN_APPLY_STATUS_LABEL: Record<FriendApplyStatus, string> = {
  PENDING: '待处理',
  ACCEPTED: '已同意',
  REJECTED: '已拒绝',
  CANCELLED: '已撤销',
}

export const ADMIN_APPLY_STATUS_CLASS: Record<FriendApplyStatus, string> = {
  PENDING: 'is-pending',
  ACCEPTED: 'is-accepted',
  REJECTED: 'is-rejected',
  CANCELLED: 'is-cancelled',
}

export const ADMIN_APPLY_STATUS_OPTIONS: Array<{ value: '' | FriendApplyStatus; label: string }> = [
  { value: '', label: '全部状态' },
  { value: 'PENDING', label: '待处理' },
  { value: 'ACCEPTED', label: '已同意' },
  { value: 'REJECTED', label: '已拒绝' },
  { value: 'CANCELLED', label: '已撤销' },
]

export function adminVisibilityClass(value: string): string {
  return ADMIN_VISIBILITY_CLASS[value as Visibility] ?? ''
}

export function adminVisibilityLabel(value: string): string {
  return ADMIN_VISIBILITY_LABEL[value as Visibility] ?? value
}

export function adminMediaTypeLabel(value: string): string {
  return ADMIN_MEDIA_TYPE_LABEL[value as MediaType] ?? value
}

export function adminApplyStatusLabel(value: string): string {
  return ADMIN_APPLY_STATUS_LABEL[value as FriendApplyStatus] ?? value
}

export function adminApplyStatusClass(value: string): string {
  return ADMIN_APPLY_STATUS_CLASS[value as FriendApplyStatus] ?? 'is-cancelled'
}

export function adminRoleLabel(role: string): string {
  return role === 'ADMIN' ? ADMIN_ROLE_LABEL.ADMIN : ADMIN_ROLE_LABEL.USER
}

/** 大数字加千分位（如 1,234）；非数字按 0 */
export function formatAdminNumber(value: number | null | undefined): string {
  if (typeof value !== 'number' || !Number.isFinite(value)) return '0'
  return new Intl.NumberFormat('zh-CN').format(value)
}

export function isAdminVisibility(value: unknown): value is Visibility {
  return value === 'PUBLIC' || value === 'FRIENDS' || value === 'PRIVATE'
}

export function isAdminMediaType(value: unknown): value is MediaType {
  return value === 'IMAGE' || value === 'VIDEO'
}

export function isAdminApplyStatus(value: unknown): value is FriendApplyStatus {
  return value === 'PENDING' || value === 'ACCEPTED' || value === 'REJECTED' || value === 'CANCELLED'
}

export function isAdminMediaSort(value: unknown): value is AdminMediaSort {
  return value === 'NEWEST' || value === 'OLDEST'
}

/** 从路由 query 读取正整数页码；非法时回退 1 */
export function parseAdminPage(value: unknown): number {
  const raw = Array.isArray(value) ? value[0] : value
  const num = Number(raw)
  return Number.isInteger(num) && num >= 1 ? num : 1
}

/** 从路由 query 读取正整数 id；非法/缺省返回 undefined */
export function parseAdminPositiveId(value: unknown): number | undefined {
  if (value === undefined || value === null || value === '') return undefined
  const raw = Array.isArray(value) ? value[0] : value
  const num = Number(raw)
  return Number.isInteger(num) && num >= 1 ? num : undefined
}

/** 从路由 query 读取搜索关键词（最长 100，与后端限制一致；trim） */
export function parseAdminKeyword(value: unknown): string {
  const raw = Array.isArray(value) ? value[0] : value
  if (typeof raw !== 'string') return ''
  return raw.trim().slice(0, 100)
}
