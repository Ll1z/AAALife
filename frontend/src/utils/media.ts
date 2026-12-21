import type { MediaSort, MediaType, MediaTypeFilter, Visibility } from '@/types/api'

export interface VisibilityOption {
  value: Visibility
  label: string
  /** 短标签（用于卡片上的小徽标/菜单） */
  shortLabel: string
  description: string
  /** 上传列表中更精简的说明 */
  hint: string
  tone: 'public' | 'friends' | 'private'
}

/** 三档可见范围：严格对应后端枚举 PUBLIC / FRIENDS / PRIVATE */
export const VISIBILITY_OPTIONS: readonly VisibilityOption[] = [
  {
    value: 'PUBLIC',
    label: '公开',
    shortLabel: '公开',
    description: '所有人可见，游客也能浏览与下载',
    hint: '所有人可见',
    tone: 'public',
  },
  {
    value: 'FRIENDS',
    label: '仅好友',
    shortLabel: '仅好友',
    description: '只有你和好友可以看见',
    hint: '仅好友可见',
    tone: 'friends',
  },
  {
    value: 'PRIVATE',
    label: '仅自己',
    shortLabel: '仅自己',
    description: '只属于你一个人的私藏',
    hint: '仅自己可见',
    tone: 'private',
  },
]

export function visibilityMeta(value: Visibility | '' | null | undefined): VisibilityOption | null {
  if (!value) return null
  return VISIBILITY_OPTIONS.find((option) => option.value === value) ?? null
}

export function visibilityLabel(value: Visibility | '' | null | undefined): string {
  return visibilityMeta(value)?.label ?? (value ? String(value) : '未选择')
}

export function isVisibility(value: unknown): value is Visibility {
  return value === 'PUBLIC' || value === 'FRIENDS' || value === 'PRIVATE'
}

export const MEDIA_TYPE_LABEL: Record<MediaType, string> = {
  IMAGE: '照片',
  VIDEO: '视频',
}

export const MEDIA_FILTER_OPTIONS: ReadonlyArray<{ value: MediaTypeFilter; label: string }> = [
  { value: 'ALL', label: '全部' },
  { value: 'IMAGE', label: '图片' },
  { value: 'VIDEO', label: '视频' },
]

export const MEDIA_SORT_OPTIONS: ReadonlyArray<{ value: MediaSort; label: string }> = [
  { value: 'NEWEST', label: '最新上传' },
  { value: 'OLDEST', label: '最早上传' },
]

/** 主页素材列表每页数量（契约默认 12） */
export const PROFILE_PAGE_SIZE = 12

export function parseTypeQuery(raw: unknown): MediaTypeFilter {
  return raw === 'IMAGE' || raw === 'VIDEO' ? raw : 'ALL'
}

export function parseSortQuery(raw: unknown): MediaSort {
  return raw === 'OLDEST' ? 'OLDEST' : 'NEWEST'
}

export function parsePageQuery(raw: unknown): number {
  const value = Array.isArray(raw) ? raw[0] : raw
  const parsed = Number.parseInt(String(value ?? ''), 10)
  if (!Number.isFinite(parsed) || parsed < 1) return 1
  return Math.min(parsed, 9999)
}

export function mediaTypeFromExtension(
  extension: string,
  imageExtensions: readonly string[],
  videoExtensions: readonly string[],
): MediaType | null {
  const ext = extension.toLowerCase()
  if (imageExtensions.includes(ext)) return 'IMAGE'
  if (videoExtensions.includes(ext)) return 'VIDEO'
  return null
}
