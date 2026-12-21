/**
 * 第 3 期 · 管理员后台接口契约类型（docs/13-第3期-管理员后台.md §2–§3）。
 * 与普通用户类型完全隔离：管理端独立 token / store / API 实例，不复用 UserPrivateVO。
 */
import type { FriendApplyStatus, MediaType, Visibility } from './api'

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
