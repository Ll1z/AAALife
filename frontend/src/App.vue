<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import type { RouteLocationNormalizedLoaded } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import SiteHeader from '@/components/SiteHeader.vue'
import SiteFooter from '@/components/SiteFooter.vue'
import BootSplash from '@/components/BootSplash.vue'
import ChangePasswordDialog from '@/components/ChangePasswordDialog.vue'

const route = useRoute()
const auth = useAuthStore()

/** 等待启动 refresh 完成并且首个路由解析完成，避免游客/登录态 UI 闪烁 */
const ready = computed(() => auth.initialized && route.name !== undefined)
const showChrome = computed(() => route.meta.chrome !== false)

/** 同一主页内筛选/分页仅变化 query 时不重建页面；切换用户名或其他页面时重建 */
function viewKey(current: RouteLocationNormalizedLoaded): string {
  if (current.name === 'profile') return `profile-${String(current.params.username ?? '')}`
  return String(current.name ?? current.path)
}
</script>

<template>
  <div class="app-shell">
    <div class="ambient" aria-hidden="true">
      <span class="ambient__blob ambient__blob--a"></span>
      <span class="ambient__blob ambient__blob--b"></span>
      <span class="ambient__blob ambient__blob--c"></span>
      <span class="ambient__grain"></span>
    </div>

    <a class="skip-link" href="#main-content">跳到主要内容</a>

    <template v-if="ready">
      <SiteHeader v-if="showChrome" />

      <main id="main-content" class="site-main" tabindex="-1">
        <RouterView v-slot="{ Component, route: current }">
          <Transition name="page" mode="out-in">
            <component :is="Component" :key="viewKey(current)" />
          </Transition>
        </RouterView>
      </main>

      <SiteFooter v-if="showChrome" />
    </template>

    <BootSplash v-else />

    <!-- 修改密码弹窗为全局单例：顶部用户菜单 / 主页入口共用 -->
    <ChangePasswordDialog />
  </div>
</template>

<style scoped>
.skip-link {
  position: fixed;
  top: -60px;
  left: 16px;
  z-index: 5000;
  padding: 10px 16px;
  border-radius: 999px;
  background: var(--ink);
  color: #fff9f0;
  font-size: 13px;
  font-weight: 600;
  box-shadow: var(--shadow-md);
  transition: top 0.2s ease;
}

.skip-link:focus-visible {
  top: 12px;
  outline: 2px solid var(--accent-soft);
  outline-offset: 2px;
}

.site-main {
  outline: none;
}
</style>
