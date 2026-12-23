/**
 * 第 1 / 2 期接口契约类型（严格对应 docs/02-接口文档-第1期.md 与 docs/10-第2期-好友体系.md）。
 * 仅声明前端实际使用的字段，避免臆造后端未提供的字段。
 */

export type Visibility = 'PUBLIC' | 'FRIENDS' | 'PRIVATE'
export type MediaType = 'IMAGE' | 'VIDEO'
export type MediaTypeFilter = 'ALL' | MediaType
export type MediaSort = 'NEWEST' | 'OLDEST'
export type EmailCodePurpose = 'REGISTER' | 'RESET_PASSWORD'

/**
 * 第 4 期 · 媒体异步处理状态。
 * 上传后为 PENDING → PROCESSING → READY / FAILED；
 * 非 READY 时 stream / download 对 owner 返回 40930（处理中）或 40931（失败）。
 */
export type MediaProcessStatus = 'PENDING' | 'PROCESSING' | 'READY' | 'FAILED'

/** 统一响应体：成功 code = 0；失败 HTTP 状态码非 200，data 可能为 null */
export interface ApiResponse<T = unknown> {
  code: number
  message: string
  data: T
}

export type FieldErrors = Record<string, string>

export interface ErrorData {
  fieldErrors?: FieldErrors
  retryAfterSeconds?: number
  [key: string]: unknown
}

/** 本人 / 登录结果中的用户信息（不含密码等敏感字段） */
export interface UserPrivateVO {
  id: number
  username: string
  nickname: string
  email: string
  bio: string
  avatarUrl: string | null
  role: string
  createdAt: string
  homepagePath: string
}

/** 他人主页 / 游客可见的用户信息（无邮箱） */
export interface UserPublicVO {
  id: number
  username: string
  nickname: string
  bio: string
  avatarUrl: string | null
  createdAt: string
  homepagePath: string
  isSelf: boolean
  isFriend: boolean
}

export interface MediaOwnerVO {
  id: number
  username: string
  nickname: string
  avatarUrl: string | null
}

export interface MediaVO {
  id: number
  owner: MediaOwnerVO
  title: string
  description: string
  mediaType: MediaType
  originalName: string
  mimeType: string
  fileSize: number
  visibility: Visibility
  createdAt: string
  updatedAt: string
  /**
   * 默认播放流：新视频为 720p 流畅播放版（playback_key），旧视频 / 图片为主文件。
   * 仅预览弹窗的 <img>/<video> 使用，依赖同源 HttpOnly access_token Cookie；
   * 卡片列表不请求 stream（仅用 coverUrl 或静态占位）。
   */
  streamUrl: string
  /** 下载地址（始终主文件 / 高清版；<a> 直接触发，依赖同源 Cookie；权限由后端判定） */
  downloadUrl: string
  /* ---------- 第 4 期 · 异步处理状态（契约 B；旧后端可能缺省，前端统一按 READY 兼容） ---------- */
  processStatus: MediaProcessStatus
  /** 原始文件大小（处理后保留；FAILED 时仍为原大小） */
  originalSize: number | null
  /** 处理后/源素材宽高（视频为转码后主文件） */
  width: number | null
  height: number | null
  durationMs: number | null
  processedAt: string | null
  /* ---------- 第 4b 期 · 流畅播放 / 封面（旧行 / legacy 为 null） ---------- */
  /** 默认播放流字节数；复用主文件时 = fileSize；旧视频 / 图片 / legacy 为 null */
  playbackSize?: number | null
  /** READY 且有封面时的封面图 URL（/api/media/{id}/cover）；旧行 / legacy 为 null */
  coverUrl?: string | null
}

export interface PageResult<T> {
  items: T[]
  page: number
  size: number
  total: number
  totalPages: number
}

export interface AuthResult {
  accessToken: string
  tokenType: string
  expiresIn: number
  user: UserPrivateVO
}

export interface LoginPayload {
  username: string
  password: string
}

export interface RegisterPayload {
  username: string
  nickname: string
  email: string
  password: string
  emailCode: string
}

export interface ResetPasswordPayload {
  email: string
  emailCode: string
  newPassword: string
}

export interface ChangePasswordPayload {
  oldPassword: string
  newPassword: string
}

export interface EmailCodePayload {
  email: string
  purpose: EmailCodePurpose
}

export interface EmailCodeResult {
  expiresInSeconds: number
  cooldownSeconds: number
}

export interface UpdateProfilePayload {
  nickname?: string
  bio?: string
}

export interface UploadRules {
  imageExtensions: string[]
  videoExtensions: string[]
  imageMaxBytes: number
  videoMaxBytes: number
  maxBatchCount: number
  accept: string
}

export interface UpdateMediaPayload {
  title: string
  description: string
  visibility: Visibility
}

export interface ProfileMediaQuery {
  type: MediaTypeFilter
  sort: MediaSort
  page: number
  size: number
}

/* ============================================================
   第 2 期 · 好友体系（docs/10-第2期-好友体系.md §2）
   ============================================================ */

/** 当前登录用户与目标用户的关系状态 */
export type FriendStatus = 'NONE' | 'PENDING_OUTGOING' | 'PENDING_INCOMING' | 'FRIEND'

/** 好友申请状态（列表接口只返回 PENDING；历史状态仅用于类型完整） */
export type FriendApplyStatus = 'PENDING' | 'ACCEPTED' | 'REJECTED' | 'CANCELLED'

/** 好友申请中的用户摘要 */
export interface FriendUserBriefVO {
  id: number
  username: string
  nickname: string
  avatarUrl: string | null
}

/** 好友申请（GET /api/friends/requests 的 incoming / outgoing 项） */
export interface FriendApplyVO {
  id: number
  status: FriendApplyStatus | string
  fromUser: FriendUserBriefVO
  toUser: FriendUserBriefVO
  createdAt: string
  updatedAt: string
}

/** 好友列表项（GET /api/friends） */
export interface FriendVO {
  id: number
  username: string
  nickname: string
  avatarUrl: string | null
  bio: string
  becameFriendsAt: string
}

export interface FriendsResult {
  items: FriendVO[]
  total: number
}

export interface FriendRequestsResult {
  incoming: FriendApplyVO[]
  outgoing: FriendApplyVO[]
}

/** 与某用户的关系状态（GET /api/friends/status/{userId}） */
export interface FriendStatusVO {
  status: FriendStatus
  /** 仅 PENDING_OUTGOING / PENDING_INCOMING 时非空，用于撤销 / 同意 / 拒绝 */
  pendingRequestId: number | null
  /** 仅 FRIEND 时非空 */
  becameFriendsAt: string | null
}

export interface SendFriendRequestPayload {
  toUserId: number
}

/** DELETE /api/friends/{userId} 成功响应 */
export interface RemoveFriendResult {
  friendId: number
}
