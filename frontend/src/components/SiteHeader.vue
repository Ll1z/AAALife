<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ArrowDown, Key, SwitchButton, User, UserFilled } from '@element-plus/icons-vue'
import { useAuthStore } from '@/stores/auth'
import { useLogout } from '@/composables/useLogout'
import { openPasswordDialog } from '@/composables/usePasswordDialog'
import BrandMark from './BrandMark.vue'
import UserAvatar from './UserAvatar.vue'

const auth = useAuthStore()
const router = useRouter()
const { logout, loggingOut } = useLogout()

const scrolled = ref(false)

function handleScroll(): void {
  scrolled.value = window.scrollY > 8
}

onMounted(() => {
  window.addEventListener('scroll', handleScroll, { passive: true })
  handleScroll()
})

onBeforeUnmount(() => {
  window.removeEventListener('scroll', handleScroll)
})

function goMyProfile(): void {
  if (!auth.user) return
  void router.push({ name: 'profile', params: { username: auth.user.username } })
}

function onCommand(command: string | number | object): void {
  if (command === 'profile') {
    goMyProfile()
  } else if (command === 'friends') {
    void router.push({ name: 'friends' })
  } else if (command === 'password') {
    openPasswordDialog()
  } else if (command === 'logout') {
    void logout()
  }
}
</script>

<template>
  <div class="site-header-wrap" :class="{ 'is-scrolled': scrolled }">
    <div class="container">
      <header class="site-header">
        <RouterLink to="/" class="brand" aria-label="AAALife 拾光集 · 返回首页">
          <BrandMark :size="38" />
          <span class="brand__text">
            <span class="brand__name">AAALife</span>
            <span class="brand__tag">拾光集</span>
          </span>
        </RouterLink>

        <p class="header-motto" aria-hidden="true">
          <span class="header-motto__line"></span>
          把日常，收进一册温柔里
        </p>

        <nav class="header-actions" aria-label="账户与导航">
          <template v-if="auth.isAuthenticated && auth.user">
            <RouterLink
              :to="{ name: 'profile', params: { username: auth.user.username } }"
              class="header-me"
            >
              我的主页
            </RouterLink>

            <!-- 第 2 期：好友导航（桌面与移动端均保留入口；用户菜单中另有「好友管理」） -->
            <RouterLink :to="{ name: 'friends' }" class="header-friends">
              <el-icon><UserFilled /></el-icon>
              好友
            </RouterLink>

            <el-dropdown
              trigger="click"
              placement="bottom-end"
              popper-class="app-dropdown user-menu"
              :show-timeout="80"
              :hide-timeout="120"
              @command="onCommand"
            >
              <button type="button" class="user-trigger" aria-label="打开用户菜单">
                <UserAvatar
                  :src="auth.user.avatarUrl"
                  :name="auth.user.nickname || auth.user.username"
                  :size="34"
                  decorative
                />
                <span class="user-trigger__name">{{ auth.user.nickname || auth.user.username }}</span>
                <el-icon class="user-trigger__caret"><ArrowDown /></el-icon>
              </button>
              <template #dropdown>
                <div class="user-menu__panel">
                  <div class="user-menu__head">
                    <UserAvatar
                      :src="auth.user.avatarUrl"
                      :name="auth.user.nickname || auth.user.username"
                      :size="42"
                      decorative
                    />
                    <div class="user-menu__who">
                      <p class="user-menu__nick">{{ auth.user.nickname || auth.user.username }}</p>
                      <p class="user-menu__handle">@{{ auth.user.username }}</p>
                    </div>
                  </div>
                  <el-dropdown-menu>
                    <el-dropdown-item command="profile" :icon="User">我的主页</el-dropdown-item>
                    <el-dropdown-item command="friends" :icon="UserFilled">好友管理</el-dropdown-item>
                    <el-dropdown-item command="password" :icon="Key">修改密码</el-dropdown-item>
                    <el-dropdown-item
                      command="logout"
                      :icon="SwitchButton"
                      divided
                      :disabled="loggingOut"
                    >
                      退出登录
                    </el-dropdown-item>
                  </el-dropdown-menu>
                </div>
              </template>
            </el-dropdown>
          </template>

          <template v-else>
            <RouterLink :to="{ name: 'login' }" class="header-login">登录</RouterLink>
            <RouterLink
              :to="{ name: 'login', query: { tab: 'register' } }"
              class="header-register"
            >
              注册
            </RouterLink>
          </template>
        </nav>
      </header>
    </div>
  </div>
</template>

<style scoped>
.site-header-wrap {
  position: sticky;
  top: 0;
  z-index: var(--z-header);
  padding: 14px 0 8px;
  transition: padding 0.3s var(--ease-out);
}

.site-header-wrap.is-scrolled {
  padding-top: 8px;
}

.site-header {
  display: flex;
  align-items: center;
  gap: 18px;
  height: 62px;
  padding: 0 10px 0 14px;
  border-radius: 999px;
  background: rgba(255, 252, 247, 0.78);
  border: 1px solid rgba(255, 255, 255, 0.78);
  box-shadow:
    0 10px 34px -22px rgba(81, 54, 32, 0.42),
    inset 0 1px 0 rgba(255, 255, 255, 0.55);
  backdrop-filter: blur(20px) saturate(140%);
  -webkit-backdrop-filter: blur(20px) saturate(140%);
  transition:
    box-shadow 0.3s ease,
    background-color 0.3s ease,
    height 0.3s var(--ease-out);
}

.site-header-wrap.is-scrolled .site-header {
  background: rgba(255, 252, 247, 0.9);
  box-shadow:
    0 16px 38px -24px rgba(81, 54, 32, 0.5),
    inset 0 1px 0 rgba(255, 255, 255, 0.6);
}

.brand {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex: none;
  border-radius: 14px;
}

.brand__text {
  display: inline-flex;
  align-items: baseline;
  gap: 8px;
}

.brand__name {
  font-family: var(--font-display);
  font-size: 21px;
  font-weight: 700;
  letter-spacing: 0.005em;
  color: var(--ink);
  line-height: 1;
}

.brand__tag {
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.16em;
  color: var(--muted);
  padding-left: 8px;
  border-left: 1px solid var(--line-strong);
  line-height: 1.3;
}

.header-motto {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 0 auto 0 14px;
  color: var(--muted);
  font-size: 12px;
  letter-spacing: 0.08em;
  white-space: nowrap;
}

.header-motto__line {
  width: 24px;
  height: 1px;
  background: currentColor;
  opacity: 0.45;
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
  flex: none;
}

.header-me {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-soft);
  padding: 8px 13px;
  border-radius: 999px;
  transition:
    background-color 0.2s ease,
    color 0.2s ease;
}

.header-me:hover {
  background: rgba(74, 54, 38, 0.06);
  color: var(--ink);
}

.header-friends {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-soft);
  padding: 8px 12px;
  border-radius: 999px;
  transition:
    background-color 0.2s ease,
    color 0.2s ease;
}

.header-friends .el-icon {
  font-size: 13px;
}

.header-friends:hover {
  background: rgba(74, 54, 38, 0.06);
  color: var(--ink);
}

.header-friends.router-link-active {
  background: var(--accent-wash);
  color: var(--accent-strong);
}

.header-me.router-link-active {
  background: rgba(74, 54, 38, 0.06);
  color: var(--ink);
}

.header-login {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ink-soft);
  padding: 9px 14px;
  border-radius: 999px;
  transition:
    background-color 0.2s ease,
    color 0.2s ease;
}

.header-login:hover {
  background: rgba(74, 54, 38, 0.06);
  color: var(--ink);
}

.header-register {
  display: inline-flex;
  align-items: center;
  height: 38px;
  padding: 0 18px;
  border-radius: 999px;
  font-size: 13.5px;
  font-weight: 600;
  color: #fff9f2;
  background: linear-gradient(135deg, #d37a55 0%, #c65f3e 55%, #b65233 100%);
  box-shadow: 0 10px 20px -12px rgba(169, 74, 46, 0.75);
  transition:
    transform 0.2s var(--ease-out),
    box-shadow 0.2s ease;
}

.header-register:hover {
  transform: translateY(-1px);
  box-shadow: 0 13px 24px -12px rgba(169, 74, 46, 0.85);
}

.user-trigger {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  height: 44px;
  padding: 4px 10px 4px 5px;
  border-radius: 999px;
  border: 1px solid transparent;
  transition:
    background-color 0.2s ease,
    border-color 0.2s ease;
}

.user-trigger:hover {
  background: rgba(255, 253, 249, 0.82);
  border-color: var(--line);
}

.user-trigger__name {
  max-width: 110px;
  font-size: 13px;
  font-weight: 600;
  color: var(--ink);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.user-trigger__caret {
  font-size: 11px;
  color: var(--muted);
  transition: transform 0.2s ease;
}

.user-trigger:hover .user-trigger__caret {
  transform: translateY(1px);
}

.user-trigger :deep(.user-avatar) {
  box-shadow:
    0 0 0 2px rgba(255, 253, 249, 0.9),
    0 0 0 3px rgba(198, 95, 62, 0.28);
}

.user-menu__panel {
  min-width: 214px;
}

.user-menu__head {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 10px 11px;
  margin-bottom: 4px;
  border-bottom: 1px solid var(--line);
}

.user-menu__who {
  min-width: 0;
}

.user-menu__nick {
  font-size: 13.5px;
  font-weight: 700;
  color: var(--ink);
  line-height: 1.35;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 140px;
}

.user-menu__handle {
  font-size: 11.5px;
  color: var(--muted);
  line-height: 1.4;
}

@media (max-width: 1060px) {
  .header-motto {
    display: none;
  }
}

@media (max-width: 820px) {
  .header-me {
    display: none;
  }
}

@media (max-width: 720px) {
  .site-header-wrap {
    padding: 9px 0 6px;
  }

  .site-header {
    height: 56px;
    padding: 0 7px 0 10px;
    gap: 8px;
  }

  .brand {
    gap: 8px;
  }

  .brand :deep(.brand-mark) {
    width: 34px;
    height: 34px;
  }

  .brand__name {
    font-size: 19px;
  }

  .brand__tag {
    font-size: 9.5px;
    padding-left: 6px;
    letter-spacing: 0.12em;
  }

  .header-actions {
    gap: 4px;
  }

  .header-login {
    padding: 8px 10px;
    font-size: 13px;
  }

  .header-register {
    height: 36px;
    padding: 0 15px;
    font-size: 13px;
  }

  .header-friends {
    gap: 4px;
    padding: 7px 9px;
    font-size: 12.5px;
  }

  .header-friends .el-icon {
    font-size: 12px;
  }

  .user-trigger {
    padding: 4px 7px 4px 4px;
    gap: 5px;
  }

  .user-trigger__name {
    display: none;
  }
}

@media (max-width: 380px) {
  .brand__tag {
    display: none;
  }

  .header-friends {
    padding: 7px 8px;
  }
}
</style>
