<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  ArrowRight,
  Close,
  Download,
  Lock,
  Picture,
  Refresh,
  VideoPlay,
  WarningFilled,
} from '@element-plus/icons-vue'
import type { AdminMediaVO } from '@/types/admin'
import { adminMediaDetail } from '@/api/admin'
import { toApiError } from '@/api/http'
import { formatDateTimeCN, formatFileSize } from '@/utils/format'
import {
  adminMediaTypeLabel,
  adminVisibilityClass,
  adminVisibilityLabel,
} from '@/utils/admin'
import {
  mediaProcessErrorKind,
  mediaProcessLabel,
  mediaProcessStatus,
  normalizeProcessStatus,
} from '@/utils/media'
import type { MediaProcessStatus } from '@/types/api'
import UserAvatar from '@/components/UserAvatar.vue'

/**
 * 第 3 期 · 管理台素材只读预览弹窗。
 * - 图片直接使用 `<img :src="media.streamUrl">`；视频使用 `<video controls playsinline>`；
 *   二者均由浏览器携带 HttpOnly `admin_access_token` Cookie（Path=/api/admin）访问，不拼 token；
 * - 显示完整元信息与所属用户，可下载原文件、跳转该用户素材；
 * - 只读：绝不提供编辑 / 删除 / 上传操作；
 * - 点击遮罩 / 右上角关闭 / Esc 关闭；打开时锁定 body 滚动并在关闭后恢复焦点。
 */
const props = defineProps<{ media: AdminMediaVO | null }>()
const emit = defineEmits<{
  (event: 'close'): void
  /** 第 4 期：探测到素材处理中 / 失败（40930 / 40931），通知列表静默刷新 */
  (event: 'stale'): void
}>()

const closeBtn = ref<HTMLButtonElement | null>(null)
const imageFailed = ref(false)
const videoFailed = ref(false)
const imageKey = ref(0)
const videoKey = ref(0)

/* ---------------------- 第 4 期 · 处理状态（管理员预览仅 READY 打开） ---------------------- */

const processConflict = ref<'processing' | 'failed' | null>(null)
const checkingStatus = ref(false)

const processStatus = computed<MediaProcessStatus>(() => {
  if (processConflict.value === 'failed') return 'FAILED'
  if (processConflict.value === 'processing') return 'PROCESSING'
  return normalizeProcessStatus(props.media?.processStatus)
})
const processLabel = computed(() => mediaProcessLabel(processStatus.value))
const displayReady = computed(() => processStatus.value === 'READY')
/** 第 4b 期：有 720p 流畅播放版时展示说明；旧视频 / 图片（playbackSize=null）不显示 */
const hasPlayback = computed(() => props.media?.playbackSize != null)
const hasOriginalSize = computed(() => {
  const media = props.media
  return (
    media !== null &&
    typeof media.originalSize === 'number' &&
    Number.isFinite(media.originalSize) &&
    media.originalSize !== media.fileSize
  )
})
const dimensionsText = computed(() => {
  const media = props.media
  if (!media || !Number.isFinite(media.width) || !Number.isFinite(media.height)) return ''
  if (!media.width || !media.height) return ''
  return `${media.width} × ${media.height}`
})
const durationText = computed(() => {
  const ms = props.media?.durationMs
  if (typeof ms !== 'number' || !Number.isFinite(ms) || ms <= 0) return ''
  const total = Math.round(ms / 1000)
  const hours = Math.floor(total / 3600)
  const minutes = Math.floor((total % 3600) / 60)
  const seconds = total % 60
  const pad = (n: number) => String(n).padStart(2, '0')
  return hours > 0
    ? `${hours}:${pad(minutes)}:${pad(seconds)}`
    : `${minutes}:${pad(seconds)}`
})

function resetProcessState(): void {
  processConflict.value = null
  checkingStatus.value = false
}

/** 媒体加载失败：查管理员详情确认是否 40930 / 40931（或列表状态已过期） */
async function probeProcessState(): Promise<void> {
  const current = props.media
  if (!current || checkingStatus.value) return
  checkingStatus.value = true
  try {
    const detail = await adminMediaDetail(current.id)
    if (props.media?.id !== current.id) return
    if (!displayReady.value || mediaProcessStatus(detail) !== 'READY') {
      processConflict.value =
        normalizeProcessStatus(detail.processStatus) === 'FAILED' ? 'failed' : 'processing'
      emit('stale')
    }
  } catch (error) {
    if (props.media?.id !== current.id) return
    const apiError = toApiError(error)
    const kind = mediaProcessErrorKind(apiError.code, apiError.message)
    if (kind) {
      processConflict.value = kind
      emit('stale')
    }
  } finally {
    if (props.media?.id === current.id) checkingStatus.value = false
  }
}

function handleImageError(): void {
  imageFailed.value = true
  void probeProcessState()
}

function handleVideoError(): void {
  videoFailed.value = true
  void probeProcessState()
}

function recheckProcess(): void {
  processConflict.value = null
  imageFailed.value = false
  videoFailed.value = false
  imageKey.value += 1
  videoKey.value += 1
  emit('stale')
  void probeProcessState()
}

let previousFocus: HTMLElement | null = null
let bodyLocked = false
let previousOverflow = ''

const titleId = computed(() =>
  props.media ? `admin-preview-title-${props.media.id}` : 'admin-preview-title',
)

function requestClose(): void {
  emit('close')
}

function lockBody(): void {
  if (bodyLocked) return
  previousOverflow = document.body.style.overflow
  document.body.style.overflow = 'hidden'
  bodyLocked = true
}

function unlockBody(): void {
  if (!bodyLocked) return
  document.body.style.overflow = previousOverflow
  bodyLocked = false
}

function retryImage(): void {
  imageFailed.value = false
  imageKey.value += 1
}

function retryVideo(): void {
  videoFailed.value = false
  videoKey.value += 1
}

function onKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape' && props.media) {
    event.preventDefault()
    requestClose()
  }
}

watch(
  () => props.media,
  async (media) => {
    // 切换素材 / 关闭时重置加载错误状态与重试计数
    imageFailed.value = false
    videoFailed.value = false
    imageKey.value = 0
    videoKey.value = 0
    resetProcessState()

    if (media) {
      if (!bodyLocked) {
        previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null
      }
      lockBody()
      await nextTick()
      closeBtn.value?.focus()
    } else {
      unlockBody()
      if (previousFocus && previousFocus.isConnected) previousFocus.focus()
      previousFocus = null
    }
  },
  { immediate: true },
)

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  unlockBody()
})
</script>

<template>
  <Teleport to="body">
    <div
      v-if="media"
      class="apv"
      role="dialog"
      aria-modal="true"
      :aria-labelledby="titleId"
      @click.self="requestClose"
    >
      <div class="apv__dialog">
        <header class="apv__top">
          <div class="apv__top-meta">
            <span class="admin-eyebrow">MEDIA PREVIEW</span>
            <span class="apv__id">#{{ media.id }}</span>
            <span class="admin-chip" :class="adminVisibilityClass(media.visibility)">
              {{ adminVisibilityLabel(media.visibility) }}
            </span>
            <span
              class="admin-chip admin-chip--type"
              :class="{ 'is-video': media.mediaType === 'VIDEO' }"
            >
              {{ adminMediaTypeLabel(media.mediaType) }}
            </span>
            <span
              class="admin-chip media-process-chip"
              :class="`is-${processStatus.toLowerCase()}`"
              :data-process-status="processStatus"
            >
              {{ processLabel }}
            </span>
          </div>
          <button
            ref="closeBtn"
            type="button"
            class="apv__close"
            aria-label="关闭素材预览"
            title="关闭（Esc）"
            @click="requestClose"
          >
            <el-icon><Close /></el-icon>
          </button>
        </header>

        <div class="apv__body">
          <!-- 预览舞台：图片 / 视频（靠 admin_access_token Cookie 访问 streamUrl） -->
          <div class="apv__stage" :class="{ 'is-video': media.mediaType === 'VIDEO' }">
            <!-- 第 4 期：处理中 / 处理失败（40930 / 40931）时不加载 stream，给友好提示 -->
            <div
              v-if="!displayReady"
              class="apv__fallback apv__process"
              :class="`is-${processStatus.toLowerCase()}`"
              role="alert"
            >
              <el-icon><WarningFilled /></el-icon>
              <p class="apv__fallback-title">
                {{ processStatus === 'FAILED' ? '素材处理失败' : '素材正在处理中' }}
              </p>
              <p class="apv__fallback-desc">
                {{
                  processStatus === 'FAILED'
                    ? '素材处理失败，无法预览或下载；可通知所属用户删除后重新上传。'
                    : '素材正在处理中，暂不可预览或下载；处理完成后重新打开预览即可。'
                }}
              </p>
              <button type="button" class="admin-btn admin-btn--sm" @click="recheckProcess">
                <el-icon><Refresh /></el-icon>
                重新检查
              </button>
            </div>
            <template v-else-if="media.mediaType === 'IMAGE'">
              <img
                v-if="!imageFailed"
                :key="`apv-img-${media.id}-${imageKey}`"
                class="apv__image"
                :src="media.streamUrl"
                :alt="media.title || '素材预览'"
                @error="handleImageError"
              />
              <div v-else class="apv__fallback" role="status">
                <el-icon><WarningFilled /></el-icon>
                <p class="apv__fallback-title">图片加载失败</p>
                <p class="apv__fallback-desc">
                  可能文件已被移除，或管理员会话 Cookie 已失效；请刷新管理员会话后重试。
                </p>
                <button type="button" class="admin-btn admin-btn--sm" @click="retryImage">
                  <el-icon><Picture /></el-icon>
                  重新加载
                </button>
              </div>
            </template>
            <template v-else>
              <video
                v-if="!videoFailed"
                :key="`apv-vid-${media.id}-${videoKey}`"
                class="apv__video"
                :src="media.streamUrl"
                :poster="media.coverUrl || undefined"
                controls
                playsinline
                preload="metadata"
                @error="handleVideoError"
              ></video>
              <div v-else class="apv__fallback" role="status">
                <el-icon><WarningFilled /></el-icon>
                <p class="apv__fallback-title">视频加载失败</p>
                <p class="apv__fallback-desc">
                  可能文件已被移除，或管理员会话 Cookie 已失效；请刷新管理员会话后重试。
                </p>
                <button type="button" class="admin-btn admin-btn--sm" @click="retryVideo">
                  <el-icon><VideoPlay /></el-icon>
                  重新加载
                </button>
              </div>
            </template>
          </div>

          <!-- 信息面板 -->
          <aside class="apv__info">
            <p class="admin-eyebrow">METADATA · 素材信息</p>
            <h2 :id="titleId" class="apv__title">{{ media.title || '未命名拾光' }}</h2>
            <p class="apv__desc" :class="{ 'is-empty': !media.description }">
              {{ media.description || '暂无描述' }}
            </p>

            <div class="apv__owner">
              <p class="apv__section-label">所属用户</p>
              <div class="apv__owner-card">
                <span class="apv__owner-avatar">
                  <UserAvatar
                    :src="media.owner.avatarUrl"
                    :name="media.owner.nickname || media.owner.username"
                    :size="36"
                    decorative
                  />
                </span>
                <span class="apv__owner-text">
                  <strong>{{ media.owner.nickname || media.owner.username }}</strong>
                  <span class="apv__owner-handle">@{{ media.owner.username }}</span>
                  <span class="apv__owner-email">{{ media.owner.email }}</span>
                </span>
              </div>
              <RouterLink
                :to="{ name: 'admin-media', query: { userId: String(media.owner.id) } }"
                class="admin-link apv__owner-link"
                @click="requestClose"
              >
                查看该用户全部素材
                <el-icon><ArrowRight /></el-icon>
              </RouterLink>
            </div>

            <dl class="apv__meta">
              <div>
                <dt>素材 ID</dt>
                <dd>#{{ media.id }}</dd>
              </div>
              <div>
                <dt>类型</dt>
                <dd>
                  {{ adminMediaTypeLabel(media.mediaType) }}
                  <span class="apv__mime">{{ media.mimeType }}</span>
                </dd>
              </div>
              <div>
                <dt>可见性</dt>
                <dd>
                  <span class="admin-chip" :class="adminVisibilityClass(media.visibility)">
                    {{ adminVisibilityLabel(media.visibility) }}
                  </span>
                </dd>
              </div>
              <div>
                <dt>文件大小</dt>
                <dd>{{ formatFileSize(media.fileSize) }}</dd>
              </div>
              <div>
                <dt>原始文件名</dt>
                <dd class="apv__break">{{ media.originalName || '—' }}</dd>
              </div>
              <div>
                <dt>上传时间</dt>
                <dd>{{ formatDateTimeCN(media.createdAt) }}</dd>
              </div>
              <div>
                <dt>更新时间</dt>
                <dd>{{ formatDateTimeCN(media.updatedAt) }}</dd>
              </div>
              <!-- 第 4 期：处理状态与处理产物元信息（旧 READY 数据缺省字段时不显示多余行） -->
              <div>
                <dt>处理状态</dt>
                <dd>
                  <span
                    class="admin-chip media-process-chip"
                    :class="`is-${processStatus.toLowerCase()}`"
                    :data-process-status="processStatus"
                  >
                    {{ processLabel }}
                  </span>
                </dd>
              </div>
              <div v-if="hasOriginalSize">
                <dt>原始大小</dt>
                <dd>
                  {{ formatFileSize(media.originalSize) }}
                  <span class="apv__mime">压缩 / 转码前</span>
                </dd>
              </div>
              <div v-if="dimensionsText">
                <dt>尺寸</dt>
                <dd class="apv__break">{{ dimensionsText }}</dd>
              </div>
              <div v-if="durationText">
                <dt>时长</dt>
                <dd>{{ durationText }}</dd>
              </div>
              <div v-if="hasPlayback" class="apv__meta-wide">
                <dt>播放说明</dt>
                <dd>
                  默认流畅播放；下载为高清主文件
                  <span class="apv__mime">流畅版 {{ formatFileSize(media.playbackSize) }}</span>
                </dd>
              </div>
              <div v-if="media.processedAt">
                <dt>处理完成时间</dt>
                <dd>{{ formatDateTimeCN(media.processedAt) }}</dd>
              </div>
              <div v-if="media.processError" class="apv__meta-wide">
                <dt>处理失败原因</dt>
                <dd class="apv__process-error">{{ media.processError }}</dd>
              </div>
            </dl>

            <div class="apv__actions">
              <a
                v-if="displayReady"
                :href="media.downloadUrl"
                class="admin-btn admin-btn--primary apv__download"
                download
              >
                <el-icon><Download /></el-icon>
                下载原文件
              </a>
              <button v-else type="button" class="admin-btn admin-btn--primary apv__download" disabled>
                <el-icon><Download /></el-icon>
                下载原文件
              </button>
              <button type="button" class="admin-btn" @click="requestClose">关闭预览</button>
            </div>

            <p class="apv__note">
              <el-icon><Lock /></el-icon>
              只读预览 · 无编辑 / 删除操作 · 管理员可见全部可见性素材
            </p>
          </aside>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.apv {
  position: fixed;
  inset: 0;
  z-index: 5200;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  background: rgba(5, 4, 3, 0.84);
  backdrop-filter: blur(11px);
  -webkit-backdrop-filter: blur(11px);
  overflow-y: auto;
  animation: apv-fade 0.2s ease both;
}

.apv__dialog {
  position: relative;
  display: flex;
  flex-direction: column;
  width: min(1080px, 100%);
  max-height: calc(100vh - 48px);
  max-height: calc(100dvh - 48px);
  border-radius: 24px;
  border: 1px solid rgba(216, 173, 106, 0.28);
  background: linear-gradient(165deg, #201b16 0%, #13100d 100%);
  box-shadow:
    0 60px 130px -46px rgba(0, 0, 0, 0.95),
    inset 0 1px 0 rgba(255, 255, 255, 0.06);
  overflow: hidden;
  animation: apv-rise 0.3s var(--ease-out) both;
}

.apv__top {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 13px 16px 12px 20px;
  border-bottom: 1px solid var(--adm-border-soft);
  background: rgba(12, 10, 8, 0.42);
}

.apv__top-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 9px;
  min-width: 0;
}

.apv__id {
  font-family: var(--font-mono);
  font-size: 10px;
  color: var(--adm-muted);
  letter-spacing: 0.02em;
}

.apv__close {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  border-radius: 10px;
  border: 1px solid var(--adm-border);
  background: rgba(255, 255, 255, 0.025);
  color: var(--adm-text-soft);
  font-size: 15px;
  transition:
    background-color 0.2s ease,
    border-color 0.2s ease,
    color 0.2s ease;
}

.apv__close:hover {
  border-color: rgba(216, 173, 106, 0.5);
  background: var(--adm-gold-wash);
  color: var(--adm-gold-soft);
}

.apv__body {
  display: grid;
  grid-template-columns: minmax(0, 1.5fr) minmax(320px, 0.9fr);
  min-height: 0;
  flex: 1;
}

.apv__stage {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  min-width: 0;
  min-height: 340px;
  height: min(66vh, 600px);
  padding: 16px;
  background:
    radial-gradient(420px 300px at 50% 42%, rgba(216, 173, 106, 0.06), transparent 72%),
    #080706;
  overflow: hidden;
}

.apv__image,
.apv__video {
  display: block;
  max-width: 100%;
  max-height: 100%;
  object-fit: contain;
  border-radius: 10px;
  box-shadow: 0 26px 50px -26px rgba(0, 0, 0, 0.9);
}

.apv__video {
  width: 100%;
  background: #000;
}

.apv__fallback {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 24px 18px;
  text-align: center;
  color: var(--adm-muted);
}

.apv__fallback > .el-icon {
  font-size: 34px;
  color: #d8a99e;
  margin-bottom: 4px;
}

.apv__fallback-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--adm-text);
}

.apv__fallback-desc {
  max-width: 320px;
  font-size: 11px;
  line-height: 1.75;
  color: var(--adm-muted);
}

.apv__fallback .admin-btn {
  margin-top: 8px;
}

.apv__info {
  min-width: 0;
  overflow-y: auto;
  padding: 20px 22px 20px;
  border-left: 1px solid var(--adm-border-soft);
  background: linear-gradient(180deg, rgba(31, 26, 22, 0.5), rgba(18, 15, 12, 0.2));
}

.apv__title {
  margin-top: 7px;
  font-family: var(--font-display);
  font-size: 23px;
  font-weight: 700;
  line-height: 1.35;
  letter-spacing: 0.012em;
  color: var(--adm-text);
  overflow-wrap: anywhere;
}

.apv__desc {
  margin-top: 8px;
  font-size: 12px;
  line-height: 1.85;
  color: var(--adm-text-soft);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.apv__desc.is-empty {
  color: var(--adm-muted-light);
  font-style: italic;
}

.apv__owner {
  margin-top: 17px;
  padding-top: 14px;
  border-top: 1px dashed var(--adm-border);
}

.apv__section-label {
  font-size: 9.5px;
  font-weight: 600;
  letter-spacing: 0.11em;
  text-transform: uppercase;
  color: var(--adm-muted);
}

.apv__owner-card {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 8px;
  padding: 9px 10px;
  border-radius: 12px;
  border: 1px solid var(--adm-border);
  background: rgba(11, 9, 7, 0.42);
  min-width: 0;
}

.apv__owner-avatar {
  flex: none;
  display: inline-flex;
  border-radius: 50%;
  box-shadow:
    0 0 0 2px rgba(16, 13, 11, 0.95),
    0 0 0 3px rgba(216, 173, 106, 0.28);
}

.apv__owner-text {
  display: flex;
  flex-direction: column;
  gap: 0;
  min-width: 0;
}

.apv__owner-text strong {
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--adm-text);
  overflow-wrap: anywhere;
}

.apv__owner-handle {
  font-family: var(--font-mono);
  font-size: 10px;
  line-height: 1.5;
  color: var(--adm-muted);
}

.apv__owner-email {
  font-size: 10.5px;
  line-height: 1.5;
  color: var(--adm-muted);
  overflow-wrap: anywhere;
}

.apv__owner-link {
  margin-top: 8px;
  font-size: 11px;
}

.apv__meta {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 11px 14px;
  margin: 16px 0 0;
  padding-top: 14px;
  border-top: 1px dashed var(--adm-border);
}

.apv__meta > div {
  min-width: 0;
}

.apv__meta > div:nth-child(5) {
  grid-column: span 2;
}

.apv__meta dt {
  font-size: 9.5px;
  letter-spacing: 0.06em;
  line-height: 1.5;
  color: var(--adm-muted);
}

.apv__meta dd {
  margin: 2px 0 0;
  font-size: 12px;
  font-weight: 500;
  line-height: 1.6;
  color: var(--adm-text);
  overflow-wrap: anywhere;
}

.apv__mime {
  display: block;
  font-family: var(--font-mono);
  font-size: 9px;
  font-weight: 400;
  color: var(--adm-muted);
  line-height: 1.6;
}

.apv__meta dd .admin-chip {
  margin-top: 1px;
}

.apv__break {
  word-break: break-all;
}

.apv__actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
  margin-top: 18px;
  padding-top: 14px;
  border-top: 1px dashed var(--adm-border);
}

.apv__download {
  text-decoration: none;
}

.apv__note {
  display: flex;
  align-items: flex-start;
  gap: 5px;
  margin-top: 11px;
  font-size: 9.5px;
  line-height: 1.7;
  color: var(--adm-muted-light);
}

.apv__note .el-icon {
  flex: none;
  margin-top: 2px;
  font-size: 10px;
  color: var(--adm-gold);
}

/* ---------------- 第 4 期 · 处理状态 ---------------- */

.media-process-chip.is-ready {
  background: var(--adm-green-wash);
  border-color: rgba(147, 185, 142, 0.28);
  color: #b8d4b2;
}

.media-process-chip.is-pending,
.media-process-chip.is-processing {
  background: var(--adm-gold-wash);
  border-color: rgba(216, 173, 106, 0.34);
  color: var(--adm-gold-strong);
}

.media-process-chip.is-failed {
  background: var(--adm-rose-wash);
  border-color: rgba(221, 151, 139, 0.32);
  color: #efb2a6;
}

.apv__meta > div.apv__meta-wide {
  grid-column: span 2;
}

.apv__process-error {
  color: #efb2a6 !important;
  word-break: break-word;
}

.apv__process {
  max-width: 360px;
}

.apv__process.is-failed > .el-icon {
  color: #f0b6ab;
}

@keyframes apv-fade {
  from {
    opacity: 0;
  }
  to {
    opacity: 1;
  }
}

@keyframes apv-rise {
  from {
    opacity: 0;
    transform: translateY(16px) scale(0.985);
  }
  to {
    opacity: 1;
    transform: translateY(0) scale(1);
  }
}

@media (max-width: 860px) {
  .apv {
    align-items: flex-start;
    padding: 10px;
  }

  .apv__dialog {
    max-height: none;
    margin: auto 0;
    border-radius: 20px;
    overflow: visible;
  }

  .apv__top {
    position: sticky;
    top: 0;
    z-index: 2;
    border-radius: 20px 20px 0 0;
    background: rgba(17, 14, 11, 0.96);
    backdrop-filter: blur(8px);
  }

  .apv__body {
    display: block;
  }

  .apv__stage {
    height: auto;
    min-height: 170px;
    max-height: 48vh;
    padding: 8px;
  }

  .apv__image,
  .apv__video {
    max-height: 46vh;
    width: auto;
    max-width: 100%;
    border-radius: 6px;
  }

  .apv__video {
    width: 100%;
  }

  .apv__info {
    overflow: visible;
    border-left: 0;
    border-top: 1px solid var(--adm-border-soft);
    padding: 16px 15px 18px;
  }

  .apv__title {
    font-size: 21px;
  }
}

@media (max-width: 380px) {
  .apv__top {
    padding-left: 12px;
  }

  .apv__meta {
    gap: 9px 10px;
  }

  .apv__actions .admin-btn {
    flex: 1 1 auto;
  }
}

@media (prefers-reduced-motion: reduce) {
  .apv,
  .apv__dialog {
    animation: none;
  }
}
</style>
