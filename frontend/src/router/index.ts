import { createRouter, createWebHistory } from 'vue-router'
import type { RouteRecordRaw } from 'vue-router'
import { pinia } from '@/stores'
import { useAuthStore } from '@/stores/auth'
import { resolveSafeRedirect } from './redirect'

declare module 'vue-router' {
  interface RouteMeta {
    /** 浏览器标题（ProfileView 会按用户资料覆盖） */
    title?: string
    /** 是否显示全站玻璃导航与页脚（登录/重置页使用独立的 AuthShell） */
    chrome?: boolean
    /** 需要普通用户登录；游客访问时跳转登录页并携带 redirect 回跳地址（第 2 期 /friends） */
    requiresAuth?: boolean
  }
}

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    name: 'root',
    component: () => import('@/views/RootView.vue'),
    meta: { title: '拾光集', chrome: false },
  },
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/LoginView.vue'),
    meta: { title: '登录 · 注册', chrome: false },
  },
  {
    path: '/reset-password',
    name: 'reset-password',
    component: () => import('@/views/ResetPasswordView.vue'),
    meta: { title: '找回密码', chrome: false },
  },
  {
    path: '/friends',
    name: 'friends',
    component: () => import('@/views/FriendsView.vue'),
    meta: { title: '好友管理', requiresAuth: true },
  },
  {
    path: '/u/:username',
    name: 'profile',
    component: () => import('@/views/ProfileView.vue'),
    meta: { title: '拾光主页' },
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'not-found',
    component: () => import('@/views/NotFoundView.vue'),
    meta: { title: '页面走丢了' },
  },
]

export const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes,
  scrollBehavior(to, from, savedPosition) {
    if (savedPosition) return savedPosition
    if (to.hash) return { el: to.hash, top: 96, behavior: 'smooth' }
    // 仅筛选 / 排序 / 分页等 query 变化时，不强制回到页面顶部
    if (to.path === from.path) return false
    return { top: 0 }
  },
})

router.beforeEach(async (to) => {
  const auth = useAuthStore(pinia)
  // 首次进入任何页面都先等待启动时 refresh 完成，确保 isSelf / 登录态判断准确
  await auth.initialize()
  const me = auth.isAuthenticated && auth.user ? auth.user : null

  // 根路径：已登录进自己主页，否则去登录页
  if (to.name === 'root') {
    return me
      ? { name: 'profile', params: { username: me.username } }
      : { name: 'login' }
  }

  // 已有登录态访问 /login：直接回自己主页（若带安全 redirect 则回目标页）
  if (to.name === 'login' && me) {
    return resolveSafeRedirect(to.query.redirect) ?? { name: 'profile', params: { username: me.username } }
  }

  // 需要登录的页面（/friends）：游客去登录页，登录成功后按 redirect 回跳（含 ?tab=requests 等 query）
  if (to.meta.requiresAuth && !me) {
    return { name: 'login', query: { redirect: to.fullPath } }
  }

  // /u/:username 公开；/reset-password 公开；404 页面公开
  return true
})

router.afterEach((to) => {
  // 主页标题在拿到资料后由 ProfileView 设置（包含昵称）；query 变化时不要重置标题
  if (to.name === 'profile') return
  const title = typeof to.meta.title === 'string' ? to.meta.title : ''
  document.title = title ? `${title} · AAALife 拾光集` : 'AAALife · 拾光集'
})
