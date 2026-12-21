import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import * as authApi from '@/api/auth'
import type {
  AuthResult,
  ChangePasswordPayload,
  LoginPayload,
  RegisterPayload,
  UserPrivateVO,
} from '@/types/api'

/**
 * 登录态（Pinia）
 *
 * 安全约定：
 *  - accessToken 只存在内存中（不写 localStorage / sessionStorage / Cookie）；
 *  - Refresh Token 由服务端写入 HttpOnly Cookie，前端无法也不应读取；
 *  - 应用启动时 POST /api/auth/refresh 静默恢复登录态，失败则作为游客；
 *  - 并发 401 触发的 refresh 由 refreshSession() 的单飞 Promise 合并，只发一次请求。
 */
export const useAuthStore = defineStore('auth', () => {
  const accessToken = ref<string | null>(null)
  const user = ref<UserPrivateVO | null>(null)
  const initialized = ref(false)

  let initPromise: Promise<void> | null = null
  let refreshPromise: Promise<AuthResult | null> | null = null

  const isAuthenticated = computed(() => Boolean(accessToken.value && user.value))
  const displayName = computed(() => user.value?.nickname || user.value?.username || '')

  function applyAuth(result: AuthResult): void {
    accessToken.value = result.accessToken
    user.value = result.user
  }

  /** 仅清空内存登录态（刷新失败 / 退出 / 改密 / 重置密码后调用） */
  function clearAuth(): void {
    accessToken.value = null
    user.value = null
  }

  /** 用后端返回的最新 UserPrivateVO 更新当前用户（编辑资料 / 更换头像后） */
  function updateUser(next: UserPrivateVO): void {
    user.value = next
  }

  /**
   * 单飞刷新：并发 401 共用同一个 refresh 请求；成功后写回内存 accessToken + user。
   * 任何失败都会清空内存登录态并返回 null（不向调用方抛错，便于游客降级）。
   */
  function refreshSession(): Promise<AuthResult | null> {
    if (refreshPromise) return refreshPromise

    const task = (async (): Promise<AuthResult | null> => {
      try {
        const result = await authApi.refreshSessionRaw()
        applyAuth(result)
        return result
      } catch {
        clearAuth()
        return null
      } finally {
        refreshPromise = null
      }
    })()

    refreshPromise = task
    return task
  }

  /**
   * 应用启动初始化：尝试用 HttpOnly refresh_token Cookie 恢复登录态。
   * 幂等；路由守卫与 main.ts 都会调用，共享同一个 Promise。
   */
  function initialize(): Promise<void> {
    if (initialized.value) return Promise.resolve()
    if (initPromise) return initPromise

    const task = (async () => {
      try {
        await refreshSession()
      } finally {
        initialized.value = true
        initPromise = null
      }
    })()

    initPromise = task
    return task
  }

  async function login(payload: LoginPayload): Promise<UserPrivateVO> {
    const result = await authApi.login(payload)
    applyAuth(result)
    return result.user
  }

  async function register(payload: RegisterPayload): Promise<UserPrivateVO> {
    const result = await authApi.register(payload)
    applyAuth(result)
    return result.user
  }

  /**
   * 退出登录：先请求后端撤销 Refresh Token 并清 Cookie，再清内存状态。
   * 即使网络异常也会清空本地登录态；返回服务端是否成功撤销。
   */
  async function logout(): Promise<boolean> {
    let serverRevoked = true
    try {
      await authApi.logout()
    } catch {
      serverRevoked = false
    } finally {
      clearAuth()
    }
    return serverRevoked
  }

  /** 修改密码：成功后后端撤销全部 Refresh Token 并清 Cookie，前端同步清空登录态 */
  async function changePassword(payload: ChangePasswordPayload): Promise<void> {
    await authApi.changePassword(payload)
    clearAuth()
  }

  return {
    accessToken,
    user,
    initialized,
    isAuthenticated,
    displayName,
    applyAuth,
    clearAuth,
    updateUser,
    refreshSession,
    initialize,
    login,
    register,
    logout,
    changePassword,
  }
})
