import { onBeforeUnmount, onMounted, readonly, ref } from 'vue'
import { adminSystem } from '@/api/admin'
import { toApiError } from '@/api/http'
import type { AdminSystemVO } from '@/types/admin'

/**
 * 第 4 期 · 管理台服务器资源共享状态 + 引用计数轮询。
 *
 * AdminLayout（全局告警条）与 /admin/system 页面共用同一份数据与同一个轮询定时器：
 *  - 每 30 秒刷新一次；页面不可见时跳过；重新可见时立刻补一次；
 *  - 任一时刻只有一个在途请求（单飞）；管理台卸载（= 订阅者归零）后停止定时器并清空状态；
 *  - 失败时保留上一次成功数据（全局告警条静默失败），仅记录 error 供系统页展示重试；
 *  - 401 由 admin HTTP 拦截器统一处理（单飞 refresh 或跳登录），这里不覆盖错误文案。
 */

export const ADMIN_SYSTEM_POLL_MS = 30000

const data = ref<AdminSystemVO | null>(null)
const loading = ref(false)
const error = ref('')
/** 最近一次成功刷新的本地时间戳（用于「最近更新」提示） */
const lastSuccessAt = ref<number | null>(null)

let inflight: Promise<void> | null = null
let sequence = 0
const subscribers = new Set<symbol>()
let timer: number | null = null
let visibilityBound = false

function isVisible(): boolean {
  return typeof document === 'undefined' || document.visibilityState !== 'hidden'
}

function stopTimer(): void {
  if (timer !== null) {
    window.clearInterval(timer)
    timer = null
  }
}

function startTimer(): void {
  if (typeof window === 'undefined' || timer !== null || subscribers.size === 0) return
  timer = window.setInterval(() => {
    // 页面不可见时跳过本轮，避免后台无意义请求；重新可见时由 visibilitychange 立即补拉
    if (isVisible()) void refreshSystem()
  }, ADMIN_SYSTEM_POLL_MS)
}

function onVisibilityChange(): void {
  if (subscribers.size === 0) return
  if (isVisible()) void refreshSystem()
}

function bindVisibility(): void {
  if (visibilityBound || typeof document === 'undefined') return
  document.addEventListener('visibilitychange', onVisibilityChange)
  visibilityBound = true
}

function unbindVisibility(): void {
  if (!visibilityBound || typeof document === 'undefined') return
  document.removeEventListener('visibilitychange', onVisibilityChange)
  visibilityBound = false
}

/** 拉取 /api/admin/system：并发请求合并为一次；成功写共享状态，失败保留旧数据并记录 error */
function refreshSystem(): Promise<void> {
  if (inflight) return inflight
  const seq = ++sequence
  loading.value = true
  error.value = ''

  const task = (async () => {
    try {
      const result = await adminSystem()
      if (seq !== sequence) return
      data.value = result
      lastSuccessAt.value = Date.now()
      error.value = ''
    } catch (err) {
      if (seq !== sequence) return
      const apiError = toApiError(err)
      // 401 已由 admin 拦截器统一处理（refresh 成功则已重试；失败则跳登录），不额外展示错误
      error.value =
        apiError.status === 401 ? '' : apiError.message || '服务器资源加载失败，请稍后重试'
    } finally {
      if (seq === sequence) {
        loading.value = false
        inflight = null
      }
    }
  })()

  inflight = task
  return task
}

/** 订阅者归零时清空共享状态，避免管理员切换后短暂显示上一位管理员的告警 */
function reset(): void {
  sequence += 1
  inflight = null
  data.value = null
  loading.value = false
  error.value = ''
  lastSuccessAt.value = null
}

export interface UseAdminSystemOptions {
  /** 挂载后是否立即拉取（默认 true；多个组件同时订阅时只会发一次请求） */
  immediate?: boolean
}

export function useAdminSystem(options: UseAdminSystemOptions = {}) {
  const token = Symbol('admin-system-subscriber')
  let released = false

  function release(): void {
    if (released) return
    released = true
    subscribers.delete(token)
    if (subscribers.size === 0) {
      stopTimer()
      unbindVisibility()
      reset()
    }
  }

  onMounted(() => {
    if (released) return
    subscribers.add(token)
    bindVisibility()
    startTimer()
    if (options.immediate !== false) void refreshSystem()
  })

  onBeforeUnmount(() => {
    release()
  })

  return {
    data: readonly(data),
    loading: readonly(loading),
    error: readonly(error),
    lastSuccessAt: readonly(lastSuccessAt),
    refresh: refreshSystem,
    stop: release,
  }
}
