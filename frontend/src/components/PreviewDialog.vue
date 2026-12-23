<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ArrowLeft,
  ArrowRight,
  Close,
  Download,
  Refresh,
  WarningFilled,
} from '@element-plus/icons-vue'
import type { MediaVO } from '@/types/api'
import { getMediaDetail } from '@/api/media'
import { toApiError } from '@/api/http'
import { triggerDownload } from '@/utils/download'
import { formatDateTimeCN, formatFileSize } from '@/utils/format'
import {
  isMediaReady,
  mediaProcessErrorKind,
  mediaProcessErrorMessage,
  mediaProcessStatus,
  visibilityMeta,
} from '@/utils/media'
import UserAvatar from './UserAvatar.vue'
import VisibilityIcon from './VisibilityIcon.vue'

const props = withDefaults(
  defineProps<{
    modelValue: boolean
    media: MediaVO | null
    /** 当前页素材列表，用于弹窗内上一份 / 下一份切换 */
    items?: MediaVO[]
    /** 仅本人主页为 true：此时才显示素材的可见范围 */
    isSelf?: boolean
  }>(),
  { items: () => [], isSelf: false },
)

const emit = defineEmits<{
  (event: 'update:modelValue', value: boolean): void
  (event: 'navigate', mediaId: number): void
  /** 第 4 期：探测到 40930 / 40931（素材处理状态已变化），通知父级刷新列表 */
  (event: 'stale'): void
}>()

const route = useRoute()
const router = useRouter()

const isVideo = computed(() => props.media?.mediaType === 'VIDEO')
const visibility = computed(() => visibilityMeta(props.media?.visibility ?? null))
/** 第 4b 期：新视频有 720p 流畅播放版时展示说明；旧视频 / 图片（playbackSize=null）不显示 */
const hasPlayback = computed(() => props.media?.playbackSize != null)
const currentIndex = computed(() => {
  if (!props.media) return -1
  return props.items.findIndex((item) => item.id === props.media?.id)
})
const hasSiblings = computed(() => props.items.length > 1)
const canPrev = computed(() => currentIndex.value > 0)
const canNext = computed(
  () => currentIndex.value >= 0 && currentIndex.value < props.items.length - 1,
)

/* ---------------------- 媒体加载状态 ---------------------- */

const imageFailed = ref(false)
const videoFailed = ref(false)
const reloadTick = ref(0)
const videoEl = ref<HTMLVideoElement | null>(null)
const panelScroll = ref<HTMLElement | null>(null)

const streamSrc = computed(() => {
  const base = props.media?.streamUrl ?? ''
  if (!base || reloadTick.value === 0) return base
  const separator = base.includes('?') ? '&' : '?'
  return `${base}${separator}_retry=${reloadTick.value}`
})

const mediaFailed = computed(() => (isVideo.value ? videoFailed.value : imageFailed.value))

/* ---------------------- 第 4 期 · 处理状态 / 40930 / 40931 友好提示 ---------------------- */

/** 预览打开时发现 / 探测到的处理中或失败状态 */
const processConflict = ref<'processing' | 'failed' | null>(null)
const checkingStatus = ref(false)

const blockKind = computed<'processing' | 'failed' | null>(() => {
  if (processConflict.value) return processConflict.value
  if (!props.media) return null
  if (isMediaReady(props.media)) return null
  return mediaProcessStatus(props.media) === 'FAILED' ? 'failed' : 'processing'
})
const blockTitle = computed(() =>
  blockKind.value === 'failed' ? '素材处理失败' : '素材正在处理中',
)
const blockDesc = computed(() =>
  blockKind.value === 'failed'
    ? '素材处理失败，请删除后重新上传。'
    : '素材正在处理中，请稍后再试；处理完成后重新打开预览即可。',
)

/**
 * 媒体加载失败时，用详情接口判断是否 40930 / 40931：
 * 429 之外的错误交给原有「加载失败」兜底；命中处理状态则显示友好提示并通知父级刷新列表。
 */
async function probeProcessState(): Promise<void> {
  const current = props.media
  if (!current || checkingStatus.value) return
  checkingStatus.value = true
  try {
    const detail = await getMediaDetail(current.id)
    if (props.media?.id !== current.id) return
    if (!isMediaReady(detail)) {
      processConflict.value = mediaProcessStatus(detail) === 'FAILED' ? 'failed' : 'processing'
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

function handleMediaError(): void {
  if (isVideo.value) videoFailed.value = true
  else imageFailed.value = true
  void probeProcessState()
}

function retryProcess(): void {
  processConflict.value = null
  imageFailed.value = false
  videoFailed.value = false
  reloadTick.value += 1
  emit('stale')
  // 若媒体仍是 READY 但刚刚是瞬时错误：直接重试加载；若父级刷新后仍非 READY 会继续走状态提示
  if (props.media && isMediaReady(props.media)) {
    void probeProcessState()
  }
}

function pauseVideo(): void {
  const el = videoEl.value
  if (el && !el.paused) {
    try {
      el.pause()
    } catch {
      // 忽略
    }
  }
}

function retryMedia(): void {
  imageFailed.value = false
  videoFailed.value = false
  reloadTick.value += 1
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) {
      imageFailed.value = false
      videoFailed.value = false
      reloadTick.value = 0
      processConflict.value = null
    } else {
      pauseVideo()
    }
  },
)

watch(
  () => props.media?.id,
  () => {
    imageFailed.value = false
    videoFailed.value = false
    reloadTick.value = 0
    processConflict.value = null
    checkingStatus.value = false
    pauseVideo()
    void nextTick(() => {
      panelScroll.value?.scrollTo({ top: 0 })
    })
  },
)

// 父级轮询刷新后：素材从处理中 / 失败变为 READY 时，清除冲突并重新加载媒体
watch(
  () => props.media?.processStatus,
  (status) => {
    if (status === undefined || status === 'READY') {
      processConflict.value = null
      if (imageFailed.value || videoFailed.value) {
        imageFailed.value = false
        videoFailed.value = false
        reloadTick.value += 1
      }
    }
  },
)

/* ---------------------- 关闭 / 导航 ---------------------- */

function handleModelValue(value: boolean): void {
  if (!value) pauseVideo()
  emit('update:modelValue', value)
}

function close(): void {
  handleModelValue(false)
}

function goTo(target: MediaVO | undefined): void {
  if (!target || target.id === props.media?.id) return
  pauseVideo()
  emit('navigate', target.id)
}

function goPrev(): void {
  if (!canPrev.value) return
  goTo(props.items[currentIndex.value - 1])
}

function goNext(): void {
  if (!canNext.value) return
  goTo(props.items[currentIndex.value + 1])
}

function onKeydown(event: KeyboardEvent): void {
  if (!props.modelValue || event.defaultPrevented) return
  if (event.altKey || event.ctrlKey || event.metaKey) return
  const target = event.target as HTMLElement | null
  if (target?.closest('video, input, textarea, select, [contenteditable="true"]')) return
  if (event.key === 'ArrowLeft') {
    event.preventDefault()
    goPrev()
  } else if (event.key === 'ArrowRight') {
    event.preventDefault()
    goNext()
  }
}

onMounted(() => window.addEventListener('keydown', onKeydown))
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  pauseVideo()
})

function handleDownload(): void {
  if (!props.media) return
  // 非 READY（含探测到的 40930 / 40931）：不触发下载，给友好提示
  if (blockKind.value) {
    const message =
      mediaProcessErrorMessage(blockKind.value === 'failed' ? 40931 : 40930) ??
      '素材正在处理中，请稍后再试'
    if (blockKind.value === 'failed') ElMessage.warning(message)
    else ElMessage.info(message)
    return
  }
  triggerDownload(props.media)
}

function goOwner(): void {
  const owner = props.media?.owner
  if (!owner) return
  handleModelValue(false)
  if (route.name === 'profile' && String(route.params.username) === owner.username) return
  void router.push({ name: 'profile', params: { username: owner.username } })
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    class="preview-dialog"
    width="min(1120px, 96vw)"
    append-to-body
    destroy-on-close
    :show-close="false"
    :close-on-press-escape="true"
    @update:model-value="handleModelValue"
  >
    <div v-if="media" class="preview">
      <!-- 关闭按钮：弹窗右上角 -->
      <button type="button" class="preview__close" aria-label="关闭预览" @click="close">
        <el-icon><Close /></el-icon>
      </button>

      <!-- 左侧媒体舞台 -->
      <div class="preview__stage">
        <span class="preview__counter" aria-live="polite">
          {{ currentIndex >= 0 ? currentIndex + 1 : 1 }} <i>/</i> {{ items.length || 1 }}
        </span>

        <div class="preview__media">
          <!-- 第 4 期：处理中 / 处理失败（40930 / 40931）友好提示；不请求 stream -->
          <div
            v-if="blockKind"
            class="preview__fallback preview__process"
            :class="`is-${blockKind}`"
            role="alert"
          >
            <span class="preview__fallback-icon" aria-hidden="true">
              <el-icon :class="{ 'preview__process-spin': blockKind === 'processing' }">
                <component :is="blockKind === 'processing' ? Refresh : WarningFilled" />
              </el-icon>
            </span>
            <p class="preview__fallback-title">{{ blockTitle }}</p>
            <p class="preview__fallback-desc">{{ blockDesc }}</p>
            <button type="button" class="preview__fallback-btn" @click="retryProcess">
              重新检查
            </button>
          </div>

          <template v-else-if="!mediaFailed">
            <video
              v-if="isVideo"
              :key="`preview-video-${media.id}-${reloadTick}`"
              ref="videoEl"
              class="preview__video"
              :src="streamSrc"
              :poster="media.coverUrl || undefined"
              controls
              playsinline
              preload="metadata"
              :aria-label="`视频：${media.title}`"
              @error="handleMediaError"
            ></video>
            <img
              v-else
              :key="`preview-image-${media.id}-${reloadTick}`"
              class="preview__image"
              :src="streamSrc"
              :alt="media.title || media.originalName || '照片预览'"
              decoding="async"
              @error="handleMediaError"
            />
          </template>

          <div v-else class="preview__fallback" role="alert">
            <span class="preview__fallback-icon" aria-hidden="true">
              <el-icon><Refresh /></el-icon>
            </span>
            <p class="preview__fallback-title">
              {{ isVideo ? '视频暂时没有加载出来' : '照片暂时没有加载出来' }}
            </p>
            <p class="preview__fallback-desc">
              可能是网络波动，或登录状态已过期。{{ isVideo ? '视频' : '照片' }}权限由服务端校验。
            </p>
            <button type="button" class="preview__fallback-btn" @click="retryMedia">
              重新加载
            </button>
          </div>
        </div>

        <template v-if="hasSiblings">
          <button
            type="button"
            class="preview__arrow preview__arrow--prev"
            :disabled="!canPrev"
            aria-label="上一份"
            title="上一份（←）"
            @click="goPrev"
          >
            <el-icon><ArrowLeft /></el-icon>
          </button>
          <button
            type="button"
            class="preview__arrow preview__arrow--next"
            :disabled="!canNext"
            aria-label="下一份"
            title="下一份（→）"
            @click="goNext"
          >
            <el-icon><ArrowRight /></el-icon>
          </button>
          <span class="preview__keys" aria-hidden="true">
            <kbd>←</kbd><kbd>→</kbd> 切换
          </span>
        </template>
      </div>

      <!-- 右侧信息面板 -->
      <aside class="preview__panel" aria-label="素材信息">
        <div ref="panelScroll" class="preview__scroll">
          <p class="preview__eyebrow">
            {{ isVideo ? 'A MOVING MOMENT' : 'A STILL MOMENT' }}
            <span class="preview__eyebrow-type">{{ isVideo ? '视频' : '照片' }}</span>
          </p>

          <h2 class="preview__title">{{ media.title }}</h2>

          <p class="preview__desc" :class="{ 'is-empty': !media.description }">
            {{ media.description || '这一刻没有留下文字，但画面已经记得。' }}
          </p>

          <dl class="preview__facts">
            <div class="fact">
              <dt>上传者</dt>
              <dd>
                <button type="button" class="owner-link" title="查看 TA 的主页" @click="goOwner">
                  <UserAvatar
                    :src="media.owner.avatarUrl"
                    :name="media.owner.nickname || media.owner.username"
                    :size="28"
                    decorative
                  />
                  <span class="owner-link__name">{{ media.owner.nickname || media.owner.username }}</span>
                  <span class="owner-link__handle">@{{ media.owner.username }}</span>
                </button>
              </dd>
            </div>
            <div class="fact">
              <dt>上传时间</dt>
              <dd class="fact__text">{{ formatDateTimeCN(media.createdAt) }}</dd>
            </div>
            <div v-if="isSelf && visibility" class="fact">
              <dt>可见范围</dt>
              <dd>
                <span class="preview-visibility" :class="`tone-${visibility.tone}`">
                  <VisibilityIcon :type="media.visibility" :size="14" />
                  {{ visibility.label }}
                  <span class="preview-visibility__hint">{{ visibility.hint }}</span>
                </span>
              </dd>
            </div>
            <div class="fact">
              <dt>文件大小</dt>
              <dd class="fact__text">
                {{ formatFileSize(media.fileSize) }}
                <span class="fact__muted">· {{ isVideo ? '视频' : '照片' }}</span>
              </dd>
            </div>
            <div v-if="hasPlayback" class="fact preview__playback-note">
              <dt>播放说明</dt>
              <dd class="fact__text">
                默认流畅播放；下载为高清主文件
                <span class="fact__muted">· 流畅版 {{ formatFileSize(media.playbackSize) }}</span>
              </dd>
            </div>
            <div class="fact">
              <dt>原始文件</dt>
              <dd class="fact__text fact__filename" :title="media.originalName">
                {{ media.originalName }}
              </dd>
            </div>
          </dl>
        </div>

        <div class="preview__footer">
          <el-button
            class="preview__download"
            type="primary"
            size="large"
            :icon="Download"
            :disabled="Boolean(blockKind)"
            @click="handleDownload"
          >
            下载原文件
          </el-button>
          <p class="preview__footer-note">
            {{
              blockKind
                ? '素材处理完成后即可下载；处理中或处理失败时服务端会拒绝下载。'
                : '下载通过同源 Cookie 鉴权，是否可下载由服务端判定'
            }}
          </p>
        </div>
      </aside>
    </div>
  </el-dialog>
</template>

<style scoped>
.preview {
  position: relative;
  display: grid;
  grid-template-columns: minmax(0, 1.58fr) minmax(300px, 0.92fr);
  height: min(82vh, 760px);
  min-height: 460px;
  background: #1f1a16;
  color: var(--ink);
  isolation: isolate;
}

.preview__close {
  position: absolute;
  top: 14px;
  right: 14px;
  z-index: 20;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 38px;
  height: 38px;
  border-radius: 50%;
  background: rgba(255, 252, 247, 0.94);
  color: var(--ink);
  border: 1px solid rgba(255, 255, 255, 0.7);
  box-shadow: 0 10px 24px -12px rgba(20, 14, 10, 0.6);
  transition:
    transform 0.22s var(--ease-out),
    background-color 0.2s ease;
}

.preview__close:hover {
  background: #fffdf9;
  transform: rotate(6deg) scale(1.04);
}

.preview__close .el-icon {
  font-size: 18px;
}

/* ---------------- 左侧舞台 ---------------- */

.preview__stage {
  position: relative;
  min-width: 0;
  overflow: hidden;
  background:
    radial-gradient(620px 420px at 50% 42%, rgba(198, 95, 62, 0.16), transparent 68%),
    radial-gradient(520px 420px at 90% 100%, rgba(126, 144, 114, 0.16), transparent 70%),
    linear-gradient(160deg, #26201b 0%, #1b1612 62%, #17130f 100%);
  display: flex;
  align-items: center;
  justify-content: center;
}

.preview__stage::before {
  content: '';
  position: absolute;
  inset: 0;
  background-image: radial-gradient(rgba(255, 246, 232, 0.09) 0.7px, transparent 0.7px);
  background-size: 20px 20px;
  opacity: 0.5;
  pointer-events: none;
}

.preview__counter {
  position: absolute;
  top: 18px;
  left: 20px;
  z-index: 4;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 30px;
  padding: 0 12px;
  border-radius: 999px;
  background: rgba(24, 18, 13, 0.56);
  border: 1px solid rgba(255, 247, 236, 0.16);
  color: rgba(255, 247, 236, 0.92);
  font-size: 11.5px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.04em;
  backdrop-filter: blur(10px);
  -webkit-backdrop-filter: blur(10px);
}

.preview__counter i {
  font-style: normal;
  opacity: 0.45;
}

.preview__media {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 26px;
}

.preview__image,
.preview__video {
  max-width: 100%;
  max-height: 100%;
  width: auto;
  height: auto;
  object-fit: contain;
  border-radius: 6px;
  box-shadow: 0 28px 70px -28px rgba(0, 0, 0, 0.72);
  background: transparent;
}

.preview__video {
  width: 100%;
  max-width: 100%;
  max-height: 100%;
  background: #0c0a08;
  outline: none;
}

.preview__video:focus-visible {
  outline: 2px solid var(--accent-soft);
  outline-offset: 3px;
}

.preview__fallback {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 6px;
  max-width: 320px;
  padding: 22px;
  color: #fff7ec;
}

.preview__fallback-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 48px;
  height: 48px;
  border-radius: 50%;
  background: rgba(255, 247, 236, 0.12);
  border: 1px solid rgba(255, 247, 236, 0.16);
  color: #ffe2c2;
  font-size: 20px;
  margin-bottom: 4px;
}

.preview__fallback-title {
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 0.02em;
}

.preview__fallback-desc {
  font-size: 12px;
  line-height: 1.7;
  color: rgba(255, 247, 236, 0.66);
}

.preview__fallback-btn {
  margin-top: 8px;
  padding: 8px 18px;
  border-radius: 999px;
  background: #fff3e3;
  color: var(--ink);
  font-size: 12.5px;
  font-weight: 600;
  transition:
    transform 0.2s var(--ease-out),
    background-color 0.2s ease;
}

.preview__fallback-btn:hover {
  background: #ffffff;
  transform: translateY(-1px);
}

.preview__process.is-failed .preview__fallback-icon {
  border-color: rgba(255, 185, 168, 0.34);
  background: rgba(221, 130, 115, 0.16);
  color: #ffc1b1;
}

.preview__process-spin {
  animation: spin 1.4s linear infinite;
}

@media (prefers-reduced-motion: reduce) {
  .preview__process-spin {
    animation: none;
  }
}

.preview__arrow {
  position: absolute;
  top: 50%;
  transform: translateY(-50%);
  z-index: 5;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 42px;
  height: 42px;
  border-radius: 50%;
  background: rgba(255, 252, 247, 0.9);
  color: var(--ink);
  border: 1px solid rgba(255, 255, 255, 0.6);
  box-shadow: 0 12px 28px -14px rgba(0, 0, 0, 0.7);
  backdrop-filter: blur(8px);
  -webkit-backdrop-filter: blur(8px);
  transition:
    transform 0.2s var(--ease-out),
    opacity 0.2s ease,
    background-color 0.2s ease;
}

.preview__arrow:hover:not(:disabled) {
  background: #ffffff;
  transform: translateY(-50%) scale(1.06);
}

.preview__arrow:disabled {
  opacity: 0.26;
  cursor: not-allowed;
}

.preview__arrow .el-icon {
  font-size: 17px;
}

.preview__arrow--prev {
  left: 14px;
}

.preview__arrow--next {
  right: 14px;
}

.preview__keys {
  position: absolute;
  bottom: 16px;
  left: 50%;
  transform: translateX(-50%);
  z-index: 4;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 10px;
  letter-spacing: 0.05em;
  color: rgba(255, 247, 236, 0.55);
  pointer-events: none;
}

.preview__keys kbd {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 4px;
  border-radius: 5px;
  border: 1px solid rgba(255, 247, 236, 0.24);
  background: rgba(255, 247, 236, 0.08);
  font-family: var(--font-mono);
  font-size: 9px;
  color: rgba(255, 247, 236, 0.8);
}

/* ---------------- 右侧信息面板 ---------------- */

.preview__panel {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  background:
    radial-gradient(360px 240px at 100% 0%, rgba(248, 231, 215, 0.8), transparent 72%),
    linear-gradient(180deg, #fffdf9 0%, #faf5ec 100%);
}

.preview__scroll {
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
  padding: 32px 30px 16px;
  scrollbar-gutter: stable;
}

.preview__eyebrow {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 9.5px;
  font-weight: 700;
  letter-spacing: 0.2em;
  color: var(--accent);
  text-transform: uppercase;
}

.preview__eyebrow-type {
  display: inline-flex;
  align-items: center;
  height: 20px;
  padding: 0 8px;
  border-radius: 999px;
  background: var(--accent-wash);
  color: var(--accent-strong);
  font-size: 10px;
  letter-spacing: 0.08em;
  font-weight: 600;
}

.preview__title {
  margin-top: 13px;
  font-family: var(--font-cn-display);
  font-size: clamp(25px, 2.4vw, 32px);
  font-weight: 700;
  line-height: 1.36;
  letter-spacing: 0.015em;
  color: var(--ink);
  overflow-wrap: anywhere;
}

.preview__desc {
  margin-top: 12px;
  color: var(--ink-soft);
  font-size: 13.5px;
  line-height: 1.9;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.preview__desc.is-empty {
  color: var(--muted-light);
  font-style: italic;
}

.preview__facts {
  margin-top: 24px;
  padding-top: 18px;
  border-top: 1px dashed var(--line-strong);
  display: flex;
  flex-direction: column;
  gap: 13px;
}

.fact {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  font-size: 12.5px;
  line-height: 1.6;
}

.fact dt {
  flex: 0 0 62px;
  padding-top: 3px;
  color: var(--muted);
  font-size: 11px;
  letter-spacing: 0.05em;
}

.fact dd {
  flex: 1;
  min-width: 0;
  color: var(--ink);
}

.fact__text {
  padding-top: 2px;
  overflow-wrap: anywhere;
}

.fact__muted {
  color: var(--muted-light);
  font-size: 11.5px;
}

.fact__filename {
  font-family: var(--font-mono);
  font-size: 11px;
  color: var(--ink-soft);
  word-break: break-all;
}

.owner-link {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  max-width: 100%;
  padding: 3px 9px 3px 3px;
  margin: -3px 0 -3px -3px;
  border-radius: 999px;
  border: 1px solid transparent;
  transition:
    background-color 0.2s ease,
    border-color 0.2s ease;
}

.owner-link:hover {
  background: rgba(255, 253, 249, 0.9);
  border-color: var(--line);
}

.owner-link__name {
  font-weight: 600;
  color: var(--ink);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 130px;
}

.owner-link__handle {
  font-family: var(--font-mono);
  font-size: 10.5px;
  color: var(--muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.preview-visibility {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  padding: 3px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
  border: 1px solid transparent;
}

.preview-visibility.tone-public {
  background: var(--sage-wash);
  color: #4f6d4d;
  border-color: rgba(94, 125, 93, 0.2);
}

.preview-visibility.tone-friends {
  background: var(--gold-wash);
  color: #8a6225;
  border-color: rgba(189, 146, 80, 0.26);
}

.preview-visibility.tone-private {
  background: var(--plum-wash);
  color: #6a4f5f;
  border-color: rgba(127, 102, 118, 0.22);
}

.preview-visibility__hint {
  font-weight: 400;
  opacity: 0.72;
  font-size: 10.5px;
}

.preview__footer {
  flex: none;
  padding: 16px 30px 22px;
  border-top: 1px solid var(--line);
  background: rgba(255, 252, 247, 0.72);
}

.preview__download {
  width: 100%;
  height: 48px;
  border-radius: 15px;
  font-size: 14px;
}

.preview__footer-note {
  margin-top: 9px;
  text-align: center;
  font-size: 10px;
  letter-spacing: 0.03em;
  color: var(--muted-light);
  line-height: 1.5;
}

/* ---------------- 响应式 ---------------- */

@media (max-width: 900px) {
  .preview {
    grid-template-columns: minmax(0, 1fr);
    grid-template-rows: auto minmax(0, 1fr);
    height: min(88vh, 820px);
    min-height: 0;
  }

  .preview__stage {
    height: 46vh;
    min-height: 220px;
    max-height: 460px;
  }

  .preview__media {
    padding: 14px;
  }

  .preview__scroll {
    padding: 20px 20px 12px;
  }

  .preview__panel {
    overflow: hidden;
  }

  .preview__footer {
    padding: 12px 20px 16px;
  }

  .preview__download {
    height: 44px;
  }

  .preview__keys {
    display: none;
  }

  .preview__arrow {
    width: 36px;
    height: 36px;
  }

  .preview__arrow--prev {
    left: 8px;
  }

  .preview__arrow--next {
    right: 8px;
  }
}

@media (max-width: 560px) {
  .preview {
    height: min(90dvh, 820px);
  }

  .preview__stage {
    height: 42vh;
    min-height: 200px;
  }

  .preview__counter {
    top: 12px;
    left: 12px;
    height: 26px;
    padding: 0 9px;
    font-size: 10.5px;
  }

  .preview__close {
    top: 10px;
    right: 10px;
    width: 34px;
    height: 34px;
  }

  .preview__title {
    font-size: 24px;
  }

  .preview__desc {
    font-size: 13px;
    line-height: 1.8;
  }

  .preview__facts {
    margin-top: 18px;
    padding-top: 14px;
    gap: 11px;
  }

  .fact {
    font-size: 12px;
  }

  .fact dt {
    flex-basis: 56px;
    font-size: 10.5px;
  }

  .owner-link__name {
    max-width: 110px;
  }

  .preview__footer-note {
    display: none;
  }
}
</style>
