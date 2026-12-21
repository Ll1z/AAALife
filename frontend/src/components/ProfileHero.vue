<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  Calendar,
  Camera,
  CircleCheck,
  Clock,
  CopyDocument,
  Delete,
  EditPen,
  Link,
  Message,
  Plus,
  Refresh,
  SwitchButton,
  User,
  UserFilled,
} from '@element-plus/icons-vue'
import type { FriendStatusVO, UserPublicVO } from '@/types/api'
import { formatDateCN } from '@/utils/format'
import type { FriendAction } from '@/utils/friends'
import { useLogout } from '@/composables/useLogout'
import HeroCover from './HeroCover.vue'
import UserAvatar from './UserAvatar.vue'

const props = withDefaults(
  defineProps<{
    profile: UserPublicVO
    /** 以后端返回的 isSelf 为准（仅控制 UI 控件展示，不作为权限边界） */
    isSelf: boolean
    isGuest?: boolean
    avatarUploading?: boolean
    avatarProgress?: number
    /** 第 2 期好友关系状态（仅登录用户查看他人主页时加载） */
    friendStatus?: FriendStatusVO | null
    friendLoading?: boolean
    friendError?: string
    friendAction?: FriendAction | null
    friendBusy?: boolean
  }>(),
  {
    isGuest: false,
    avatarUploading: false,
    avatarProgress: 0,
    friendStatus: null,
    friendLoading: false,
    friendError: '',
    friendAction: null,
    friendBusy: false,
  },
)

const emit = defineEmits<{
  (event: 'upload'): void
  (event: 'edit-profile'): void
  (event: 'copy-homepage'): void
  (event: 'avatar-file', file: File): void
  (event: 'friend-send'): void
  (event: 'friend-cancel'): void
  (event: 'friend-accept'): void
  (event: 'friend-reject'): void
  (event: 'friend-remove'): void
  (event: 'friend-retry'): void
}>()

const { logout, loggingOut } = useLogout()

const avatarInput = ref<HTMLInputElement | null>(null)

const displayName = computed(() => props.profile.nickname || props.profile.username)
const homepagePath = computed(() => props.profile.homepagePath || `/u/${props.profile.username}`)
const bioText = computed(() => {
  const bio = (props.profile.bio || '').trim()
  if (bio) return bio
  return props.isSelf ? '还没有写下简介，点「编辑资料」介绍一下自己吧。' : '这个人很安静，还没有留下简介。'
})
const bioIsEmpty = computed(() => !(props.profile.bio || '').trim())

function pickAvatar(): void {
  if (props.avatarUploading) return
  avatarInput.value?.click()
}

function onAvatarChange(event: Event): void {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (file) emit('avatar-file', file)
  // 允许再次选择同一个文件
  input.value = ''
}

function handleLogout(): void {
  void logout()
}
</script>

<template>
  <section class="profile-hero" aria-labelledby="profile-display-name">
    <div class="hero-banner">
      <HeroCover :seed="profile.username" />
      <span class="hero-banner__stamp" aria-hidden="true">AAALIFE · 拾光集</span>
      <span class="hero-banner__watermark" aria-hidden="true">@{{ profile.username }}</span>
      <span class="hero-banner__tape" aria-hidden="true"></span>
    </div>

    <div class="hero-body">
      <div class="hero-head">
        <div class="avatar-wrap">
          <div class="avatar-ring">
            <UserAvatar
              :src="profile.avatarUrl"
              :name="displayName"
              :size="112"
              decorative
            />

            <span v-if="avatarUploading" class="avatar-uploading" aria-live="polite">
              <span class="mini-spinner" aria-hidden="true"></span>
              <em>{{ Math.min(99, avatarProgress) }}%</em>
              <span class="sr-only">头像上传中</span>
            </span>
            <button
              v-else-if="isSelf"
              type="button"
              class="avatar-edit-btn"
              aria-label="更换头像"
              title="更换头像"
              @click="pickAvatar"
            >
              <el-icon><Camera /></el-icon>
            </button>

            <input
              ref="avatarInput"
              class="sr-only"
              type="file"
              accept="image/jpeg,image/png,image/gif,image/webp"
              tabindex="-1"
              aria-hidden="true"
              @change="onAvatarChange"
            />
          </div>
        </div>

        <div class="hero-identity">
          <p class="hero-eyebrow">
            <span class="status-dot" aria-hidden="true"></span>
            {{ isSelf ? '我的拾光主页' : '拾光主页' }}
            <span class="hero-eyebrow__sep" aria-hidden="true">/</span>
            <span class="hero-eyebrow__path">{{ homepagePath }}</span>
          </p>
          <h1 id="profile-display-name" class="hero-name">
            <span class="hero-name__text">{{ displayName }}</span>
            <span v-if="!isSelf && profile.isFriend" class="friend-chip">好友</span>
          </h1>
          <p class="hero-handle">@{{ profile.username }}</p>
        </div>

        <!-- 本人操作区 -->
        <div v-if="isSelf" class="hero-actions">
          <el-button
            class="hero-btn hero-action--wide"
            type="primary"
            :icon="Plus"
            @click="emit('upload')"
          >
            上传作品
          </el-button>
          <el-button class="hero-btn btn-soft" :icon="EditPen" @click="emit('edit-profile')">
            编辑资料
          </el-button>
          <el-button class="hero-btn btn-soft" :icon="CopyDocument" @click="emit('copy-homepage')">
            复制主页
          </el-button>
          <el-button
            class="hero-btn btn-ghost hero-action--wide hero-logout"
            :icon="SwitchButton"
            :loading="loggingOut"
            @click="handleLogout"
          >
            {{ loggingOut ? '正在退出…' : '退出登录' }}
          </el-button>
        </div>

        <!-- 游客入口（顶部导航亦有登录 / 注册入口） -->
        <div v-else-if="isGuest" class="hero-actions hero-actions--guest">
          <RouterLink :to="{ name: 'login' }" class="hero-guest-cta">
            <el-icon><User /></el-icon>
            登录 / 注册
          </RouterLink>
          <span class="hero-guest-note">登录后，把喜欢的日常留在这里</span>
        </div>

        <!-- 登录用户查看他人主页：好友操作（状态来自 GET /api/friends/status/{profile.id}） -->
        <div v-else class="hero-actions hero-actions--friend" aria-label="好友操作">
          <div
            v-if="friendLoading && !friendStatus"
            class="friend-state hero-action--wide"
            role="status"
          >
            <span class="mini-spinner" aria-hidden="true"></span>
            <span>正在读取好友状态…</span>
          </div>

          <button
            v-else-if="friendError && !friendStatus"
            type="button"
            class="friend-retry hero-action--wide"
            :disabled="friendLoading"
            :title="friendError"
            @click="emit('friend-retry')"
          >
            <el-icon><Refresh /></el-icon>
            好友状态加载失败，重试
          </button>

          <template v-else-if="friendStatus">
            <!-- 无关系：加好友 -->
            <template v-if="friendStatus.status === 'NONE'">
              <el-button
                class="hero-btn hero-action--wide friend-add-btn"
                type="primary"
                :icon="UserFilled"
                :loading="friendAction === 'send'"
                :disabled="friendBusy"
                @click="emit('friend-send')"
              >
                加好友
              </el-button>
            </template>

            <!-- 已发出申请：可撤销 -->
            <template v-else-if="friendStatus.status === 'PENDING_OUTGOING'">
              <span class="friend-pill hero-action--wide friend-pill--outgoing">
                <el-icon><Clock /></el-icon>
                已发送好友申请
              </span>
              <el-button
                class="hero-btn btn-soft hero-action--wide"
                :loading="friendAction === 'cancel'"
                :disabled="friendBusy"
                @click="emit('friend-cancel')"
              >
                撤销申请
              </el-button>
            </template>

            <!-- 收到对方申请：可直接同意 / 拒绝 -->
            <template v-else-if="friendStatus.status === 'PENDING_INCOMING'">
              <span class="friend-pill hero-action--wide friend-pill--incoming">
                <el-icon><Message /></el-icon>
                对方已申请加你为好友
              </span>
              <el-button
                class="hero-btn friend-primary"
                type="primary"
                :loading="friendAction === 'accept'"
                :disabled="friendBusy"
                @click="emit('friend-accept')"
              >
                同意申请
              </el-button>
              <el-button
                class="hero-btn btn-soft"
                :loading="friendAction === 'reject'"
                :disabled="friendBusy"
                @click="emit('friend-reject')"
              >
                拒绝申请
              </el-button>
            </template>

            <!-- 已是好友：好友 chip 由 profile.isFriend 控制，这里提供删除好友 -->
            <template v-else-if="friendStatus.status === 'FRIEND'">
              <span class="friend-pill hero-action--wide friend-pill--friend">
                <el-icon><CircleCheck /></el-icon>
                已是好友
              </span>
              <el-button
                class="hero-btn btn-soft hero-action--wide friend-remove-btn"
                :icon="Delete"
                :loading="friendAction === 'remove'"
                :disabled="friendBusy"
                @click="emit('friend-remove')"
              >
                删除好友
              </el-button>
            </template>
          </template>
        </div>
      </div>

      <p class="hero-bio" :class="{ 'is-empty': bioIsEmpty }">{{ bioText }}</p>

      <div class="hero-meta">
        <span class="hero-meta__item">
          <el-icon><Calendar /></el-icon>
          加入于 {{ formatDateCN(profile.createdAt) }}
        </span>
        <span class="hero-meta__dot" aria-hidden="true">·</span>
        <span class="hero-meta__item hero-meta__item--path">
          <el-icon><Link /></el-icon>
          {{ homepagePath }}
        </span>
      </div>
    </div>
  </section>
</template>

<style scoped>
.profile-hero {
  position: relative;
  border-radius: 34px;
  overflow: hidden;
  background: rgba(255, 253, 249, 0.88);
  border: 1px solid rgba(255, 255, 255, 0.78);
  box-shadow:
    0 30px 70px -40px rgba(78, 51, 30, 0.46),
    0 2px 8px rgba(78, 51, 30, 0.04);
  backdrop-filter: blur(18px);
  -webkit-backdrop-filter: blur(18px);
}

.hero-banner {
  position: relative;
  height: 196px;
  overflow: hidden;
}

.hero-banner__stamp {
  position: absolute;
  top: 20px;
  left: 26px;
  z-index: 2;
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.22em;
  color: rgba(255, 249, 240, 0.88);
  text-shadow: 0 2px 12px rgba(60, 34, 20, 0.35);
}

.hero-banner__watermark {
  position: absolute;
  top: 16px;
  right: 26px;
  z-index: 2;
  font-family: var(--font-display);
  font-style: italic;
  font-size: 15px;
  letter-spacing: 0.03em;
  color: rgba(255, 249, 240, 0.92);
  text-shadow: 0 2px 12px rgba(60, 34, 20, 0.35);
}

.hero-banner__tape {
  position: absolute;
  left: 50%;
  bottom: -9px;
  z-index: 2;
  width: 112px;
  height: 22px;
  transform: translateX(-50%) rotate(-1.6deg);
  background: rgba(250, 234, 205, 0.72);
  border-left: 1px dashed rgba(120, 85, 45, 0.18);
  border-right: 1px dashed rgba(120, 85, 45, 0.18);
  backdrop-filter: blur(3px);
  -webkit-backdrop-filter: blur(3px);
  box-shadow: 0 2px 6px rgba(60, 34, 20, 0.12);
  opacity: 0.86;
}

.hero-body {
  position: relative;
  padding: 0 34px 28px;
}

.hero-head {
  display: flex;
  align-items: flex-end;
  flex-wrap: wrap;
  gap: 20px;
}

.avatar-wrap {
  flex: none;
  position: relative;
  z-index: 3;
}

.avatar-ring {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  margin-top: -58px;
  padding: 5px;
  border-radius: 50%;
  background: linear-gradient(155deg, #fffdf9 0%, #f6ead9 100%);
  box-shadow:
    0 18px 38px -20px rgba(62, 38, 20, 0.55),
    0 0 0 1px rgba(255, 255, 255, 0.8);
}

.avatar-ring :deep(.user-avatar) {
  box-shadow: inset 0 0 0 1px rgba(74, 54, 38, 0.08);
}

.avatar-edit-btn {
  position: absolute;
  right: 1px;
  bottom: 1px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  border-radius: 50%;
  background: var(--ink);
  color: #fff7ea;
  border: 2.5px solid #fffaf2;
  box-shadow: 0 8px 16px -8px rgba(45, 37, 31, 0.65);
  transition:
    transform 0.24s var(--ease-spring),
    background-color 0.2s ease;
}

.avatar-edit-btn:hover {
  background: var(--accent-strong);
  transform: scale(1.07) rotate(-4deg);
}

.avatar-edit-btn .el-icon {
  font-size: 15px;
}

.avatar-uploading {
  position: absolute;
  inset: 5px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
  border-radius: 50%;
  background: rgba(36, 28, 21, 0.62);
  color: #fff9f0;
  font-size: 11px;
  font-weight: 600;
  backdrop-filter: blur(3px);
  -webkit-backdrop-filter: blur(3px);
}

.avatar-uploading em {
  font-style: normal;
  font-variant-numeric: tabular-nums;
}

.mini-spinner {
  width: 17px;
  height: 17px;
  border-radius: 50%;
  border: 2px solid rgba(255, 249, 240, 0.4);
  border-top-color: #fff9f0;
  animation: spin 0.85s linear infinite;
}

.hero-identity {
  min-width: 0;
  flex: 1 1 220px;
  padding-bottom: 2px;
}

.hero-eyebrow {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.12em;
  color: var(--muted);
}

.hero-eyebrow__sep {
  color: var(--muted-light);
}

.hero-eyebrow__path {
  font-family: var(--font-mono);
  font-size: 10px;
  letter-spacing: 0.02em;
  color: var(--muted-light);
}

.hero-name {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 5px;
  font-family: var(--font-cn-display);
  font-size: clamp(32px, 3.4vw, 42px);
  font-weight: 700;
  line-height: 1.24;
  letter-spacing: 0.02em;
  color: var(--ink);
  overflow-wrap: anywhere;
}

.hero-name__text {
  min-width: 0;
}

.friend-chip {
  display: inline-flex;
  align-items: center;
  height: 22px;
  padding: 0 9px;
  border-radius: 999px;
  background: var(--gold-wash);
  color: #8d652a;
  border: 1px solid rgba(189, 146, 80, 0.28);
  font-family: var(--font-sans);
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.06em;
  flex: none;
}

.hero-handle {
  margin-top: 1px;
  font-family: var(--font-mono);
  font-size: 12px;
  letter-spacing: 0.04em;
  color: var(--muted);
}

.hero-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-left: auto;
  padding-bottom: 4px;
  flex: none;
}

.hero-btn {
  height: 40px;
  padding: 0 16px;
  font-size: 13px;
}

.hero-logout {
  color: var(--muted);
}

.hero-actions--guest {
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 10px;
  max-width: 320px;
}

.hero-guest-cta {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 40px;
  padding: 0 19px;
  border-radius: 999px;
  font-size: 13.5px;
  font-weight: 600;
  color: #fff9f2;
  background: linear-gradient(135deg, #d37a55 0%, #c65f3e 55%, #b65233 100%);
  box-shadow: 0 12px 26px -14px rgba(169, 74, 46, 0.8);
  transition:
    transform 0.22s var(--ease-out),
    box-shadow 0.22s ease;
}

.hero-guest-cta:hover {
  transform: translateY(-1px);
  box-shadow: 0 16px 30px -14px rgba(169, 74, 46, 0.9);
}

.hero-guest-cta .el-icon {
  font-size: 15px;
}

.hero-guest-note {
  font-size: 11.5px;
  color: var(--muted);
  letter-spacing: 0.02em;
}

/* ---------------- 好友关系操作区（第 2 期） ---------------- */

.hero-actions--friend {
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
}

.friend-state,
.friend-retry,
.friend-pill {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  height: 40px;
  padding: 0 14px;
  border-radius: 999px;
  font-size: 12.5px;
  font-weight: 600;
  letter-spacing: 0.01em;
  line-height: 1.3;
  white-space: nowrap;
  border: 1px solid transparent;
}

.friend-state {
  color: var(--muted);
  background: rgba(255, 253, 249, 0.72);
  border-color: var(--line);
  font-weight: 500;
  min-width: 164px;
}

.friend-state .mini-spinner {
  width: 14px;
  height: 14px;
  border-width: 2px;
  border-color: rgba(198, 95, 62, 0.25);
  border-top-color: var(--accent);
}

.friend-retry {
  cursor: pointer;
  color: var(--accent-strong);
  background: var(--accent-wash);
  border-color: rgba(198, 95, 62, 0.22);
  transition:
    background-color 0.2s ease,
    transform 0.2s var(--ease-out),
    border-color 0.2s ease;
}

.friend-retry .el-icon {
  font-size: 14px;
}

.friend-retry:hover:not(:disabled) {
  background: #f9e0d4;
  border-color: rgba(198, 95, 62, 0.4);
  transform: translateY(-1px);
}

.friend-retry:disabled {
  opacity: 0.6;
  cursor: default;
}

.friend-pill {
  cursor: default;
  user-select: none;
}

.friend-pill .el-icon {
  font-size: 14px;
}

.friend-pill--outgoing {
  background: var(--gold-wash);
  color: #8a6225;
  border-color: rgba(189, 146, 80, 0.26);
}

.friend-pill--incoming {
  background: var(--accent-wash);
  color: var(--accent-strong);
  border-color: rgba(198, 95, 62, 0.2);
}

.friend-pill--friend {
  background: var(--sage-wash);
  color: #4f6d4d;
  border-color: rgba(94, 125, 93, 0.22);
}

.friend-add-btn {
  min-width: 122px;
}

.friend-primary {
  min-width: 102px;
}

.el-button.hero-btn.friend-remove-btn {
  --el-button-text-color: var(--danger);
  --el-button-hover-text-color: var(--danger-strong);
  --el-button-hover-bg-color: #fffaf8;
  --el-button-hover-border-color: rgba(182, 74, 60, 0.38);
}

.hero-bio {
  max-width: 720px;
  margin-top: 20px;
  font-size: 14px;
  line-height: 1.9;
  letter-spacing: 0.015em;
  color: var(--ink-soft);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.hero-bio.is-empty {
  color: var(--muted-light);
  font-style: italic;
}

.hero-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 14px;
  color: var(--muted);
  font-size: 11.5px;
  letter-spacing: 0.025em;
}

.hero-meta__item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.hero-meta__item .el-icon {
  font-size: 13px;
  color: var(--muted-light);
}

.hero-meta__item--path {
  font-family: var(--font-mono);
  font-size: 10.5px;
  color: var(--muted-light);
}

.hero-meta__dot {
  color: var(--muted-light);
}

/* ---------------- 响应式 ---------------- */

@media (max-width: 960px) {
  .hero-actions {
    width: 100%;
    margin-left: 0;
    padding-bottom: 0;
  }

  .hero-actions--guest {
    max-width: none;
    justify-content: flex-start;
  }

  .hero-actions--friend {
    max-width: none;
    justify-content: flex-start;
  }
}

@media (max-width: 760px) {
  .profile-hero {
    border-radius: 25px;
  }

  .hero-banner {
    height: 132px;
  }

  .hero-banner__stamp {
    top: 14px;
    left: 16px;
    font-size: 9px;
  }

  .hero-banner__watermark {
    top: 11px;
    right: 16px;
    font-size: 12.5px;
  }

  .hero-banner__tape {
    width: 86px;
    height: 18px;
    bottom: -8px;
  }

  .hero-body {
    padding: 0 17px 20px;
  }

  .hero-head {
    gap: 12px;
  }

  .avatar-ring {
    margin-top: -44px;
    padding: 4px;
  }

  .avatar-ring :deep(.user-avatar) {
    width: 84px !important;
    height: 84px !important;
    font-size: 30px !important;
  }

  .avatar-edit-btn {
    width: 29px;
    height: 29px;
    border-width: 2px;
  }

  .avatar-edit-btn .el-icon {
    font-size: 13px;
  }

  .avatar-uploading {
    inset: 4px;
    font-size: 10px;
  }

  .hero-identity {
    flex-basis: calc(100% - 112px);
    min-width: 0;
    padding-bottom: 0;
  }

  .hero-name {
    font-size: 29px;
    margin-top: 4px;
    gap: 7px;
  }

  .hero-eyebrow {
    font-size: 9.5px;
    gap: 5px;
  }

  .hero-eyebrow__path {
    font-size: 9px;
  }

  .hero-handle {
    font-size: 11px;
  }

  .hero-actions {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 8px;
    margin-top: 4px;
  }

  .hero-actions--guest {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
  }

  .friend-state,
  .friend-retry {
    height: 42px;
  }

  .friend-pill {
    height: 38px;
    font-size: 12px;
  }

  .friend-state {
    min-width: 0;
  }

  .hero-actions .hero-btn {
    width: 100%;
    height: 42px;
    padding: 0 10px;
    font-size: 13px;
  }

  .hero-action--wide {
    grid-column: span 2;
  }

  .hero-guest-cta {
    height: 42px;
    padding: 0 18px;
  }

  .hero-bio {
    margin-top: 15px;
    font-size: 13px;
    line-height: 1.8;
  }

  .hero-meta {
    margin-top: 11px;
    font-size: 10.5px;
    gap: 6px;
  }

  .hero-meta__item--path {
    display: none;
  }

  .hero-meta__dot {
    display: none;
  }
}
</style>
