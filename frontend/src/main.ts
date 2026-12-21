import { createApp } from 'vue'
import ElementPlus, { ElMessage } from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import 'element-plus/dist/index.css'
import '@/styles/tokens.css'
import '@/styles/base.css'
import '@/styles/element.css'
import '@/styles/auth.css'
import '@/styles/dialogs.css'
import '@/styles/admin.css'
import App from './App.vue'
import { router } from '@/router'
import { pinia } from '@/stores'
import { useAuthStore } from '@/stores/auth'
import { useAdminStore } from '@/stores/admin'
import { setAuthBridge } from '@/api/http'
import { setAdminAuthBridge } from '@/api/admin'

const app = createApp(App)
app.use(pinia)

const auth = useAuthStore(pinia)
const admin = useAdminStore(pinia)

let lastExpiredNoticeAt = 0
let lastAdminExpiredNoticeAt = 0

/**
 * 注入 HTTP 层的鉴权桥：
 *  - getAccessToken：请求拦截器读取内存中的 accessToken；
 *  - refresh：单飞 refresh（store 内保证并发只发一次）；
 *  - onSessionExpired：refresh 失败后，公开页面继续游客浏览，受保护操作跳登录并带 redirect。
 */
setAuthBridge({
  getAccessToken: () => auth.accessToken,
  refresh: () => auth.refreshSession(),
  onSessionExpired: ({ guestSafe }) => {
    const now = Date.now()
    if (now - lastExpiredNoticeAt > 1500) {
      lastExpiredNoticeAt = now
      ElMessage.warning(guestSafe ? '登录状态已过期，已切换为游客浏览' : '登录状态已过期，请重新登录')
    }
    if (!guestSafe) {
      const current = router.currentRoute.value
      if (current.name !== 'login' && current.name !== 'reset-password' && current.name !== undefined) {
        void router.replace({ name: 'login', query: { redirect: current.fullPath } })
      }
    }
  },
})

/**
 * 第 3 期：管理后台独立鉴权桥（与上面的用户桥互不混用）。
 *  - 请求头只携带 admin 内存 accessToken；
 *  - 401 单飞 refresh 失败后 admin store 已清 session；这里仅提示并跳 /admin/login（带 redirect）。
 */
setAdminAuthBridge({
  getAccessToken: () => admin.accessToken,
  refresh: () => admin.refreshSession(),
  onSessionExpired: () => {
    const now = Date.now()
    if (now - lastAdminExpiredNoticeAt > 1500) {
      lastAdminExpiredNoticeAt = now
      ElMessage.warning('管理员登录状态已过期，请重新登录')
    }
    const current = router.currentRoute.value
    if (current.meta.adminArea && current.name !== 'admin-login') {
      void router.replace({ name: 'admin-login', query: { redirect: current.fullPath } })
    }
  },
})

app.use(router)
app.use(ElementPlus, { locale: zhCn })

// 普通用户前台：启动即用 refresh_token Cookie 尝试恢复登录态（与第 1/2 期一致）。
// 直接进入 /admin/** 时不触碰普通用户会话：管理台由路由守卫调用独立 adminStore.initialize()。
const isAdminEntry =
  window.location.pathname === '/admin' || window.location.pathname.startsWith('/admin/')
if (!isAdminEntry) void auth.initialize()

app.mount('#app')
