<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import {
  CircleCheck,
  Refresh,
  UploadFilled,
  View,
  WarningFilled,
} from '@element-plus/icons-vue'
import { uploadManager } from '@/composables/useUploadManager'

/**
 * 第 4c 期 · 全局「后台上传」Dock（App.vue 在普通用户前台全局挂载）。
 * 读取 uploadManager 单例：开始上传后把弹窗最小化，Dock 接管进度显示，切路由 / 浏览不受影响。
 *  - 上传中：正在后台上传 N / M · XX% + 进度条；不提供取消，只可收起为小 pill / 查看详情；
 *  - 上传成功但服务端处理中：上传成功，正在处理 N 件（稍后可见）；
 *  - 全部完成：上传完成 · N 件；有失败：N 件上传失败（保留重试 / 关闭确认，不静默丢）；
 *  - 不阻塞页面点击 / 滚动（容器 pointer-events: none，仅面板自身可交互）。
 */
const {
  dockVisible,
  uploadState,
  uploading,
  overallPercent,
  runDone,
  runTargetIds,
  processingSuccessItems,
  failedItems,
  successItems,
  openDialog,
  retryFailed,
  closeDock,
} = uploadManager

const collapsed = ref(false)

const processingCount = computed(() => processingSuccessItems.value.length)
const failedCount = computed(() => failedItems.value.length)
const successCount = computed(() => successItems.value.length)

// 新一轮上传 / 出现失败时自动展开，保证重试入口可发现；其余情况保留用户折叠选择
watch(uploadState, (next, prev) => {
  if (next === 'uploading' && prev !== 'uploading') collapsed.value = false
  if (next === 'failed' && prev !== 'failed') collapsed.value = false
})

const titleText = computed(() => {
  if (uploadState.value === 'uploading') {
    return `正在后台上传 ${runDone.value} / ${runTargetIds.value.length} · ${overallPercent.value}%`
  }
  if (uploadState.value === 'processing') {
    return `上传成功，正在处理 ${processingCount.value} 件（稍后可见）`
  }
  if (uploadState.value === 'failed') {
    return successCount.value > 0
      ? `上传完成 · ${successCount.value} 件，${failedCount.value} 件上传失败`
      : `${failedCount.value} 件上传失败`
  }
  if (uploadState.value === 'done') return `上传完成 · ${successCount.value} 件`
  return ''
})

const pillText = computed(() => {
  if (uploadState.value === 'uploading') return `上传中 ${overallPercent.value}%`
  if (uploadState.value === 'processing') return `处理中 ${processingCount.value} 件`
  if (uploadState.value === 'failed') return `上传失败 ${failedCount.value} 件`
  return `上传完成 · ${successCount.value} 件`
})

const noteText = computed(() => {
  if (uploadState.value === 'uploading') {
    return '上传在后台继续，可关闭窗口继续浏览；请勿刷新或关闭标签页（会中断本次上传）。'
  }
  if (uploadState.value === 'processing') {
    return '上传已完成；压缩 / 转码在服务端后台继续，稍后回到主页即可看到。'
  }
  if (uploadState.value === 'failed') {
    return '失败项已保留；可点「重试」或「查看」打开上传面板逐项处理。'
  }
  return '全部处理完成。可点「查看」核对，点「完成」关闭并整理本次上传。'
})
</script>

<template>
  <div
    v-if="dockVisible"
    class="upload-dock"
    :class="[`is-${uploadState}`, { 'is-collapsed': collapsed }]"
    :data-upload-state="uploadState"
    :data-uploading="uploading ? 'true' : 'false'"
    aria-live="polite"
  >
    <!-- 折叠后的小 pill：仍显示进度 / 状态，点击展开 -->
    <button
      v-if="collapsed"
      type="button"
      class="upload-dock__toggle"
      :aria-label="`展开后台上传面板：${pillText}`"
      :title="`${pillText} · 点击展开`"
      @click="collapsed = false"
    >
      <span class="upload-dock__pill-icon" aria-hidden="true">
        <span v-if="uploading" class="upload-dock__spinner"></span>
        <el-icon v-else-if="uploadState === 'failed'"><WarningFilled /></el-icon>
        <el-icon v-else-if="uploadState === 'done'"><CircleCheck /></el-icon>
        <el-icon v-else><UploadFilled /></el-icon>
      </span>
      <span class="upload-dock__pill-text">{{ pillText }}</span>
      <span v-if="uploading" class="upload-dock__pill-bar" aria-hidden="true">
        <i :style="{ width: `${Math.max(overallPercent, 4)}%` }"></i>
      </span>
    </button>

    <section
      v-else
      class="upload-dock__panel"
      role="region"
      aria-label="后台上传"
    >
      <header class="upload-dock__head">
        <span class="upload-dock__icon" aria-hidden="true">
          <span v-if="uploading" class="upload-dock__spinner"></span>
          <el-icon v-else-if="uploadState === 'failed'"><WarningFilled /></el-icon>
          <el-icon v-else-if="uploadState === 'done'"><CircleCheck /></el-icon>
          <el-icon v-else><UploadFilled /></el-icon>
        </span>
        <div class="upload-dock__headtext">
          <p class="upload-dock__eyebrow">UPLOAD CENTER · 后台上传</p>
          <p class="upload-dock__title" role="status">{{ titleText }}</p>
        </div>
        <button
          type="button"
          class="upload-dock__collapse"
          aria-label="收起后台上传面板"
          title="收起为小条（不会中断上传）"
          @click="collapsed = true"
        >
          收起
        </button>
      </header>

      <div
        v-if="uploading"
        class="upload-dock__progress"
        role="progressbar"
        aria-label="后台上传整体进度"
        aria-valuemin="0"
        aria-valuemax="100"
        :aria-valuenow="overallPercent"
      >
        <span
          class="upload-dock__progress-fill"
          :style="{ width: `${Math.max(overallPercent, 2)}%` }"
        ></span>
      </div>

      <p class="upload-dock__note">{{ noteText }}</p>

      <div class="upload-dock__actions">
        <button type="button" class="upload-dock__btn upload-dock__open" @click="openDialog">
          <el-icon><View /></el-icon>
          查看
        </button>
        <button
          v-if="uploadState === 'failed'"
          type="button"
          class="upload-dock__btn upload-dock__retry"
          :disabled="uploading"
          @click="retryFailed"
        >
          <el-icon><Refresh /></el-icon>
          重试
        </button>
        <button
          v-if="!uploading"
          type="button"
          class="upload-dock__btn upload-dock__close"
          @click="closeDock"
        >
          {{ uploadState === 'failed' ? '关闭' : '完成' }}
        </button>
      </div>
    </section>
  </div>
</template>

<style scoped>
.upload-dock {
  position: fixed;
  right: 22px;
  bottom: max(22px, env(safe-area-inset-bottom));
  z-index: 1500;
  width: min(372px, calc(100vw - 24px));
  pointer-events: none;
  color: var(--ink);
  font-family: var(--font-sans);
}

.upload-dock > * {
  pointer-events: auto;
}

/* Dock 出现时给页面底部留出空间，避免遮住最后的内容 / 按钮 */
:global(body:has(.upload-dock) .site-main) {
  padding-bottom: 150px;
}

/* ---------------- 展开面板 ---------------- */

.upload-dock__panel {
  display: flex;
  flex-direction: column;
  gap: 9px;
  padding: 13px 14px 12px;
  border-radius: 20px;
  border: 1px solid rgba(255, 255, 255, 0.86);
  background:
    radial-gradient(260px 150px at 100% 0%, rgba(242, 211, 196, 0.66), transparent 72%),
    linear-gradient(165deg, rgba(255, 253, 249, 0.98) 0%, rgba(250, 244, 235, 0.98) 100%);
  box-shadow:
    0 26px 56px -26px rgba(81, 54, 32, 0.55),
    0 4px 14px rgba(81, 54, 32, 0.08),
    inset 0 1px 0 rgba(255, 255, 255, 0.85);
  backdrop-filter: blur(16px);
  -webkit-backdrop-filter: blur(16px);
  animation: upload-dock-in 0.28s var(--ease-out) both;
}

.upload-dock__head {
  display: flex;
  align-items: flex-start;
  gap: 9px;
  min-width: 0;
}

.upload-dock__icon {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  border-radius: 11px;
  background: var(--accent-wash);
  border: 1px solid rgba(198, 95, 62, 0.22);
  color: var(--accent-strong);
  font-size: 17px;
}

.upload-dock.is-failed .upload-dock__icon {
  background: var(--danger-wash, #fbe9e6);
  border-color: rgba(182, 74, 60, 0.28);
  color: var(--danger-strong, #b64a3c);
}

.upload-dock.is-done .upload-dock__icon,
.upload-dock.is-processing .upload-dock__icon {
  background: #edf4e8;
  border-color: rgba(94, 125, 93, 0.24);
  color: #4f6d4d;
}

.upload-dock__headtext {
  flex: 1;
  min-width: 0;
}

.upload-dock__eyebrow {
  font-family: var(--font-mono);
  font-size: 8.5px;
  font-weight: 600;
  letter-spacing: 0.15em;
  color: var(--accent);
  line-height: 1.5;
}

.upload-dock__title {
  margin-top: 2px;
  font-size: 13px;
  font-weight: 700;
  line-height: 1.5;
  letter-spacing: 0.005em;
  color: var(--ink);
  overflow-wrap: anywhere;
}

.upload-dock__collapse {
  flex: none;
  height: 26px;
  padding: 0 9px;
  border-radius: 999px;
  border: 1px solid var(--line, #e7dacb);
  background: rgba(255, 253, 249, 0.7);
  color: var(--muted);
  font-size: 10px;
  font-weight: 600;
  transition:
    background-color 0.2s ease,
    color 0.2s ease,
    border-color 0.2s ease;
}

.upload-dock__collapse:hover {
  background: #fffdf9;
  border-color: rgba(198, 95, 62, 0.34);
  color: var(--accent-strong);
}

.upload-dock__progress {
  position: relative;
  width: 100%;
  height: 7px;
  border-radius: 999px;
  background: rgba(198, 95, 62, 0.12);
  overflow: hidden;
}

.upload-dock__progress-fill {
  display: block;
  height: 100%;
  min-width: 4px;
  border-radius: inherit;
  background: linear-gradient(90deg, #e5a184 0%, var(--accent) 55%, var(--accent-strong) 100%);
  transition: width 0.35s var(--ease-out, cubic-bezier(0.22, 1, 0.36, 1));
}

.upload-dock__note {
  font-size: 10px;
  line-height: 1.65;
  color: var(--muted);
  overflow-wrap: anywhere;
}

.upload-dock__actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 6px;
  padding-top: 2px;
}

.upload-dock__btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  height: 30px;
  padding: 0 12px;
  border-radius: 999px;
  border: 1px solid var(--line, #e7dacb);
  background: rgba(255, 253, 249, 0.8);
  color: var(--ink-soft);
  font-size: 11px;
  font-weight: 600;
  transition:
    background-color 0.2s ease,
    border-color 0.2s ease,
    color 0.2s ease,
    transform 0.2s var(--ease-out, cubic-bezier(0.22, 1, 0.36, 1));
}

.upload-dock__btn .el-icon {
  font-size: 12px;
}

.upload-dock__btn:hover:not(:disabled) {
  transform: translateY(-1px);
  background: #fffdf9;
  border-color: rgba(198, 95, 62, 0.34);
  color: var(--accent-strong);
}

.upload-dock__btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.upload-dock__open {
  border-color: transparent;
  background: linear-gradient(135deg, #d97956 0%, var(--accent) 55%, var(--accent-strong) 100%);
  color: #fff9f2;
  box-shadow: 0 10px 20px -12px rgba(169, 74, 46, 0.72);
}

.upload-dock__open:hover:not(:disabled) {
  background: linear-gradient(135deg, #e18765 0%, #cf6c49 55%, #b55234 100%);
  color: #fffdf9;
}

.upload-dock.is-failed .upload-dock__retry {
  border-color: rgba(182, 74, 60, 0.32);
  background: #fdf1ee;
  color: var(--danger-strong, #b64a3c);
}

.upload-dock__close {
  color: var(--muted);
}

/* ---------------- 折叠 pill ---------------- */

.upload-dock__toggle {
  position: relative;
  display: flex;
  align-items: center;
  gap: 7px;
  margin-left: auto;
  max-width: 100%;
  min-height: 44px;
  padding: 8px 14px 8px 9px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.86);
  background:
    linear-gradient(160deg, rgba(255, 253, 249, 0.98) 0%, rgba(248, 240, 228, 0.98) 100%);
  box-shadow:
    0 18px 38px -20px rgba(81, 54, 32, 0.58),
    0 2px 8px rgba(81, 54, 32, 0.08);
  color: var(--ink);
  font-size: 11.5px;
  font-weight: 700;
  overflow: hidden;
  animation: upload-dock-in 0.24s var(--ease-out, cubic-bezier(0.22, 1, 0.36, 1)) both;
}

.upload-dock__toggle:hover {
  border-color: rgba(198, 95, 62, 0.36);
}

.upload-dock__pill-icon {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border-radius: 50%;
  background: var(--accent-wash);
  color: var(--accent-strong);
  font-size: 15px;
}

.upload-dock.is-failed .upload-dock__pill-icon {
  background: #fbe9e6;
  color: var(--danger-strong, #b64a3c);
}

.upload-dock.is-done .upload-dock__pill-icon,
.upload-dock.is-processing .upload-dock__pill-icon {
  background: #edf4e8;
  color: #4f6d4d;
}

.upload-dock__pill-text {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.upload-dock__pill-bar {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 3px;
  background: rgba(198, 95, 62, 0.14);
}

.upload-dock__pill-bar i {
  display: block;
  height: 100%;
  background: linear-gradient(90deg, #e5a184, var(--accent));
  transition: width 0.35s var(--ease-out, cubic-bezier(0.22, 1, 0.36, 1));
}

.upload-dock__spinner {
  width: 15px;
  height: 15px;
  border-radius: 50%;
  border: 2px solid rgba(198, 95, 62, 0.24);
  border-top-color: var(--accent);
  animation: spin 0.9s linear infinite;
  display: inline-block;
}

@keyframes upload-dock-in {
  from {
    opacity: 0;
    transform: translateY(10px) scale(0.985);
  }
  to {
    opacity: 1;
    transform: translateY(0) scale(1);
  }
}

@media (max-width: 760px) {
  .upload-dock {
    left: 10px;
    right: 10px;
    bottom: max(10px, env(safe-area-inset-bottom));
    width: auto;
  }

  :global(body:has(.upload-dock) .site-main) {
    padding-bottom: 170px;
  }

  .upload-dock__panel {
    padding: 11px 12px 10px;
    border-radius: 17px;
  }

  .upload-dock__title {
    font-size: 12.5px;
  }

  .upload-dock__note {
    font-size: 9.5px;
  }

  .upload-dock__btn {
    height: 32px;
    padding: 0 13px;
    font-size: 11.5px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .upload-dock__panel,
  .upload-dock__toggle {
    animation: none;
  }

  .upload-dock__spinner {
    animation-duration: 1.8s;
  }

  .upload-dock__progress-fill,
  .upload-dock__pill-bar i,
  .upload-dock__btn {
    transition: none;
  }
}
</style>
