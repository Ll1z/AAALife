<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  Back,
  Connection,
  DataBoard,
  Lock,
  Picture,
  SwitchButton,
  User,
} from '@element-plus/icons-vue'
import type { Component } from 'vue'
import { useAdminStore } from '@/stores/admin'
import UserAvatar from '@/components/UserAvatar.vue'

/**
 * 第 3 期 · 管理员后台独立布局（深墨 / 暖金 / 纸感）。
 * 不复用用户前台 SiteHeader / SiteFooter，也不渲染任何用户前台功能。
 */
const route = useRoute()
const router = useRouter()
const admin = useAdminStore()

interface NavItem {
  name: string
  label: string
  caption: string
  icon: Component
}

const navItems: NavItem[] = [
  { name: 'admin-overview', label: '总览', caption: '总览', icon: DataBoard },
  { name: 'admin-users', label: '用户', caption: '用户总览', icon: User },
  { name: 'admin-media', label: '素材', caption: '全部素材', icon: Picture },
  { name: 'admin-friends', label: '好友', caption: '好友管理', icon: Connection },
]

const pageTitles: Record<string, string> = {
  'admin-overview': '总览',
  'admin-users': '用户总览',
  'admin-media': '全部素材',
  'admin-friends': '好友管理',
  'admin-not-found': '页面不存在',
}

const currentTitle = computed(() => pageTitles[String(route.name ?? '')] ?? '管理台')
const loggingOut = ref(false)

function isActive(name: string): boolean {
  return route.name === name
}

/** 管理员退出：调用 admin API 撤销 Cookie/Refresh → 清内存 session → 回管理台登录页 */
async function handleLogout(): Promise<void> {
  if (loggingOut.value) return
  loggingOut.value = true
  try {
    const serverOk = await admin.logout()
    if (serverOk) ElMessage.success('已退出管理台')
    else ElMessage.warning('已退出管理台（服务端会话清理失败，请稍后刷新确认）')
  } finally {
    loggingOut.value = false
    await router.replace({ name: 'admin-login' }).catch(() => undefined)
  }
}
</script>

<template>
  <div class="admin-shell">
    <a class="admin-skip" href="#admin-main">跳到管理台主要内容</a>

    <aside class="admin-sidebar" aria-label="管理台侧栏">
      <RouterLink :to="{ name: 'admin-overview' }" class="admin-brand" aria-label="AAALife 管理台首页">
        <span class="admin-brand__seal" aria-hidden="true">拾</span>
        <span class="admin-brand__text">
          <span class="admin-brand__name">AAALife</span>
          <span class="admin-brand__sub">管理台 · OPS CONSOLE</span>
        </span>
      </RouterLink>

      <nav class="admin-nav" aria-label="管理台导航">
        <p class="admin-nav__caption">NAVIGATION · 导航</p>
        <RouterLink
          v-for="item in navItems"
          :key="item.name"
          :to="{ name: item.name }"
          class="admin-nav__link"
          :class="{ 'is-active': isActive(item.name) }"
          :aria-current="isActive(item.name) ? 'page' : undefined"
        >
          <el-icon><component :is="item.icon" /></el-icon>
          <span>{{ item.label }}</span>
          <span class="admin-nav__dot" aria-hidden="true"></span>
        </RouterLink>
      </nav>

      <div class="admin-sidebar__foot">
        <p class="admin-readonly-note">
          <el-icon><Lock /></el-icon>
          <span>只读审计台 · 不具备修改 / 删除操作</span>
        </p>

        <div class="admin-account">
          <span class="admin-account__avatar">
            <UserAvatar
              :src="admin.admin?.avatarUrl"
              :name="admin.displayName || '管理员'"
              :size="38"
              decorative
            />
          </span>
          <span class="admin-account__text">
            <span class="admin-account__name">{{ admin.displayName || '管理员' }}</span>
            <span class="admin-account__handle">@{{ admin.admin?.username || 'admin' }}</span>
          </span>
          <span class="admin-chip is-admin admin-account__role">ADMIN</span>
        </div>

        <div class="admin-account__actions">
          <button
            type="button"
            class="admin-btn admin-btn--sm admin-logout-btn"
            :disabled="loggingOut"
            @click="handleLogout"
          >
            <el-icon><SwitchButton /></el-icon>
            {{ loggingOut ? '退出中…' : '退出登录' }}
          </button>
          <RouterLink :to="{ name: 'root' }" class="admin-btn admin-btn--sm admin-back-user">
            <el-icon><Back /></el-icon>
            返回用户版
          </RouterLink>
        </div>
      </div>
    </aside>

    <div class="admin-main-wrap">
      <header class="admin-topbar">
        <nav class="admin-breadcrumb" aria-label="面包屑">
          <RouterLink :to="{ name: 'admin-overview' }" class="admin-breadcrumb__root">
            AAALife 管理台
          </RouterLink>
          <span class="admin-breadcrumb__sep" aria-hidden="true">/</span>
          <span class="admin-breadcrumb__current" aria-current="page">{{ currentTitle }}</span>
        </nav>

        <span class="admin-topbar__readonly" title="只读审计台：不提供修改或删除操作">
          <el-icon><Lock /></el-icon>
          <span>只读审计台</span>
        </span>
      </header>

      <main id="admin-main" class="admin-main" tabindex="-1">
        <RouterView v-slot="{ Component: PageComponent, route: childRoute }">
          <Transition name="admin-page" mode="out-in">
            <component :is="PageComponent" :key="String(childRoute.name ?? childRoute.path)" />
          </Transition>
        </RouterView>
      </main>

      <footer class="admin-main-footer">
        <span>AAALife 管理台 · 只读审计视图 · 第 3 期</span>
        <span>仅限管理员 · 不具备修改 / 删除用户、素材或好友关系的权限</span>
      </footer>
    </div>
  </div>
</template>

<style scoped>
.admin-shell {
  position: relative;
  display: flex;
  align-items: stretch;
  min-height: 100vh;
  min-height: 100dvh;
  background:
    radial-gradient(900px 560px at 86% -10%, rgba(216, 173, 106, 0.14), transparent 62%),
    radial-gradient(720px 520px at -6% 96%, rgba(110, 72, 43, 0.22), transparent 70%),
    linear-gradient(155deg, #17130f 0%, #110e0c 52%, #0d0b09 100%);
}

.admin-shell::before {
  content: '';
  position: fixed;
  inset: 0;
  z-index: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgba(216, 173, 106, 0.028) 1px, transparent 1px),
    linear-gradient(90deg, rgba(216, 173, 106, 0.028) 1px, transparent 1px);
  background-size: 56px 56px;
  mask-image: linear-gradient(180deg, rgba(0, 0, 0, 0.7), transparent 78%);
  -webkit-mask-image: linear-gradient(180deg, rgba(0, 0, 0, 0.7), transparent 78%);
}

/* ---------------- 侧栏 ---------------- */

.admin-sidebar {
  position: sticky;
  top: 0;
  z-index: 20;
  flex: none;
  width: 252px;
  height: 100vh;
  height: 100dvh;
  display: flex;
  flex-direction: column;
  gap: 22px;
  padding: 26px 18px 18px;
  background: rgba(16, 13, 11, 0.84);
  border-right: 1px solid var(--adm-border);
  backdrop-filter: blur(18px);
  -webkit-backdrop-filter: blur(18px);
  overflow-y: auto;
}

.admin-brand {
  display: flex;
  align-items: center;
  gap: 11px;
  padding: 2px 6px;
  border-radius: 14px;
  outline: none;
}

.admin-brand:focus-visible {
  outline: 2px solid var(--adm-gold);
  outline-offset: 4px;
}

.admin-brand__seal {
  flex: none;
  display: grid;
  place-items: center;
  width: 42px;
  height: 42px;
  border-radius: 13px;
  border: 1px solid rgba(216, 173, 106, 0.55);
  background: linear-gradient(145deg, rgba(216, 173, 106, 0.24), rgba(216, 173, 106, 0.04));
  color: var(--adm-gold-strong);
  font-family: var(--font-cn-display);
  font-size: 23px;
  font-weight: 700;
  box-shadow:
    0 0 0 5px rgba(216, 173, 106, 0.05),
    0 16px 30px -20px rgba(0, 0, 0, 0.9);
}

.admin-brand__text {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.admin-brand__name {
  font-family: var(--font-display);
  font-size: 19px;
  font-weight: 700;
  letter-spacing: 0.015em;
  color: var(--adm-text);
  line-height: 1.2;
}

.admin-brand__sub {
  font-family: var(--font-mono);
  font-size: 8.5px;
  font-weight: 600;
  letter-spacing: 0.14em;
  color: var(--adm-gold);
  white-space: nowrap;
}

.admin-nav {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.admin-nav__caption {
  padding: 0 10px 6px;
  font-family: var(--font-mono);
  font-size: 8.5px;
  font-weight: 600;
  letter-spacing: 0.18em;
  color: var(--adm-muted-light);
}

.admin-nav__link {
  position: relative;
  display: flex;
  align-items: center;
  gap: 10px;
  height: 44px;
  padding: 0 13px;
  border-radius: 12px;
  border: 1px solid transparent;
  color: var(--adm-text-soft);
  font-size: 13px;
  font-weight: 600;
  letter-spacing: 0.03em;
  outline: none;
  transition:
    background-color 0.22s ease,
    border-color 0.22s ease,
    color 0.22s ease;
}

.admin-nav__link .el-icon {
  font-size: 16px;
  color: var(--adm-muted);
  transition: color 0.22s ease;
}

.admin-nav__link:hover:not(.is-active) {
  background: rgba(255, 255, 255, 0.035);
  color: var(--adm-text);
}

.admin-nav__link:hover:not(.is-active) .el-icon {
  color: var(--adm-gold);
}

.admin-nav__link:focus-visible {
  outline: 2px solid var(--adm-gold);
  outline-offset: 2px;
}

.admin-nav__link.is-active {
  background: linear-gradient(90deg, rgba(216, 173, 106, 0.2), rgba(216, 173, 106, 0.045));
  border-color: rgba(216, 173, 106, 0.28);
  color: var(--adm-gold-soft);
  box-shadow: inset 2px 0 0 var(--adm-gold);
}

.admin-nav__link.is-active .el-icon {
  color: var(--adm-gold-strong);
}

.admin-nav__dot {
  margin-left: auto;
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--adm-gold);
  opacity: 0;
  transition: opacity 0.2s ease;
}

.admin-nav__link.is-active .admin-nav__dot {
  opacity: 1;
}

/* ---------------- 侧栏底部：只读标识 / 管理员 / 退出 ---------------- */

.admin-sidebar__foot {
  margin-top: auto;
  display: flex;
  flex-direction: column;
  gap: 11px;
  min-width: 0;
}

.admin-readonly-note {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 9px 10px;
  border-radius: 10px;
  border: 1px dashed var(--adm-border-strong);
  background: rgba(216, 173, 106, 0.045);
  color: var(--adm-muted);
  font-size: 10px;
  line-height: 1.55;
  letter-spacing: 0.015em;
}

.admin-readonly-note .el-icon {
  flex: none;
  font-size: 12px;
  color: var(--adm-gold);
}

.admin-account {
  display: flex;
  align-items: center;
  gap: 9px;
  min-width: 0;
  padding-top: 12px;
  border-top: 1px solid var(--adm-border-soft);
}

.admin-account__avatar {
  flex: none;
  display: inline-flex;
  border-radius: 50%;
  box-shadow:
    0 0 0 2px rgba(16, 13, 11, 0.95),
    0 0 0 3px rgba(216, 173, 106, 0.34);
}

.admin-account__text {
  display: flex;
  flex-direction: column;
  gap: 0;
  min-width: 0;
  flex: 1;
}

.admin-account__name {
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--adm-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.admin-account__handle {
  font-family: var(--font-mono);
  font-size: 9.5px;
  line-height: 1.5;
  color: var(--adm-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.admin-account__role {
  height: 19px;
  padding: 0 6px;
  font-size: 8.5px;
  letter-spacing: 0.08em;
}

.admin-account__actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.admin-account__actions .admin-btn {
  flex: 1 1 auto;
  min-width: 0;
  padding: 0 8px;
  font-size: 11px;
}

.admin-back-user {
  color: var(--adm-muted);
}

/* ---------------- 主区域 ---------------- */

.admin-main-wrap {
  position: relative;
  z-index: 1;
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.admin-topbar {
  position: sticky;
  top: 0;
  z-index: 10;
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 14px;
  padding: 15px 30px;
  background: rgba(15, 12, 10, 0.68);
  border-bottom: 1px solid var(--adm-border-soft);
  backdrop-filter: blur(16px);
  -webkit-backdrop-filter: blur(16px);
}

.admin-breadcrumb {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
  min-width: 0;
  font-size: 11.5px;
  letter-spacing: 0.02em;
  color: var(--adm-muted);
}

.admin-breadcrumb__root {
  color: var(--adm-muted);
  transition: color 0.2s ease;
}

.admin-breadcrumb__root:hover {
  color: var(--adm-gold-strong);
}

.admin-breadcrumb__sep {
  color: var(--adm-muted-light);
}

.admin-breadcrumb__current {
  color: var(--adm-text);
  font-weight: 600;
}

.admin-topbar__readonly {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 9px;
  border-radius: 999px;
  border: 1px solid var(--adm-border);
  background: rgba(216, 173, 106, 0.055);
  color: var(--adm-muted);
  font-size: 10px;
  letter-spacing: 0.04em;
  white-space: nowrap;
}

.admin-topbar__readonly .el-icon {
  font-size: 11px;
  color: var(--adm-gold);
}

.admin-main {
  flex: 1;
  width: 100%;
  max-width: 1400px;
  margin: 0 auto;
  padding: 26px 30px 10px;
  outline: none;
}

.admin-main-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 4px 14px;
  padding: 12px 30px 22px;
  border-top: 1px solid var(--adm-border-soft);
  color: var(--adm-muted-light);
  font-family: var(--font-mono);
  font-size: 9px;
  letter-spacing: 0.04em;
  line-height: 1.7;
}

/* ---------------- 响应式：≤960 侧栏收为顶部导航 ---------------- */

@media (max-width: 960px) {
  .admin-shell {
    display: block;
  }

  .admin-sidebar {
    position: static;
    width: auto;
    height: auto;
    flex-direction: row;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px 12px;
    padding: 11px 14px 0;
    border-right: 0;
    border-bottom: 1px solid var(--adm-border);
    background: rgba(16, 13, 11, 0.94);
    overflow: visible;
  }

  .admin-brand {
    padding: 0;
    gap: 8px;
  }

  .admin-brand__seal {
    width: 34px;
    height: 34px;
    border-radius: 10px;
    font-size: 19px;
  }

  .admin-brand__name {
    font-size: 16px;
  }

  .admin-brand__sub {
    font-size: 7.5px;
    letter-spacing: 0.1em;
  }

  .admin-nav {
    order: 3;
    flex: 1 1 100%;
    flex-direction: row;
    gap: 3px;
    overflow-x: auto;
    padding: 4px 0 8px;
    margin: 0 -2px;
    scrollbar-width: none;
    -webkit-overflow-scrolling: touch;
  }

  .admin-nav::-webkit-scrollbar {
    display: none;
  }

  .admin-nav__caption {
    display: none;
  }

  .admin-nav__link {
    flex: none;
    height: 36px;
    padding: 0 12px;
    gap: 6px;
    border-radius: 10px;
    font-size: 12px;
  }

  .admin-nav__link .el-icon {
    font-size: 14px;
  }

  .admin-nav__dot {
    display: none;
  }

  .admin-nav__link.is-active {
    box-shadow: none;
  }

  .admin-sidebar__foot {
    order: 2;
    margin: 0 0 0 auto;
    flex-direction: row;
    flex-wrap: wrap;
    align-items: center;
    gap: 6px;
  }

  .admin-readonly-note {
    display: none;
  }

  .admin-account {
    padding-top: 0;
    border-top: 0;
    gap: 7px;
  }

  .admin-account__avatar :deep(.user-avatar) {
    width: 28px !important;
    height: 28px !important;
    font-size: 11px !important;
  }

  .admin-account__role {
    display: none;
  }

  .admin-account__actions {
    gap: 4px;
  }

  .admin-account__actions .admin-btn {
    flex: none;
    height: 30px;
    padding: 0 8px;
    font-size: 10.5px;
  }

  .admin-account__text {
    max-width: 92px;
  }

  .admin-account__name {
    font-size: 11.5px;
  }

  .admin-account__handle {
    display: none;
  }

  .admin-topbar {
    position: static;
    padding: 10px 16px 9px;
    background: transparent;
    backdrop-filter: none;
  }

  .admin-main {
    padding: 16px 16px 8px;
  }

  .admin-main-footer {
    padding: 10px 16px 20px;
    font-size: 8.5px;
  }
}

@media (max-width: 560px) {
  .admin-account__text {
    display: none;
  }

  .admin-account__actions .admin-btn {
    padding: 0 7px;
    gap: 3px;
  }

  .admin-main-footer > span:last-child {
    display: none;
  }

  .admin-topbar__readonly {
    height: 24px;
    font-size: 9.5px;
    padding: 0 8px;
  }
}
</style>
