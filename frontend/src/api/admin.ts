import axios, { AxiosError, type AxiosRequestConfig, type InternalAxiosRequestConfig } from 'axios'
import type { ApiResponse, PageResult } from '@/types/api'
import type {
  AdminAuthResult,
  AdminFriendApplyListQuery,
  AdminFriendApplyVO,
  AdminFriendListQuery,
  AdminFriendVO,
  AdminListQuery,
  AdminLoginPayload,
  AdminMediaListQuery,
  AdminMediaVO,
  AdminOverviewVO,
  AdminProfileVO,
  AdminSystemVO,
  AdminUserListQuery,
  AdminUserVO,
} from '@/types/admin'
import { ApiError, toApiError, unwrap } from './http'

/**
 * 第 3 期 · 管理后台独立 HTTP 层。
 *
 * 与用户前台 `api/http.ts` 完全隔离：
 *  - 独立 axios 实例 `adminHttp`，只注入 admin access token（内存），绝不读取普通用户 auth store；
 *  - 401 只触发管理员单飞 refresh（POST /api/admin/auth/refresh），成功后重试一次；
 *  - refresh 失败由 bridge 通知 main.ts 清态并跳转 /admin/login；
 *  - /admin/auth/login|refresh|logout 是认证公开端点：不附带旧 Bearer、不触发自动刷新/循环。
 */

const ADMIN_AUTH_FREE_ENDPOINTS = ['/admin/auth/login', '/admin/auth/refresh', '/admin/auth/logout']

function normalizePath(url?: string): string {
  if (!url) return ''
  const withoutOrigin = url.replace(/^https?:\/\/[^/]+/i, '')
  const [path] = withoutOrigin.split('?')
  return path.replace(/^\/api(?=\/)/, '')
}

function isAdminAuthFree(url?: string): boolean {
  return ADMIN_AUTH_FREE_ENDPOINTS.includes(normalizePath(url))
}

export interface AdminAuthBridge {
  getAccessToken: () => string | null
  /** 管理员单飞 refresh（实现位于 admin store） */
  refresh: () => Promise<AdminAuthResult | null>
  /** refresh 失败：admin store 已清 session，由 main.ts 负责提示并跳转管理台登录 */
  onSessionExpired: () => void
}

let adminAuthBridge: AdminAuthBridge | null = null

export function setAdminAuthBridge(bridge: AdminAuthBridge): void {
  adminAuthBridge = bridge
}

type RetryableAdminConfig = InternalAxiosRequestConfig & { _adminAuthRetried?: boolean }

export const adminHttp = axios.create({
  baseURL: '/api',
  timeout: 20000,
  withCredentials: true,
  headers: { Accept: 'application/json' },
})

adminHttp.interceptors.request.use((config) => {
  if (!isAdminAuthFree(config.url)) {
    const token = adminAuthBridge?.getAccessToken()
    if (token) config.headers.set('Authorization', `Bearer ${token}`)
  }
  return config
})

adminHttp.interceptors.response.use(
  (response) => response,
  async (error: AxiosError<ApiResponse<unknown>>) => {
    const original = error.config as RetryableAdminConfig | undefined
    const status = error.response?.status

    // 非 401、认证公开端点（登录/刷新/退出）、或已重试过一次：直接抛出，避免循环
    if (
      !original ||
      status !== 401 ||
      isAdminAuthFree(original.url) ||
      original._adminAuthRetried
    ) {
      return Promise.reject(error)
    }

    original._adminAuthRetried = true
    if (!adminAuthBridge) return Promise.reject(error)

    // 并发 401 共享 store 内的单飞 refresh Promise
    const result = await adminAuthBridge.refresh().catch(() => null)
    if (result?.accessToken) {
      original.headers.set('Authorization', `Bearer ${result.accessToken}`)
      return adminHttp.request(original)
    }

    // refresh 失败：store 已清空 admin session；通知应用层跳管理员登录
    adminAuthBridge.onSessionExpired()
    return Promise.reject(error)
  },
)

/** 统一管理端请求入口：成功解包 data；失败抛 ApiError（保留服务端 message / fieldErrors / retryAfterSeconds） */
export async function adminRequest<T>(config: AxiosRequestConfig): Promise<T> {
  try {
    const response = await adminHttp.request<ApiResponse<T>>(config)
    return unwrap<T>(response.data)
  } catch (error) {
    throw toApiError(error)
  }
}

/**
 * 管理员 refresh 裸请求：使用独立 axios，不走 adminHttp 拦截器，避免 401 → refresh → 401 递归。
 * 依赖浏览器自动携带的 HttpOnly `admin_refresh_token` Cookie（Path=/api/admin/auth）。
 * 单飞去重由 admin store 的 refreshSession 负责。
 */
export async function adminRefreshRaw(): Promise<AdminAuthResult> {
  try {
    const response = await axios.post<ApiResponse<AdminAuthResult>>(
      '/api/admin/auth/refresh',
      undefined,
      {
        withCredentials: true,
        timeout: 15000,
        headers: { Accept: 'application/json' },
      },
    )
    const body = response.data
    if (!body || body.code !== 0 || !body.data?.accessToken || !body.data?.admin) {
      throw new ApiError({
        message: body?.message?.trim() || '管理员登录态已失效，请重新登录',
        status: 401,
        code: typeof body?.code === 'number' ? body.code : 40103,
        data: null,
        raw: body,
      })
    }
    return body.data
  } catch (error) {
    throw toApiError(error)
  }
}

/** 组装非空查询参数：空串 / undefined 不发送，避免后端把空串当非法枚举 */
function cleanParams(params: Record<string, string | number | undefined>): Record<string, string | number> {
  const result: Record<string, string | number> = {}
  for (const [key, value] of Object.entries(params)) {
    if (value === undefined || value === null || value === '') continue
    result[key] = value
  }
  return result
}

/* ------------------------------ 管理员认证 ------------------------------ */

/** 管理员登录（公开端点；不附旧 Bearer；40120 / 42920 原样抛出） */
export function adminLogin(payload: AdminLoginPayload): Promise<AdminAuthResult> {
  return adminRequest<AdminAuthResult>({
    url: '/admin/auth/login',
    method: 'POST',
    data: payload,
    timeout: 15000,
  })
}

/** 管理员退出（公开、幂等；清 Cookie + 撤销管理员 Refresh + 递增 token_version） */
export function adminLogout(): Promise<null> {
  return adminRequest<null>({ url: '/admin/auth/logout', method: 'POST', timeout: 10000 })
}

/** 当前管理员信息（@AdminApi） */
export function adminMe(): Promise<AdminProfileVO> {
  return adminRequest<AdminProfileVO>({ url: '/admin/me', method: 'GET' })
}

/* ------------------------------ 只读数据接口 ------------------------------ */

export function adminOverview(): Promise<AdminOverviewVO> {
  return adminRequest<AdminOverviewVO>({ url: '/admin/overview', method: 'GET' })
}

/** 第 4 期：服务器资源 / 存储与流量告警（@AdminApi，只读，no-store） */
export function adminSystem(): Promise<AdminSystemVO> {
  return adminRequest<AdminSystemVO>({
    url: '/admin/system',
    method: 'GET',
    timeout: 15000,
    headers: { 'Cache-Control': 'no-cache' },
  })
}

export function adminUsers(params: AdminUserListQuery = {}): Promise<PageResult<AdminUserVO>> {
  const query = cleanParams({
    page: params.page,
    size: params.size,
    keyword: params.keyword?.trim() || undefined,
  })
  return adminRequest<PageResult<AdminUserVO>>({ url: '/admin/users', method: 'GET', params: query })
}

export function adminMedia(params: AdminMediaListQuery = {}): Promise<PageResult<AdminMediaVO>> {
  const query = cleanParams({
    page: params.page,
    size: params.size,
    keyword: params.keyword?.trim() || undefined,
    userId: params.userId,
    visibility: params.visibility,
    type: params.type,
    sort: params.sort,
  })
  return adminRequest<PageResult<AdminMediaVO>>({ url: '/admin/media', method: 'GET', params: query })
}

export function adminMediaDetail(id: number): Promise<AdminMediaVO> {
  return adminRequest<AdminMediaVO>({ url: `/admin/media/${id}`, method: 'GET' })
}

export function adminFriends(params: AdminFriendListQuery = {}): Promise<PageResult<AdminFriendVO>> {
  const query = cleanParams({
    page: params.page,
    size: params.size,
    keyword: params.keyword?.trim() || undefined,
  })
  return adminRequest<PageResult<AdminFriendVO>>({ url: '/admin/friends', method: 'GET', params: query })
}

export function adminFriendApplies(
  params: AdminFriendApplyListQuery = {},
): Promise<PageResult<AdminFriendApplyVO>> {
  const query = cleanParams({
    page: params.page,
    size: params.size,
    keyword: params.keyword?.trim() || undefined,
    status: params.status,
  })
  return adminRequest<PageResult<AdminFriendApplyVO>>({
    url: '/admin/friend-applies',
    method: 'GET',
    params: query,
  })
}

/** 供页面复用的通用分页参数类型别名（不参与运行） */
export type { AdminListQuery }
