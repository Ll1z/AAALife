import axios, {
  AxiosError,
  type AxiosRequestConfig,
  type InternalAxiosRequestConfig,
} from 'axios'
import type { ApiResponse, AuthResult, ErrorData, FieldErrors } from '@/types/api'

/**
 * 统一 API 错误：包含 HTTP 状态、业务 code、服务端 message、字段错误等。
 * 页面只依赖这里规范化后的错误，不直接解析 AxiosError。
 */
export class ApiError extends Error {
  readonly status: number
  readonly code: number
  readonly data: ErrorData | null
  readonly fieldErrors: FieldErrors
  readonly isNetworkError: boolean
  readonly isTimeout: boolean
  readonly raw: unknown

  constructor(options: {
    message: string
    status?: number
    code?: number
    data?: ErrorData | null
    isNetworkError?: boolean
    isTimeout?: boolean
    raw?: unknown
  }) {
    super(options.message)
    this.name = 'ApiError'
    this.status = options.status ?? 0
    this.code = options.code ?? -1
    this.data = options.data ?? null
    this.fieldErrors = options.data?.fieldErrors ?? {}
    this.isNetworkError = options.isNetworkError ?? false
    this.isTimeout = options.isTimeout ?? false
    this.raw = options.raw
  }
}

export function isApiError(error: unknown): error is ApiError {
  return error instanceof ApiError
}

function fallbackMessageForStatus(status: number): string {
  if (status === 400) return '请求参数有误，请检查后重试'
  if (status === 401) return '请先登录后再继续操作'
  if (status === 403) return '没有权限执行该操作'
  if (status === 404) return '请求的内容不存在或已被删除'
  if (status === 409) return '操作发生冲突，请稍后重试'
  if (status === 413) return '文件大小超过限制'
  if (status === 415) return '文件类型不支持'
  if (status === 429) return '操作太频繁了，请稍后再试'
  if (status >= 500) return '服务器开小差了，请稍后再试'
  return '操作失败，请稍后重试'
}

/** 把任意异常（AxiosError / ApiError / Error）规整为带中文提示的 ApiError */
export function toApiError(error: unknown): ApiError {
  if (error instanceof ApiError) return error

  if (axios.isAxiosError(error)) {
    const axiosError = error as AxiosError<unknown>
    const response = axiosError.response
    if (!response) {
      const isTimeout = axiosError.code === 'ECONNABORTED' || axiosError.code === 'ETIMEDOUT'
      return new ApiError({
        message: isTimeout ? '请求超时了，请稍后再试' : '网络连接似乎不太顺畅，请检查网络后重试',
        status: 0,
        code: -1,
        isNetworkError: true,
        isTimeout,
        raw: error,
      })
    }

    const body = response.data
    let payload: ApiResponse<unknown> | null = null
    if (body && typeof body === 'object' && 'code' in (body as Record<string, unknown>)) {
      payload = body as ApiResponse<unknown>
    }

    let data: ErrorData | null = null
    if (payload && payload.data && typeof payload.data === 'object') {
      data = payload.data as ErrorData
    } else if (body && typeof body === 'object') {
      const record = body as Record<string, unknown>
      if ('fieldErrors' in record || 'retryAfterSeconds' in record) {
        data = record as ErrorData
      }
    }

    const serverMessage = typeof payload?.message === 'string' ? payload.message.trim() : ''
    const message = serverMessage || fallbackMessageForStatus(response.status)

    return new ApiError({
      message,
      status: response.status,
      code: typeof payload?.code === 'number' ? payload.code : -1,
      data,
      raw: error,
    })
  }

  if (error instanceof Error) {
    return new ApiError({ message: error.message || '操作失败，请稍后重试', raw: error })
  }
  return new ApiError({ message: '操作失败，请稍后重试', raw: error })
}

/** 从 ApiError 中读取字段级错误（例如 40001 的 data.fieldErrors） */
export function getFieldErrors(error: unknown): Record<string, string> {
  return toApiError(error).fieldErrors
}

/** 解包统一响应体；HTTP 200 但 code != 0 也按错误处理 */
export function unwrap<T>(payload: ApiResponse<T>): T {
  if (payload && payload.code === 0) return payload.data
  const data =
    payload?.data && typeof payload.data === 'object' ? (payload.data as unknown as ErrorData) : null
  throw new ApiError({
    message: payload?.message?.trim() || '操作失败，请稍后重试',
    status: 200,
    code: payload?.code ?? -1,
    data,
    raw: payload,
  })
}

/* ------------------------------------------------------------------ */
/* 与 auth store 的桥接：避免 http <-> store 循环依赖                    */
/* ------------------------------------------------------------------ */

interface AuthBridge {
  getAccessToken: () => string | null
  /** 单飞刷新：并发 401 共享同一个 refresh 请求（实现位于 auth store） */
  refresh: () => Promise<AuthResult | null>
  /** refresh 失败后通知应用层：公开页面继续游客浏览，受保护操作跳转登录 */
  onSessionExpired: (context: { guestSafe: boolean }) => void
}

let authBridge: AuthBridge | null = null

export function setAuthBridge(bridge: AuthBridge): void {
  authBridge = bridge
}

const ACCESS_TOKEN_PREFIX = 'Bearer '

/**
 * 无需登录态 / 不参与 401 自动刷新的端点。
 * 注意 /auth/password/change 需要登录，不在其中。
 */
const AUTH_FREE_ENDPOINTS = [
  '/auth/login',
  '/auth/register',
  '/auth/refresh',
  '/auth/email-code',
  '/auth/password/reset',
  '/auth/logout',
]

function normalizePath(url?: string): string {
  if (!url) return ''
  const withoutOrigin = url.replace(/^https?:\/\/[^/]+/i, '')
  const [path] = withoutOrigin.split('?')
  return path.replace(/^\/api(?=\/)/, '')
}

function isAuthFree(url?: string): boolean {
  return AUTH_FREE_ENDPOINTS.includes(normalizePath(url))
}

/**
 * 公开 GET 接口：refresh 失败后可以去掉 Authorization 再以游客身份重试一次。
 * 其余请求（PATCH/DELETE/POST、/users/me 等）属于受保护操作，失败后交给应用层跳登录。
 */
function isGuestSafeRequest(config: InternalAxiosRequestConfig): boolean {
  const method = (config.method || 'get').toLowerCase()
  if (method !== 'get') return false
  const path = normalizePath(config.url)
  if (path === '/meta/upload-rules') return true
  if (/^\/media\/\d+$/.test(path)) return true
  if (/^\/users\/[^/]+$/.test(path) && path !== '/users/me') return true
  if (/^\/users\/[^/]+\/media$/.test(path) && !path.startsWith('/users/me/')) return true
  // 第 2 期：好友关系状态是公开主页的附加信息。refresh 失败时按游客降级（不展示好友操作），
  // 避免把正在浏览公开主页的长驻访客直接 401 踢去登录页（security-review L2-04）。
  if (/^\/friends\/status\/\d+$/.test(path)) return true
  return false
}

type RetryableConfig = InternalAxiosRequestConfig & { _authRetried?: boolean }

/** Axios 实例：baseURL /api，同源请求自动携带 HttpOnly Cookie */
export const http = axios.create({
  baseURL: '/api',
  timeout: 20000,
  withCredentials: true,
  headers: { Accept: 'application/json' },
})

http.interceptors.request.use((config) => {
  if (!isAuthFree(config.url)) {
    const token = authBridge?.getAccessToken()
    if (token) {
      config.headers.set('Authorization', `${ACCESS_TOKEN_PREFIX}${token}`)
    }
  }
  return config
})

http.interceptors.response.use(
  (response) => response,
  async (error: AxiosError<ApiResponse<unknown>>) => {
    const original = error.config as RetryableConfig | undefined
    const status = error.response?.status

    // 非 401、认证公开端点、或已经重试过一次：直接抛出，由调用方处理
    if (!original || status !== 401 || isAuthFree(original.url) || original._authRetried) {
      return Promise.reject(error)
    }

    original._authRetried = true
    if (!authBridge) return Promise.reject(error)

    // 单飞刷新（store 内保证并发只发一次 /auth/refresh）
    const result = await authBridge.refresh().catch(() => null)

    if (result?.accessToken) {
      // 刷新成功：换新 accessToken 后重试原请求一次
      original.headers.set('Authorization', `${ACCESS_TOKEN_PREFIX}${result.accessToken}`)
      return http.request(original)
    }

    // 刷新失败：store 已清空内存登录态（refresh 失败时后端也会清除 Cookie）
    const guestSafe = isGuestSafeRequest(original)
    authBridge.onSessionExpired({ guestSafe })

    if (guestSafe) {
      // 公开主页/列表等：去掉 Authorization，以游客身份重试一次（公开接口允许游客）
      original.headers.delete('Authorization')
      return http.request(original)
    }

    return Promise.reject(error)
  },
)

/** 统一请求入口：成功返回解包后的 data；失败抛出 ApiError */
export async function request<T>(config: AxiosRequestConfig): Promise<T> {
  try {
    const response = await http.request<ApiResponse<T>>(config)
    return unwrap<T>(response.data)
  } catch (error) {
    throw toApiError(error)
  }
}
