import { createRouter, createWebHistory } from 'vue-router'
import type { RouteRecordRaw } from 'vue-router'
import { pinia } from '@/stores'
import { useAuthStore } from '@/stores/auth'
import { useAdminStore } from '@/stores/admin'
import { resolveSafeAdminRedirect, resolveSafeRedirect } from './redirect'
import { setRobotsNoindex } from '@/utils/robots'

declare module 'vue-router' {
  interface RouteMeta {
    /** 浏览器标题（ProfileView 会按用户资料覆盖） */
    title?: string
    /** 是否显示全站玻璃导航与页脚（登录/重置页使用独立的 AuthShell） */
    chrome?: boolean
    /** 需要普通用户登录；游客访问时跳转登录页并携带 redirect 回跳地址（第 2 期 /friends） */
    requiresAuth?: boolean
    /** 第 3 期：管理员后台区域（独立 admin 会话、无 SiteHeader、noindex） */
    adminArea?: boolean
    /** 第 3 期：需要管理员登录（/admin/**，/admin/login 除外） */
    requiresAdmin?: boolean
  }
}

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    name: 'root',
    component: () => import('@/views/RootView.vue'),
    meta: { title: '半亩', chrome: false },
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
    path: '/admin/login',
    name: 'admin-login',
    component: () => import('@/views/admin/AdminLoginView.vue'),
    meta: { title: '管理台登录', chrome: false, adminArea: true },
  },
  {
    path: '/admin',
    component: () => import('@/layouts/AdminLayout.vue'),
    meta: { chrome: false, adminArea: true, requiresAdmin: true },
    children: [
      {
        path: '',
        name: 'admin-overview',
        component: () => import('@/views/admin/AdminOverviewView.vue'),
        meta: { title: '数据总览' },
      },
      {
        path: 'users',
        name: 'admin-users',
        component: () => import('@/views/admin/AdminUsersView.vue'),
        meta: { title: '用户总览' },
      },
      {
        path: 'media',
        name: 'admin-media',
        component: () => import('@/views/admin/AdminMediaView.vue'),
        meta: { title: '全部素材' },
      },
      {
        path: 'friends',
        name: 'admin-friends',
        component: () => import('@/views/admin/AdminFriendsView.vue'),
        meta: { title: '好友管理' },
      },
      {
        path: 'system',
        name: 'admin-system',
        component: () => import('@/views/admin/AdminSystemView.vue'),
        meta: { title: '服务器资源' },
      },
      {
        path: ':pathMatch(.*)*',
        name: 'admin-not-found',
        component: () => import('@/views/admin/AdminNotFoundView.vue'),
        meta: { title: '页面不存在' },
      },
    ],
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
  // 第 3 期：管理后台使用独立 admin store，绝不调用普通用户 auth.initialize()。
  if (to.meta.adminArea) {
    const admin = useAdminStore(pinia)
    await admin.initialize()

    // /admin/login 公开；已登录管理员 → 安全 redirect（仅 /admin 开头）或总览
    if (to.name === 'admin-login') {
      if (admin.isAuthenticated) {
        return resolveSafeAdminRedirect(to.query.redirect) ?? { name: 'admin-overview' }
      }
      return true
    }

    // /admin/**（含管理员 404）：未登录管理员 → 管理台登录并携带 redirect
    if (to.meta.requiresAdmin && !admin.isAuthenticated) {
      return { name: 'admin-login', query: { redirect: to.fullPath } }
    }
    return true
  }

  // 以下为第 1/2 期普通用户前台的原有逻辑，保持不变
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
  // 管理台页面 noindex；离开管理台恢复 index
  const isAdmin = Boolean(to.meta.adminArea)
  setRobotsNoindex(isAdmin)

  // 主页标题在拿到资料后由 ProfileView 设置（包含昵称）；query 变化时不要重置标题
  if (to.name === 'profile') return
  const title = typeof to.meta.title === 'string' ? to.meta.title : ''
  if (isAdmin) {
    document.title = title ? `${title} · 半亩 管理台` : '半亩 管理台'
    return
  }
  document.title = title ? `${title} · 半亩` : '半亩'
})
