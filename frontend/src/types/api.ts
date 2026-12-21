/**
 * 第 1 期接口契约类型（严格对应 docs/02-接口文档-第1期.md）。
 * 仅声明前端实际使用的字段，避免臆造后端未提供的字段。
 */

export type Visibility = 'PUBLIC' | 'FRIENDS' | 'PRIVATE'
export type MediaType = 'IMAGE' | 'VIDEO'
export type MediaTypeFilter = 'ALL' | MediaType
export type MediaSort = 'NEWEST' | 'OLDEST'
export type EmailCodePurpose = 'REGISTER' | 'RESET_PASSWORD'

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
  /** 图片/视频预览流（<img>/<video> 直接使用，依赖同源 HttpOnly access_token Cookie） */
  streamUrl: string
  /** 下载地址（<a> 直接触发，依赖同源 Cookie；权限由后端判定） */
  downloadUrl: string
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
