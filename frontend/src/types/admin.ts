/**
 * 第 3 期 · 管理员后台接口契约类型（docs/13-第3期-管理员后台.md §2–§3）。
 * 与普通用户类型完全隔离：管理端独立 token / store / API 实例，不复用 UserPrivateVO。
 */
import type { FriendApplyStatus, MediaProcessStatus, MediaType, Visibility } from './api'

/** 当前管理员（AdminProfileVO；rank 始终为 ADMIN） */
export interface AdminProfileVO {
  id: number
  username: string
  nickname: string
  email: string
  avatarUrl: string | null
  role: 'ADMIN'
}

/** 管理员登录 / refresh 成功响应（AdminAuthResult） */
export interface AdminAuthResult {
  accessToken: string
  tokenType: string
  expiresIn: number
  admin: AdminProfileVO
}

export interface AdminLoginPayload {
  username: string
  password: string
}

/** 总览：GET /api/admin/overview */
export interface AdminOverviewVO {
  userTotal: number
  userRegular: number
  adminTotal: number
  newUsers7d: number
  mediaTotal: number
  imageTotal: number
  videoTotal: number
  mediaBytes: number
  publicTotal: number
  friendsTotal: number
  privateTotal: number
  friendPairTotal: number
  friendApplyTotal: number
  friendApplyPending: number
  serverTime: string
}

/** 管理员视角的用户摘要（好友关系 / 好友申请 / 素材所属用户） */
export interface AdminUserBriefVO {
  id: number
  username: string
  nickname: string
  email: string
  avatarUrl: string | null
}

/** 用户总览行：GET /api/admin/users */
export interface AdminUserVO {
  id: number
  username: string
  nickname: string
  email: string
  role: 'USER' | 'ADMIN'
  bio: string
  avatarUrl: string | null
  createdAt: string
  mediaCount: number
  friendCount: number
}

/** 全部素材 / 上传记录：GET /api/admin/media 与 /api/admin/media/{id} */
export interface AdminMediaVO {
  id: number
  owner: AdminUserBriefVO
  title: string
  description: string
  mediaType: MediaType
  originalName: string
  mimeType: string
  fileSize: number
  visibility: Visibility
  createdAt: string
  updatedAt: string
  streamUrl: string
  downloadUrl: string
  /* ---------- 第 4 期 · 异步处理状态（Admin 独有 processError） ---------- */
  processStatus: MediaProcessStatus
  originalSize: number | null
  width: number | null
  height: number | null
  durationMs: number | null
  processedAt: string | null
  /** 失败原因（简短安全文案，≤255）；仅 FAILED 时有值 */
  processError: string | null
  /* ---------- 第 4b 期 · 流畅播放 / 封面（旧行 / legacy 为 null） ---------- */
  /** 默认播放流字节数；复用主文件时 = fileSize；旧视频 / 图片 / legacy 为 null */
  playbackSize?: number | null
  /** READY 且有封面时的封面图 URL（/api/admin/media/{id}/cover）；旧行 / legacy 为 null */
  coverUrl?: string | null
}

/** 好友关系（每个好友对只返回一条，userA.id < userB.id） */
export interface AdminFriendVO {
  id: number
  userA: AdminUserBriefVO
  userB: AdminUserBriefVO
  createdAt: string
}

/** 好友申请记录（含全部历史状态） */
export interface AdminFriendApplyVO {
  id: number
  status: FriendApplyStatus | string
  fromUser: AdminUserBriefVO
  toUser: AdminUserBriefVO
  createdAt: string
  updatedAt: string
}

export type AdminMediaSort = 'NEWEST' | 'OLDEST'

/** 管理端分页查询基础参数（page 默认 1，size 默认 20，keyword ≤100） */
export interface AdminListQuery {
  page?: number
  size?: number
  keyword?: string
}

export interface AdminUserListQuery extends AdminListQuery {}

export interface AdminMediaListQuery extends AdminListQuery {
  userId?: number
  visibility?: Visibility
  type?: MediaType
  sort?: AdminMediaSort
}

export interface AdminFriendListQuery extends AdminListQuery {}

export interface AdminFriendApplyListQuery extends AdminListQuery {
  status?: FriendApplyStatus
}

/** 管理员列表页统一分页大小（与 docs/13 §3 默认值一致） */
export const ADMIN_PAGE_SIZE = 20

/* ============================================================
   第 4 期 · 服务器资源 / 存储与流量告警
   GET /api/admin/system（@AdminApi，只读，Cache-Control: no-store）
   ============================================================ */

export interface AdminSystemServerVO {
  hostname: string
  os: string
  kernel: string
  architecture: string
  cpuModel: string
  cpuCores: number
  /** 1 / 5 / 15 分钟平均负载（契约固定 3 个 double） */
  loadAverage: [number, number, number] | number[]
  uptimeSeconds: number
  javaVersion: string
  appVersion: string
}

export interface AdminSystemMemoryVO {
  totalBytes: number
  usedBytes: number
  availableBytes: number
  usedPercent: number
  swapTotalBytes: number
  swapUsedBytes: number
  swapUsedPercent: number
}

export interface AdminSystemStorageVO {
  totalBytes: number
  usedBytes: number
  freeBytes: number
  usedPercent: number
  uploadsBytes: number
  uploadsFiles: number
}

/**
 * 流量以本地网卡计数估算；流量文件缺失时 available=false，
 * 其余字段可能为 null 或 0，前端必须逐项降级展示。
 */
export interface AdminSystemTrafficVO {
  available: boolean
  usedBytes: number | null
  quotaBytes: number | null
  remainingBytes: number | null
  usedPercent: number | null
  cycleStart: string | null
  cycleEnd: string | null
  measuredAt: string | null
  source: string | null
  note: string | null
}

export interface AdminSystemThresholdsVO {
  storageWarnPercent: number
  storageCriticalPercent: number
  trafficWarnPercent: number
  trafficCriticalPercent: number
}

export type AdminSystemAlertLevel = 'WARNING' | 'CRITICAL' | string

export interface AdminSystemAlertVO {
  key: string
  level: AdminSystemAlertLevel
  title: string
  message: string
  percent: number | null
  thresholdPercent: number | null
  remainingBytes: number | null
}

/** 服务器资源总览：GET /api/admin/system */
export interface AdminSystemVO {
  generatedAt: string
  serverCount: number
  server: AdminSystemServerVO
  memory: AdminSystemMemoryVO
  storage: AdminSystemStorageVO
  traffic: AdminSystemTrafficVO
  thresholds: AdminSystemThresholdsVO
  alerts: AdminSystemAlertVO[]
}
