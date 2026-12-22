import type {
  MediaProcessStatus,
  MediaSort,
  MediaType,
  MediaTypeFilter,
  MediaVO,
  Visibility,
} from '@/types/api'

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

/* ============================================================
   第 4 期 · 媒体异步处理状态辅助函数
   旧后端 / legacy 模式响应可能没有 processStatus：一律按 READY 兼容，旧行为不受影响。
   ============================================================ */

export function normalizeProcessStatus(value: unknown): MediaProcessStatus {
  if (value === 'PENDING' || value === 'PROCESSING' || value === 'FAILED' || value === 'READY') {
    return value
  }
  return 'READY'
}

type ProcessStatusCarrier = Pick<MediaVO, 'processStatus'> | null | undefined

/** 读取素材处理状态（缺省 / 非法值 → READY） */
export function mediaProcessStatus(media: ProcessStatusCarrier): MediaProcessStatus {
  return normalizeProcessStatus(media?.processStatus)
}

export function isMediaReady(media: ProcessStatusCarrier): boolean {
  return mediaProcessStatus(media) === 'READY'
}

/** PENDING / PROCESSING：上传后正在压缩或转码 */
export function isMediaProcessing(media: ProcessStatusCarrier): boolean {
  const status = mediaProcessStatus(media)
  return status === 'PENDING' || status === 'PROCESSING'
}

export function isMediaFailed(media: ProcessStatusCarrier): boolean {
  return mediaProcessStatus(media) === 'FAILED'
}

/** 列表是否需要轮询刷新（存在仍在排队 / 处理中的素材） */
export function hasUnfinishedMedia(items: readonly ProcessStatusCarrier[]): boolean {
  return items.some((item) => isMediaProcessing(item))
}

/** 状态短标签：处理中 / 处理失败 / 已完成 */
export function mediaProcessLabel(status: MediaProcessStatus | string | null | undefined): string {
  if (status === 'PENDING' || status === 'PROCESSING') return '处理中'
  if (status === 'FAILED') return '处理失败'
  return '已完成'
}

/** 40930 / 40931 的友好提示（详情、预览、上传或刷新遇到时使用）；其它错误返回 null */
export function mediaProcessErrorMessage(code: number, message = ''): string | null {
  if (code === 40930) return '素材正在处理中，请稍后再试'
  if (code === 40931) return '素材处理失败，请删除后重新上传'
  // 兼容后端仅返回 409 + 文案（未带业务 code）的情况
  if (code === 409 && message.includes('处理中')) return '素材正在处理中，请稍后再试'
  if (code === 409 && message.includes('处理失败')) return '素材处理失败，请删除后重新上传'
  return null
}

/** 40930 → 'processing'；40931 → 'failed'；其它返回 null */
export function mediaProcessErrorKind(
  code: number,
  message = '',
): 'processing' | 'failed' | null {
  if (code === 40930) return 'processing'
  if (code === 40931) return 'failed'
  if (code === 409 && message.includes('处理中')) return 'processing'
  if (code === 409 && message.includes('处理失败')) return 'failed'
  return null
}
