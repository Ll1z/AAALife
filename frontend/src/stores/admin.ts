import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import * as adminApi from '@/api/admin'
import type { AdminAuthResult, AdminLoginPayload, AdminProfileVO } from '@/types/admin'

/**
 * 第 3 期 · 管理员会话（独立于普通用户 auth store）。
 *
 * 安全约定：
 *  - admin accessToken 仅存内存，不写 localStorage / sessionStorage；
 *  - admin refresh token 由服务端写入 HttpOnly Cookie（Path=/api/admin/auth），前端不可读取；
 *  - 初始化只调用 POST /api/admin/auth/refresh（admin_refresh_token Cookie）恢复；
 *  - 并发 refresh 共用同一个 Promise（单飞），失败即清 session 并返回 null；
 *  - 不复用普通用户 auth store / token，普通用户 token 不参与管理台鉴权。
 */
export const useAdminStore = defineStore('admin', () => {
  const accessToken = ref<string | null>(null)
  const admin = ref<AdminProfileVO | null>(null)
  const initialized = ref(false)

  let initPromise: Promise<void> | null = null
  let refreshPromise: Promise<AdminAuthResult | null> | null = null

  const isAuthenticated = computed(() => Boolean(accessToken.value && admin.value))
  const displayName = computed(() => admin.value?.nickname || admin.value?.username || '')

  function applyAuth(result: AdminAuthResult): void {
    accessToken.value = result.accessToken
    admin.value = result.admin
  }

  /** 仅清空内存管理员会话 */
  function clearSession(): void {
    accessToken.value = null
    admin.value = null
  }

  /**
   * 单飞刷新：并发 401 共用同一个 refresh 请求。
   * 任何失败都会清空 admin session 并返回 null（由调用方/路由决定跳转登录）。
   */
  function refreshSession(): Promise<AdminAuthResult | null> {
    if (refreshPromise) return refreshPromise

    const task = (async (): Promise<AdminAuthResult | null> => {
      try {
        const result = await adminApi.adminRefreshRaw()
        applyAuth(result)
        return result
      } catch {
        clearSession()
        return null
      } finally {
        refreshPromise = null
      }
    })()

    refreshPromise = task
    return task
  }

  /**
   * 启动 / 进入 /admin/** 时的初始化：凭 admin_refresh_token Cookie 尝试恢复管理员会话。
   * 幂等；路由守卫内调用，共享同一个 Promise。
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

  /** 管理员登录：写内存 accessToken + admin；之后由调用方安全跳转 */
  async function login(payload: AdminLoginPayload): Promise<AdminProfileVO> {
    const result = await adminApi.adminLogin(payload)
    applyAuth(result)
    initialized.value = true
    return result.admin
  }

  /**
   * 管理员退出：先调用 admin API 撤销 Refresh / 清管理员 Cookie，再清内存会话。
   * 即使网络异常也总会清空本地 session，由页面跳回 /admin/login。
   */
  async function logout(): Promise<boolean> {
    let serverOk = true
    try {
      await adminApi.adminLogout()
    } catch {
      serverOk = false
    } finally {
      clearSession()
      initialized.value = true
    }
    return serverOk
  }

  return {
    accessToken,
    admin,
    initialized,
    isAuthenticated,
    displayName,
    applyAuth,
    clearSession,
    refreshSession,
    initialize,
    login,
    logout,
  }
})
