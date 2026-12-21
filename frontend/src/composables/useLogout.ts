import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useAuthStore } from '@/stores/auth'

/**
 * 退出登录：调用 POST /api/auth/logout，清空内存登录态。
 * 若当前正停留在某个用户主页，则保留在当前公开主页（由 ProfileView 监听登录态变化后
 * 自动以游客视角重载资料与素材）；其他页面则回到首页（守卫会送到登录页）。
 */
export function useLogout() {
  const auth = useAuthStore()
  const router = useRouter()
  const route = useRoute()
  const loggingOut = ref(false)

  async function logout(): Promise<void> {
    if (loggingOut.value) return
    loggingOut.value = true
    try {
      const revoked = await auth.logout()
      if (revoked) {
        ElMessage.success('已退出登录，期待下次再见')
      } else {
        ElMessage.warning('已清除本地登录态，但网络异常，服务器会话可能尚未撤销')
      }
      if (route.name !== 'profile') {
        await router.replace('/')
      }
      // 正在 /u/:username：保持当前地址不变，页面自动切换到游客视角
    } finally {
      loggingOut.value = false
    }
  }

  return { logout, loggingOut }
}
