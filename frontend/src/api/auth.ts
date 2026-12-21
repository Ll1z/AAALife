import axios from 'axios'
import type {
  ApiResponse,
  AuthResult,
  ChangePasswordPayload,
  EmailCodePayload,
  EmailCodeResult,
  LoginPayload,
  RegisterPayload,
  ResetPasswordPayload,
} from '@/types/api'
import { ApiError, request, toApiError } from './http'

/**
 * 认证相关接口。除修改密码外均为公开端点：
 * 请求拦截器不会给它们附加 Authorization，401 也不会触发自动刷新（避免递归）。
 */

export function sendEmailCode(payload: EmailCodePayload): Promise<EmailCodeResult> {
  return request<EmailCodeResult>({ url: '/auth/email-code', method: 'POST', data: payload })
}

export function register(payload: RegisterPayload): Promise<AuthResult> {
  return request<AuthResult>({ url: '/auth/register', method: 'POST', data: payload })
}

export function login(payload: LoginPayload): Promise<AuthResult> {
  return request<AuthResult>({ url: '/auth/login', method: 'POST', data: payload })
}

export function resetPassword(payload: ResetPasswordPayload): Promise<null> {
  return request<null>({ url: '/auth/password/reset', method: 'POST', data: payload })
}

/** 需要登录：401 会走单飞 refresh 并重试 */
export function changePassword(payload: ChangePasswordPayload): Promise<null> {
  return request<null>({ url: '/auth/password/change', method: 'POST', data: payload })
}

/** 退出登录：公开端点，允许 Access Token 已过期时调用 */
export function logout(): Promise<null> {
  return request<null>({ url: '/auth/logout', method: 'POST', timeout: 10000 })
}

/**
 * 刷新 Access Token（以及轮换 Refresh Token）。
 * 使用独立的裸 axios，不走全局拦截器：
 *  - 避免 401 → refresh → 401 的递归；
 *  - 应用启动时得以静默恢复登录态；
 *  - 依赖浏览器自动携带的 HttpOnly refresh_token Cookie（Path=/api/auth）。
 * 单飞去重由 auth store 的 refreshSession 负责。
 */
export async function refreshSessionRaw(): Promise<AuthResult> {
  try {
    const response = await axios.post<ApiResponse<AuthResult>>('/api/auth/refresh', undefined, {
      withCredentials: true,
      timeout: 15000,
      headers: { Accept: 'application/json' },
    })
    const body = response.data
    if (!body || body.code !== 0 || !body.data?.accessToken || !body.data?.user) {
      throw new ApiError({
        message: body?.message || '登录态已失效，请重新登录',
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
