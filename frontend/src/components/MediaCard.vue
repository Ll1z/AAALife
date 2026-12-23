<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import {
  ArrowDown,
  Check,
  Delete,
  Download,
  EditPen,
  Refresh,
  VideoPlay,
  View,
  WarningFilled,
} from '@element-plus/icons-vue'
import type { MediaVO, Visibility } from '@/types/api'
import {
  MEDIA_TYPE_LABEL,
  VISIBILITY_OPTIONS,
  isMediaReady,
  mediaProcessLabel,
  mediaProcessStatus,
  visibilityMeta,
} from '@/utils/media'
import { formatDateDot, formatFileSize } from '@/utils/format'
import VisibilityIcon from './VisibilityIcon.vue'

const props = withDefaults(
  defineProps<{
    media: MediaVO
    /** 仅本人主页为 true；控制编辑 / 删除 / 改权限等入口（最终权限由后端判定） */
    isSelf?: boolean
    /** 该素材正在执行改权限 / 删除等操作，禁用交互、显示忙碌态 */
    busy?: boolean
  }>(),
  { isSelf: false, busy: false },
)

const emit = defineEmits<{
  (event: 'preview', media: MediaVO): void
  (event: 'download', media: MediaVO): void
  (event: 'edit', media: MediaVO): void
  (event: 'delete', media: MediaVO): void
  (event: 'visibility-change', media: MediaVO, visibility: Visibility): void
}>()

const isVideo = computed(() => props.media.mediaType === 'VIDEO')
const typeLabel = computed(() => MEDIA_TYPE_LABEL[props.media.mediaType] ?? '素材')
const currentVisibility = computed(() => visibilityMeta(props.media.visibility) ?? VISIBILITY_OPTIONS[0]!)

/* ---------------------- 第 4 期 · 异步处理状态 ---------------------- */

/** 旧后端 / legacy 无 processStatus 时按 READY 处理，保持旧行为 */
const processStatus = computed(() => mediaProcessStatus(props.media))
const isReady = computed(() => isMediaReady(props.media))
const isFailed = computed(() => processStatus.value === 'FAILED')
const processLabel = computed(() => mediaProcessLabel(processStatus.value))
/** 处理中（PENDING / PROCESSING）不可预览 / 播放 / 下载；FAILED 同样不可用，但可编辑 / 删除 */
const previewDisabled = computed(() => props.busy || !isReady.value)
const processHint = computed(() => {
  if (isFailed.value) return '可删除后重新上传'
  return isVideo.value ? '正在转码，稍后可见' : '正在压缩，稍后可见'
})

/* ---------------------- 第 4b 期 · 封面 / 静态占位（卡片绝不加载视频流） ---------------------- */

/**
 * 卡片只加载封面：
 *  - READY 且 coverUrl 非空（图片 / 视频）：用 cover 图（lazy），不请求 stream；
 *  - READY 图片无 cover（旧图）：保持旧逻辑，用 streamUrl 作为缩略图；
 *  - READY 视频无 cover（旧视频 id17/id18）：静态占位 + 播放图标，绝不渲染 <video> / 不请求 stream。
 * 卡片内已彻底移除 <video>、首帧 seek 与悬停自动播放；只有点击打开 PreviewDialog 才请求 streamUrl。
 */
const mediaFailed = ref(false)
const reloadTick = ref(0)

const hasCover = computed(() => isReady.value && Boolean(props.media.coverUrl))
const useStreamImage = computed(() => isReady.value && !isVideo.value && !hasCover.value)

/** 重试时附加无意义 query 以绕过浏览器失败缓存；不携带 token（仍走 Cookie） */
const visualSrc = computed(() => {
  const base = hasCover.value ? props.media.coverUrl || '' : props.media.streamUrl
  if (!base || reloadTick.value === 0) return base
  const separator = base.includes('?') ? '&' : '?'
  return `${base}${separator}_retry=${reloadTick.value}`
})

/** 供 E2E / 调试：cover | image-stream | video-placeholder | processing | failed */
const cardVisual = computed(() => {
  if (!isReady.value) return isFailed.value ? 'failed' : 'processing'
  if (hasCover.value) return 'cover'
  if (isVideo.value) return 'video-placeholder'
  return 'image-stream'
})

/** 视频仅在有封面时显示居中播放徽标；无封面时由静态占位自身展示图标 + 说明 */
const showPlayBadge = computed(
  () => isVideo.value && isReady.value && hasCover.value && !mediaFailed.value,
)

const failedLabel = computed(() => {
  if (hasCover.value) return '封面暂时没有加载出来'
  return isVideo.value ? '视频暂时没有加载出来' : '照片预览暂时没有加载出来'
})

watch(
  () => [props.media.id, props.media.coverUrl, props.media.streamUrl, processStatus.value] as const,
  () => {
    mediaFailed.value = false
    reloadTick.value = 0
  },
)

function retryLoad(): void {
  // 变更 key + 追加 _retry 参数：封面或旧图片 stream 会以全新元素重新加载
  mediaFailed.value = false
  reloadTick.value += 1
}

function handlePreview(): void {
  // 非 READY（处理中 / 处理失败）禁止预览、播放；状态由覆盖层说明
  if (!isReady.value) return
  // 预览弹窗里才会创建 <video> 并请求 streamUrl（新视频为 720p 流畅播放版）
  emit('preview', props.media)
}

function handleDownload(): void {
  // 非 READY 下载会被后端 40930 / 40931 拒绝，前端直接禁用入口
  if (!isReady.value) return
  emit('download', props.media)
}

function handleVisibilityCommand(command: string | number | object): void {
  const value = command as Visibility
  if (!props.isSelf || props.busy || value === props.media.visibility) return
  emit('visibility-change', props.media, value)
}
</script>

<template>
  <article
    class="media-card"
    :class="{ 'is-busy': busy, 'is-processing': !isReady, 'is-failed': isFailed }"
    :aria-label="`${typeLabel}：${media.title}`"
    :data-process-status="processStatus"
    :data-media-id="media.id"
  >
    <div class="media-card__stage" :data-card-visual="cardVisual">
      <!-- 封面优先（图片 + 视频）；旧图片无 cover 回退 streamUrl；非 READY 不加载任何媒体 -->
      <img
        v-if="isReady && (hasCover || useStreamImage)"
        :key="`visual-${media.id}-${reloadTick}`"
        class="media-card__visual"
        :class="{ 'media-card__cover': hasCover }"
        :src="visualSrc"
        :alt="media.title || (isVideo ? '视频封面' : media.originalName || '照片')"
        loading="lazy"
        decoding="async"
        @error="mediaFailed = true"
      />

      <!-- 旧视频（无 cover）：静态占位 + 播放图标，绝不请求 stream / 不渲染 <video> -->
      <div v-else-if="isReady && isVideo" class="media-card__video-placeholder" aria-hidden="true">
        <span class="media-card__video-icon">
          <el-icon><VideoPlay /></el-icon>
        </span>
        <span class="media-card__video-text">点击预览视频</span>
      </div>

      <!-- 覆盖整块封面的预览点击层（独立 button，避免嵌套交互元素） -->
      <button
        type="button"
        class="media-card__hit"
        :aria-label="`预览${typeLabel}：${media.title}`"
        :disabled="previewDisabled"
        :title="isReady ? undefined : processLabel"
        @click="handlePreview"
      ></button>

      <!-- 第 4 期 · 异步处理状态覆盖层（仅非 READY 出现；READY 卡片保持既有视觉不变） -->
      <div
        v-if="!isReady"
        class="media-process"
        :class="isFailed ? 'is-failed' : 'is-processing'"
        role="status"
      >
        <span v-if="isFailed" class="media-process__icon" aria-hidden="true">
          <el-icon><WarningFilled /></el-icon>
        </span>
        <span v-else class="media-process__spinner" aria-hidden="true"></span>
        <p class="media-process__title">{{ isFailed ? '处理失败' : '处理中…' }}</p>
        <p class="media-process__desc">{{ processHint }}</p>
        <p v-if="isFailed" class="media-process__extra">这份素材暂时无法预览 / 下载，可删除后重新上传</p>
      </div>

      <!-- 顶部玻璃徽标 -->
      <div class="media-card__badges">
        <el-dropdown
          v-if="isSelf"
          trigger="click"
          placement="bottom-start"
          popper-class="app-dropdown visibility-dropdown"
          :disabled="busy"
          @command="handleVisibilityCommand"
        >
          <button
            type="button"
            class="visibility-chip"
            :class="[`tone-${currentVisibility.tone}`, { 'is-busy': busy }]"
            :disabled="busy"
            :aria-label="`可见范围：${currentVisibility.label}，点击快速修改`"
          >
            <span v-if="busy" class="mini-spinner" aria-hidden="true"></span>
            <VisibilityIcon v-else :type="media.visibility" :size="13" />
            <span>{{ currentVisibility.label }}</span>
            <el-icon class="visibility-chip__caret"><ArrowDown /></el-icon>
          </button>
          <template #dropdown>
            <el-dropdown-menu>
              <li class="visibility-menu__title" role="presentation">谁可以看见这份拾光</li>
              <el-dropdown-item
                v-for="option in VISIBILITY_OPTIONS"
                :key="option.value"
                :command="option.value"
                :class="{ 'is-active': option.value === media.visibility }"
              >
                <VisibilityIcon :type="option.value" :size="15" />
                <span class="visibility-menu__label">{{ option.label }}</span>
                <span class="visibility-menu__hint">{{ option.hint }}</span>
                <el-icon v-if="option.value === media.visibility" class="visibility-menu__check">
                  <Check />
                </el-icon>
              </el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>

      <span class="media-card__type type-chip">
        <el-icon v-if="isVideo"><VideoPlay /></el-icon>
        <el-icon v-else><View /></el-icon>
        {{ typeLabel }}
      </span>

      <!-- 视频播放标识（仅 READY + 有封面时显示；无封面静态占位自带图标） -->
      <span v-if="showPlayBadge" class="play-badge" aria-hidden="true">
        <el-icon><VideoPlay /></el-icon>
      </span>

      <!-- 封面 / 旧图片加载失败兜底（视频无封面不会触发；不请求 stream） -->
      <div v-if="mediaFailed" class="media-fallback">
        <el-icon class="media-fallback__icon"><Refresh /></el-icon>
        <p>{{ failedLabel }}</p>
        <button type="button" class="media-fallback__btn" :disabled="busy" @click="retryLoad">
          重新加载
        </button>
      </div>
    </div>

    <div class="media-card__body">
      <h3 class="media-card__title" :title="media.title">{{ media.title }}</h3>
      <p class="media-card__meta">
        <span>{{ formatDateDot(media.createdAt) }}</span>
        <span class="media-card__dot" aria-hidden="true">·</span>
        <span>{{ formatFileSize(media.fileSize) }}</span>
      </p>

      <div class="media-card__actions">
        <button
          type="button"
          class="icon-btn"
          :disabled="previewDisabled"
          :aria-label="`预览 ${media.title}`"
          :title="isReady ? '预览' : isFailed ? '处理失败，暂不可预览' : '处理中，暂不可预览'"
          @click="handlePreview"
        >
          <el-icon><View /></el-icon>
        </button>
        <button
          type="button"
          class="icon-btn"
          :disabled="previewDisabled"
          :aria-label="`下载 ${media.originalName || media.title}`"
          :title="isReady ? '下载原文件' : isFailed ? '处理失败，暂不可下载' : '处理中，暂不可下载'"
          @click="handleDownload"
        >
          <el-icon><Download /></el-icon>
        </button>

        <template v-if="isSelf">
          <span class="media-card__divider" aria-hidden="true"></span>
          <button
            type="button"
            class="icon-btn"
            :disabled="busy"
            :aria-label="`编辑 ${media.title}`"
            title="编辑标题 / 描述 / 可见范围"
            @click="emit('edit', media)"
          >
            <el-icon><EditPen /></el-icon>
          </button>
          <button
            type="button"
            class="icon-btn icon-btn--danger"
            :disabled="busy"
            :aria-label="`删除 ${media.title}`"
            title="删除"
            @click="emit('delete', media)"
          >
            <el-icon><Delete /></el-icon>
          </button>
        </template>
      </div>
    </div>
  </article>
</template>

<style scoped>
.media-card {
  position: relative;
  display: flex;
  flex-direction: column;
  padding: 9px 9px 6px;
  border-radius: 24px;
  background: rgba(255, 253, 249, 0.84);
  border: 1px solid rgba(255, 255, 255, 0.72);
  box-shadow:
    0 10px 26px -20px rgba(81, 54, 32, 0.35),
    0 1px 2px rgba(81, 54, 32, 0.035);
  transition:
    transform 0.36s var(--ease-out),
    box-shadow 0.36s ease,
    border-color 0.3s ease;
}

.media-card:hover {
  transform: translateY(-5px);
  border-color: rgba(255, 255, 255, 0.95);
  box-shadow:
    0 28px 54px -26px rgba(81, 54, 32, 0.45),
    0 4px 12px rgba(81, 54, 32, 0.05);
}

.media-card.is-busy {
  opacity: 0.86;
}

.media-card__stage {
  position: relative;
  aspect-ratio: 4 / 5;
  border-radius: 17px;
  overflow: hidden;
  background: linear-gradient(145deg, #efe2d2 0%, #e5d3c0 100%);
  isolation: isolate;
}

.media-card__visual {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  object-fit: cover;
  z-index: 0;
  transition: transform 0.9s var(--ease-out);
  background: transparent;
}

.media-card:hover .media-card__visual {
  transform: scale(1.04);
}

/* 第 4b 期：无封面旧视频的静态占位（不请求 stream / 不渲染 <video>） */
.media-card__video-placeholder {
  position: absolute;
  inset: 0;
  z-index: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  background:
    radial-gradient(240px 180px at 50% 36%, rgba(255, 252, 247, 0.58), transparent 74%),
    linear-gradient(145deg, #e5d4bf 0%, #d3bca0 100%);
}

.media-card__video-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 58px;
  height: 58px;
  padding-left: 2px;
  border-radius: 50%;
  background: rgba(255, 252, 247, 0.88);
  border: 1px solid rgba(255, 255, 255, 0.72);
  box-shadow:
    0 14px 28px -16px rgba(40, 26, 14, 0.55),
    inset 0 1px 0 rgba(255, 255, 255, 0.8);
  color: var(--ink);
  font-size: 25px;
}

.media-card__video-icon .el-icon {
  font-size: 25px;
}

.media-card__video-text {
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.06em;
  color: #6b5137;
}

.media-card__stage::after {
  content: '';
  position: absolute;
  inset: 0;
  z-index: 1;
  pointer-events: none;
  background: linear-gradient(
    180deg,
    rgba(27, 19, 13, 0.22) 0%,
    rgba(27, 19, 13, 0) 24%,
    rgba(27, 19, 13, 0) 74%,
    rgba(27, 19, 13, 0.24) 100%
  );
}

.media-card__hit {
  position: absolute;
  inset: 0;
  z-index: 2;
  width: 100%;
  height: 100%;
  border-radius: inherit;
  cursor: zoom-in;
}

.media-card__hit:focus-visible {
  outline: none;
  box-shadow: inset 0 0 0 3px rgba(255, 252, 247, 0.95);
}

.media-card__hit:disabled {
  cursor: default;
}

/* ---------------- 第 4 期 · 处理中 / 处理失败覆盖层 ---------------- */

.media-process {
  position: absolute;
  inset: 0;
  z-index: 2;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 20px 16px;
  text-align: center;
  pointer-events: none;
  background:
    radial-gradient(240px 180px at 50% 38%, rgba(255, 252, 247, 0.7), transparent 74%),
    linear-gradient(155deg, #f4ecde 0%, #eadcc8 100%);
  color: var(--ink-soft);
}

.media-process.is-failed {
  background:
    radial-gradient(240px 180px at 50% 38%, rgba(255, 248, 245, 0.72), transparent 74%),
    linear-gradient(155deg, #f4e7e0 0%, #ecd8cd 100%);
}

.media-process__spinner {
  width: 30px;
  height: 30px;
  border-radius: 50%;
  border: 2.5px solid rgba(198, 95, 62, 0.22);
  border-top-color: var(--accent);
  animation: spin 0.9s linear infinite;
}

.media-process__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 44px;
  height: 44px;
  border-radius: 50%;
  border: 1px solid rgba(198, 95, 62, 0.28);
  background: rgba(255, 252, 247, 0.72);
  color: var(--accent-strong);
  font-size: 22px;
}

.media-process__title {
  font-family: var(--font-sans);
  font-size: 14px;
  font-weight: 700;
  letter-spacing: 0.02em;
  color: var(--ink);
}

.media-process.is-failed .media-process__title {
  color: #9c4a2e;
}

.media-process__desc {
  font-size: 11px;
  line-height: 1.6;
  color: var(--muted);
}

.media-process__extra {
  max-width: 190px;
  margin-top: 1px;
  font-size: 10px;
  line-height: 1.65;
  color: var(--muted-light);
}

.media-card.is-processing:hover {
  transform: none;
}

.media-card.is-processing .media-card__stage::after {
  opacity: 0.35;
}

.media-card__badges {
  position: absolute;
  top: 9px;
  left: 9px;
  z-index: 4;
  display: flex;
  align-items: center;
  gap: 6px;
  max-width: calc(100% - 18px);
}

.media-card__type {
  position: absolute;
  top: 9px;
  right: 9px;
  z-index: 3;
  pointer-events: none;
}

.type-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 25px;
  padding: 0 9px;
  border-radius: 999px;
  background: rgba(255, 252, 247, 0.86);
  color: var(--ink-soft);
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.04em;
  box-shadow: 0 4px 12px -8px rgba(30, 20, 12, 0.5);
  backdrop-filter: blur(10px);
  -webkit-backdrop-filter: blur(10px);
}

.type-chip .el-icon {
  font-size: 11px;
}

:deep(.visibility-chip) {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 25px;
  padding: 0 8px;
  border-radius: 999px;
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.03em;
  border: 1px solid transparent;
  backdrop-filter: blur(10px);
  -webkit-backdrop-filter: blur(10px);
  box-shadow: 0 4px 12px -8px rgba(30, 20, 12, 0.5);
  transition:
    background-color 0.2s ease,
    transform 0.2s var(--ease-out),
    box-shadow 0.2s ease;
}

.visibility-chip:hover:not(:disabled) {
  transform: translateY(-1px);
  box-shadow: 0 8px 16px -8px rgba(30, 20, 12, 0.45);
}

.visibility-chip:disabled {
  cursor: default;
}

.visibility-chip.tone-public {
  background: rgba(238, 244, 232, 0.94);
  color: #4f6d4d;
  border-color: rgba(94, 125, 93, 0.24);
}

.visibility-chip.tone-friends {
  background: rgba(251, 241, 222, 0.95);
  color: #8a6225;
  border-color: rgba(189, 146, 80, 0.3);
}

.visibility-chip.tone-private {
  background: rgba(244, 235, 241, 0.95);
  color: #6a4f5f;
  border-color: rgba(127, 102, 118, 0.26);
}

.visibility-chip__caret {
  font-size: 9px;
  opacity: 0.7;
  margin-left: -1px;
}

.mini-spinner {
  width: 11px;
  height: 11px;
  border-radius: 50%;
  border: 1.6px solid currentColor;
  border-top-color: transparent;
  animation: spin 0.8s linear infinite;
  display: inline-block;
}

.play-badge {
  position: absolute;
  left: 50%;
  top: 50%;
  transform: translate(-50%, -50%);
  z-index: 3;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 52px;
  height: 52px;
  border-radius: 50%;
  color: var(--ink);
  background: rgba(255, 252, 247, 0.86);
  border: 1px solid rgba(255, 255, 255, 0.7);
  box-shadow:
    0 14px 30px -14px rgba(24, 16, 10, 0.65),
    inset 0 1px 0 rgba(255, 255, 255, 0.8);
  backdrop-filter: blur(10px);
  -webkit-backdrop-filter: blur(10px);
  pointer-events: none;
  transition:
    opacity 0.3s ease,
    transform 0.35s var(--ease-spring);
}

.play-badge .el-icon {
  font-size: 23px;
  margin-left: 2px;
}

.media-fallback {
  position: absolute;
  inset: 0;
  z-index: 5;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 7px;
  padding: 14px;
  text-align: center;
  background: linear-gradient(160deg, rgba(250, 245, 237, 0.97) 0%, rgba(241, 231, 218, 0.97) 100%);
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.55;
}

.media-fallback__icon {
  font-size: 22px;
  color: var(--accent);
  opacity: 0.8;
}

.media-fallback__btn {
  margin-top: 2px;
  padding: 5px 12px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--accent-strong);
  background: var(--accent-wash);
  border: 1px solid rgba(198, 95, 62, 0.22);
  transition: background-color 0.2s ease;
}

.media-fallback__btn:hover {
  background: #f7dfd2;
}

.media-card__body {
  padding: 11px 7px 2px;
}

.media-card__title {
  font-family: var(--font-sans);
  font-size: 14px;
  font-weight: 600;
  line-height: 1.5;
  letter-spacing: 0.005em;
  color: var(--ink);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  min-height: 3em;
  overflow-wrap: anywhere;
}

.media-card__meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 3px;
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.5;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.01em;
}

.media-card__dot {
  color: var(--muted-light);
}

.media-card__actions {
  display: flex;
  align-items: center;
  gap: 1px;
  margin-top: 8px;
  padding-top: 6px;
  border-top: 1px dashed var(--line);
}

.media-card__actions .icon-btn {
  width: 33px;
  height: 33px;
}

.media-card__actions .icon-btn .el-icon {
  font-size: 16px;
}

.media-card__divider {
  width: 1px;
  height: 14px;
  margin: 0 5px;
  background: var(--line);
  flex: none;
}

/* ---------------- 响应式 ---------------- */

@media (max-width: 760px) {
  .media-card {
    padding: 6px 6px 4px;
    border-radius: 18px;
  }

  .media-card:hover {
    transform: none;
  }

  .media-card__stage {
    border-radius: 13px;
  }

  .media-card__badges {
    top: 6px;
    left: 6px;
    gap: 4px;
  }

  .media-card__type {
    top: 6px;
    right: 6px;
  }

  .type-chip {
    height: 22px;
    padding: 0 7px;
    font-size: 9.5px;
  }

  :deep(.visibility-chip) {
    height: 22px;
    padding: 0 6px;
    font-size: 9.5px;
    gap: 3px;
  }

  .play-badge {
    width: 42px;
    height: 42px;
  }

  .play-badge .el-icon {
    font-size: 19px;
  }

  .media-card__video-icon {
    width: 46px;
    height: 46px;
    font-size: 20px;
  }

  .media-card__video-icon .el-icon {
    font-size: 20px;
  }

  .media-card__body {
    padding: 8px 4px 2px;
  }

  .media-card__title {
    font-size: 13px;
    line-height: 1.45;
    min-height: 2.9em;
  }

  .media-card__meta {
    font-size: 10.5px;
    gap: 3px;
    margin-top: 2px;
  }

  .media-card__actions {
    margin-top: 5px;
    padding-top: 4px;
  }

  .media-card__actions .icon-btn {
    width: 29px;
    height: 29px;
  }

  .media-card__actions .icon-btn .el-icon {
    font-size: 14.5px;
  }

  .media-card__divider {
    margin: 0 3px;
  }
}

@media (max-width: 360px) {
  .media-card__actions .icon-btn {
    width: 27px;
    height: 27px;
  }
}
</style>
