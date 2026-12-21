import { createApp } from 'vue'
import ElementPlus, { ElMessage } from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import 'element-plus/dist/index.css'
import '@/styles/tokens.css'
import '@/styles/base.css'
import '@/styles/element.css'
import '@/styles/auth.css'
import '@/styles/dialogs.css'
import App from './App.vue'
import { router } from '@/router'
import { pinia } from '@/stores'
import { useAuthStore } from '@/stores/auth'
import { setAuthBridge } from '@/api/http'

const app = createApp(App)
app.use(pinia)

const auth = useAuthStore(pinia)

let lastExpiredNoticeAt = 0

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

app.use(router)
app.use(ElementPlus, { locale: zhCn })

// 启动即尝试用 HttpOnly refresh_token Cookie 恢复登录态；路由守卫会等待 initialized 后再放行
void auth.initialize()

app.mount('#app')
