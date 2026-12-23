<script setup lang="ts">
import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  CircleCheck,
  CircleClose,
  Close,
  Files,
  Plus,
  Refresh,
  UploadFilled,
  VideoPlay,
  WarningFilled,
} from '@element-plus/icons-vue'
import { formatFileSize } from '@/utils/format'
import { MEDIA_TYPE_LABEL } from '@/utils/media'
import {
  PLAYBACK_HINT,
  UPLOAD_CONCURRENCY,
  uploadManager,
} from '@/composables/useUploadManager'
import EmptyState from './EmptyState.vue'
import VisibilityPicker from './VisibilityPicker.vue'

/**
 * 第 4c 期 · UploadDialog 变为上传会话的纯 UI 视图。
 *
 * 会话 / 队列 / items / 进度 / 执行循环全部在模块级 `uploadManager`（App.vue 全局挂载）：
 *  - 开始上传后：X / Esc / 关闭 / 「后台运行」只是隐藏弹窗（最小化），上传继续；
 *  - 再次从 Dock「查看」或点「上传作品」打开的是当前会话，不重置（已清理后才开新会话）；
 *  - 只有“不在上传且有失败项”时沿用失败丢弃确认；上传中关闭不弹确认；
 *  - 关闭弹窗不会 revoke 预览 objectURL；点「完成」/ 清空 / 丢弃 / 关闭 Dock 时才清理。
 */
const {
  visible,
  rules,
  rulesLoading,
  rulesError,
  items,
  uploading,
  runTargetIds,
  maxCount,
  remainingSlots,
  extSummary,
  limitSummary,
  accept,
  pendingItems,
  failedItems,
  successItems,
  canAddFiles,
  primaryDisabled,
  primaryLabel,
  startHint,
  hasBlockingHint,
  overallPercent,
  runDone,
  loadRules,
  addFiles,
  openDialog,
  requestClose,
  clearAll,
  itemLocked,
  canRemove,
  setItemVisibility,
  removeItem,
  statusLabel,
  isItemProcessing,
  successNotice,
  handlePrimary,
  retrySingle,
} = uploadManager

/* ------------------------------ 仅弹窗本地 UI 状态 ------------------------------ */

const dragActive = ref(false)
const fileInput = ref<HTMLInputElement | null>(null)
let dragDepth = 0

watch(visible, (open) => {
  if (!open) {
    dragActive.value = false
    dragDepth = 0
  }
})

function openFilePicker(): void {
  if (!canAddFiles.value) return
  if (remainingSlots.value <= 0) {
    ElMessage.warning(`一次最多上传 ${maxCount.value} 个文件，已达到数量上限`)
    return
  }
  fileInput.value?.click()
}

function onFileInputChange(event: Event): void {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files ?? [])
  input.value = ''
  addFiles(files)
}

function onDragEnter(event: DragEvent): void {
  if (!canAddFiles.value) return
  event.preventDefault()
  dragDepth += 1
  dragActive.value = true
}

function onDragOver(event: DragEvent): void {
  if (!canAddFiles.value) return
  event.preventDefault()
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'copy'
}

function onDragLeave(event: DragEvent): void {
  event.preventDefault()
  dragDepth = Math.max(0, dragDepth - 1)
  if (dragDepth === 0) dragActive.value = false
}

function onDrop(event: DragEvent): void {
  event.preventDefault()
  dragDepth = 0
  dragActive.value = false
  if (!canAddFiles.value) return
  const files = Array.from(event.dataTransfer?.files ?? [])
  addFiles(files)
}

/**
 * el-dialog 的 visible 变化：
 *  - true（罕见，由外部直接触发）→ openDialog 继续当前会话；
 *  - false 由 handleBeforeClose / minimize / discardSession 驱动，不在这里重置任何会话状态。
 */
function handleDialogVisible(value: boolean): void {
  if (value) openDialog()
}

/** X / Esc：上传中=最小化；不在上传且有失败项=失败丢弃确认；仅成功/处理中=最小化；仅待上传=丢弃 */
async function handleBeforeClose(done: () => void): Promise<void> {
  const shouldClose = await requestClose()
  if (shouldClose) done()
}

/** 底栏「关闭 / 稍后再说 / 后台运行」：上传中直接最小化（不弹确认、不中断） */
function handleSecondary(): void {
  void requestClose()
}

function handleClearAll(): void {
  dragActive.value = false
  dragDepth = 0
  clearAll()
}

/** @closed：仅清理本地拖拽 UI；会话在 manager 中，不因隐藏弹窗而清空 */
function handleClosed(): void {
  dragActive.value = false
  dragDepth = 0
}
</script>


<template>
  <el-dialog
    :model-value="visible"
    class="app-dialog upload-dialog"
    width="min(960px, 96vw)"
    append-to-body
    destroy-on-close
    :close-on-click-modal="false"
    :close-on-press-escape="true"
    :before-close="handleBeforeClose"
    @update:model-value="handleDialogVisible"
    @closed="handleClosed"
  >
    <template #header>
      <div class="dialog-heading upload-heading">
        <p class="dialog-eyebrow">ADD NEW MEMORIES</p>
        <h2 class="dialog-title">添一份新的拾光</h2>
        <p class="dialog-sub">
          一次最多 <strong>{{ maxCount }}</strong> 个文件；逐条选择可见范围并补上标题与描述。上传后可在后台继续，关闭窗口不影响上传（请勿刷新 / 关闭标签页）。
        </p>
      </div>
    </template>

    <div class="upload-body">
      <!-- 规则加载中 -->
      <div v-if="rulesLoading && !rules" class="upload-rules-state" role="status" aria-live="polite">
        <span class="big-spinner" aria-hidden="true"></span>
        <p class="upload-rules-state__title">正在读取上传规则…</p>
        <p class="upload-rules-state__sub">马上就好，请稍候</p>
      </div>

      <!-- 规则加载失败 -->
      <div v-else-if="rulesError && !rules" class="upload-rules-state is-error">
        <EmptyState compact variant="error" title="上传规则暂时没拿到" :description="rulesError">
          <el-button type="primary" :icon="Refresh" @click="loadRules">重新加载</el-button>
        </EmptyState>
      </div>

      <template v-else-if="rules">
        <input
          ref="fileInput"
          class="sr-only"
          type="file"
          multiple
          :accept="accept"
          tabindex="-1"
          aria-hidden="true"
          @change="onFileInputChange"
        />

        <!-- 空列表：大拖拽区 -->
        <div
          v-if="items.length === 0"
          class="dropzone dropzone--hero"
          :class="{ 'is-drag': dragActive, 'is-disabled': !canAddFiles }"
          role="button"
          :tabindex="canAddFiles ? 0 : -1"
          :aria-disabled="!canAddFiles"
          aria-label="选择或拖入照片与视频"
          @click="openFilePicker"
          @keydown.enter.prevent="openFilePicker"
          @keydown.space.prevent="openFilePicker"
          @dragenter.prevent="onDragEnter"
          @dragover.prevent="onDragOver"
          @dragleave.prevent="onDragLeave"
          @drop.prevent="onDrop"
        >
          <span class="dropzone__icon" aria-hidden="true">
            <el-icon><UploadFilled /></el-icon>
          </span>
          <p class="dropzone__title">
            {{ dragActive ? '松手，把这份日常放进来' : '把照片或视频拖到这里' }}
          </p>
          <p class="dropzone__sub">或点击选择文件 · 支持一次多选</p>
          <span class="dropzone__cta">选择文件</span>
          <ul class="dropzone__rules">
            <li>{{ extSummary }}</li>
            <li>{{ limitSummary }}</li>
            <li>{{ PLAYBACK_HINT }}</li>
            <li>单次最多 {{ maxCount }} 个</li>
            <li>逐条设置可见范围</li>
          </ul>
        </div>

        <!-- 有文件：工具条 + 列表 -->
        <template v-else>
          <div class="upload-toolbar">
            <div class="upload-toolbar__info">
              <span class="upload-count">
                已选 <strong>{{ items.length }}</strong> / {{ maxCount }} 个文件
              </span>
              <span class="upload-toolbar__tip">
                原图 / 原视频上传 · {{ PLAYBACK_HINT }} · 待上传与失败项可移除
              </span>
            </div>
            <el-button
              class="btn-soft"
              size="small"
              :icon="Plus"
              :disabled="!canAddFiles || remainingSlots <= 0"
              @click="openFilePicker"
            >
              {{ remainingSlots > 0 ? '继续添加' : '已达数量上限' }}
            </el-button>
          </div>

          <div
            class="upload-list"
            :class="{ 'is-drag': dragActive }"
            @dragenter.prevent="onDragEnter"
            @dragover.prevent="onDragOver"
            @dragleave.prevent="onDragLeave"
            @drop.prevent="onDrop"
          >
            <div v-if="dragActive" class="upload-list__dropmask" aria-hidden="true">
              松手即可添加文件
            </div>

            <article
              v-for="item in items"
              :key="item.uid"
              class="upload-item"
              :class="[`is-${item.status}`, { 'has-validation-error': Boolean(item.validationError) }]"
            >
              <div class="upload-item__top">
                <div
                  class="upload-item__thumb"
                  :class="`is-${item.mediaType ? item.mediaType.toLowerCase() : 'unknown'}`"
                >
                  <img
                    v-if="item.previewUrl && item.mediaType === 'IMAGE'"
                    :src="item.previewUrl"
                    alt=""
                    loading="lazy"
                  />
                  <el-icon v-else-if="item.mediaType === 'VIDEO'"><VideoPlay /></el-icon>
                  <el-icon v-else><Files /></el-icon>
                </div>

                <div class="upload-item__summary">
                  <div class="upload-item__name-row">
                    <p class="upload-item__name" :title="item.name">{{ item.name }}</p>
                    <span class="item-type-pill" :class="`is-${item.mediaType ? item.mediaType.toLowerCase() : 'unknown'}`">
                      {{ item.mediaType ? MEDIA_TYPE_LABEL[item.mediaType] : '未知类型' }}
                    </span>
                  </div>
                  <p class="upload-item__meta">
                    {{ formatFileSize(item.size) }}
                    <template v-if="item.mediaType === 'VIDEO'"> · 视频文件</template>
                    <template v-else-if="item.mediaType === 'IMAGE'"> · 图片文件</template>
                  </p>
                  <p v-if="item.validationError" class="upload-item__validation" role="alert">
                    <el-icon><WarningFilled /></el-icon>
                    <span>{{ item.validationError }}</span>
                  </p>
                </div>

                <div class="upload-item__side">
                  <span class="item-status" :class="`is-${item.status}`">
                    <span
                      v-if="item.status === 'uploading' || isItemProcessing(item)"
                      class="mini-spinner"
                      aria-hidden="true"
                    ></span>
                    <el-icon v-else-if="item.status === 'success'"><CircleCheck /></el-icon>
                    <el-icon v-else-if="item.status === 'failed'"><CircleClose /></el-icon>
                    {{ statusLabel(item) }}
                  </span>
                  <button
                    v-if="canRemove(item)"
                    type="button"
                    class="icon-btn upload-item__remove"
                    :disabled="uploading"
                    :aria-label="`移除 ${item.name}`"
                    title="移除"
                    @click="removeItem(item)"
                  >
                    <el-icon><Close /></el-icon>
                  </button>
                </div>
              </div>

              <div v-if="!item.validationError" class="upload-item__fields">
                <div class="field-block">
                  <span class="field-block__label">标题</span>
                  <el-input
                    v-model="item.title"
                    :disabled="itemLocked(item)"
                    placeholder="留空则使用原文件名"
                    :maxlength="100"
                    :aria-label="`标题：${item.name}`"
                  />
                </div>
                <div class="field-block">
                  <span class="field-block__label">描述 <em>选填</em></span>
                  <el-input
                    v-model="item.description"
                    :disabled="itemLocked(item)"
                    placeholder="给这一刻补一句心情"
                    :maxlength="500"
                    :aria-label="`描述：${item.name}`"
                  />
                </div>
                <div class="field-block field-block--visibility">
                  <span class="field-block__label">
                    可见范围
                    <em :class="{ 'is-required': !item.visibility }">
                      {{ item.visibility ? '必选' : '* 请选择' }}
                    </em>
                  </span>
                  <VisibilityPicker
                    compact
                    :model-value="item.visibility"
                    :disabled="itemLocked(item)"
                    :aria-label="`可见范围：${item.name}`"
                    @update:model-value="setItemVisibility(item, $event)"
                  />
                </div>
              </div>

              <!-- 上传进度 -->
              <div v-if="item.status === 'uploading'" class="upload-progress">
                <div
                  class="upload-progress__track"
                  role="progressbar"
                  :aria-label="`${item.name} 上传进度`"
                  aria-valuemin="0"
                  aria-valuemax="100"
                  :aria-valuenow="item.progress"
                >
                  <span :style="{ width: `${Math.max(item.progress, 3)}%` }"></span>
                </div>
                <span class="upload-progress__num">{{ item.progress }}%</span>
              </div>

              <!-- 第 4 期：上传成功但仍在后台处理（非 READY） -->
              <div v-if="isItemProcessing(item)" class="upload-item__processing" role="status">
                <span class="mini-spinner" aria-hidden="true"></span>
                <span class="upload-item__processing-text">{{ successNotice(item) }}</span>
              </div>

              <!-- 失败信息 + 单项重试 -->
              <div v-if="item.status === 'failed'" class="upload-item__failure" role="alert">
                <el-icon><WarningFilled /></el-icon>
                <span class="upload-item__failure-text">{{ item.errorMessage || '上传失败，请稍后重试' }}</span>
                <button
                  type="button"
                  class="retry-link"
                  :disabled="uploading"
                  @click="retrySingle(item)"
                >
                  重试
                </button>
              </div>
            </article>
          </div>
        </template>
      </template>
    </div>

    <template #footer>
      <div v-if="rules" class="upload-footer">
        <div class="upload-footer__summary">
          <template v-if="uploading">
            <div class="overall-progress">
              <div
                class="overall-progress__track"
                role="progressbar"
                aria-label="整体上传进度"
                aria-valuemin="0"
                aria-valuemax="100"
                :aria-valuenow="overallPercent"
              >
                <span :style="{ width: `${Math.max(overallPercent, 2)}%` }"></span>
              </div>
              <span class="overall-progress__text">
                正在上传 {{ runDone }} / {{ runTargetIds.length }} · {{ overallPercent }}%
              </span>
            </div>
            <p class="upload-footer__hint" role="status" aria-live="polite">
              可点「后台运行」或关闭窗口继续浏览，上传会在后台继续（请勿刷新 / 关闭标签页）；一次最多同时上传 {{ UPLOAD_CONCURRENCY }} 个
            </p>
          </template>
          <template v-else>
            <p class="upload-footer__stats">
              <span>已选 <strong>{{ items.length }}</strong></span>
              <i aria-hidden="true">·</i>
              <span>待上传 <strong>{{ pendingItems.length }}</strong></span>
              <i aria-hidden="true">·</i>
              <span class="is-success">成功 <strong>{{ successItems.length }}</strong></span>
              <i aria-hidden="true">·</i>
              <span class="is-failed">失败 <strong>{{ failedItems.length }}</strong></span>
            </p>
            <p
              v-if="startHint"
              class="upload-footer__hint"
              :class="{ 'is-warn': hasBlockingHint }"
              role="status"
              aria-live="polite"
            >
              {{ startHint }}
            </p>
          </template>
        </div>

        <div class="upload-footer__actions">
          <el-button
            class="btn-ghost upload-footer__clear"
            :disabled="uploading || items.length === 0"
            @click="handleClearAll"
          >
            清空
          </el-button>
          <el-button
            class="btn-soft upload-minimize-btn"
            :title="uploading ? '上传会在后台继续，可关闭窗口继续浏览' : undefined"
            @click="handleSecondary"
          >
            {{ uploading ? '后台运行' : failedItems.length > 0 ? '稍后再说' : '关闭' }}
          </el-button>
          <el-button
            class="upload-footer__primary"
            type="primary"
            :loading="uploading"
            :disabled="primaryDisabled"
            @click="handlePrimary"
          >
            {{ primaryLabel }}
          </el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.upload-heading strong {
  color: var(--accent-strong);
  font-weight: 700;
}

.upload-body {
  min-height: 220px;
}

/* ---------------- 规则加载 / 错误 ---------------- */

.upload-rules-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: 280px;
  text-align: center;
  padding: 30px 16px 36px;
}

.big-spinner {
  width: 34px;
  height: 34px;
  border-radius: 50%;
  border: 3px solid rgba(198, 95, 62, 0.18);
  border-top-color: var(--accent);
  animation: spin 0.85s linear infinite;
  margin-bottom: 10px;
}

.upload-rules-state__title {
  font-size: 15px;
  font-weight: 600;
  color: var(--ink);
}

.upload-rules-state__sub {
  font-size: 12px;
  color: var(--muted);
}

/* ---------------- 拖拽区 ---------------- */

.dropzone {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  border-radius: 22px;
  border: 1.5px dashed rgba(150, 112, 82, 0.42);
  background:
    radial-gradient(360px 200px at 50% 0%, rgba(251, 236, 228, 0.85), transparent 70%),
    rgba(255, 253, 249, 0.62);
  transition:
    border-color 0.24s ease,
    background-color 0.24s ease,
    transform 0.24s var(--ease-out),
    box-shadow 0.24s ease;
  cursor: pointer;
  outline: none;
}

.dropzone--hero {
  padding: 28px 22px 24px;
  min-height: 328px;
}

.dropzone:hover,
.dropzone:focus-visible {
  border-color: rgba(198, 95, 62, 0.62);
  background-color: rgba(255, 253, 249, 0.86);
  box-shadow: inset 0 0 0 1px rgba(198, 95, 62, 0.14);
}

.dropzone:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 3px;
}

.dropzone.is-drag {
  border-color: var(--accent);
  border-style: solid;
  background-color: #fff7f0;
  transform: scale(0.995);
  box-shadow:
    inset 0 0 0 1px rgba(198, 95, 62, 0.3),
    0 18px 36px -24px rgba(169, 74, 46, 0.5);
}

.dropzone.is-disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.dropzone__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 58px;
  height: 58px;
  border-radius: 50%;
  background: linear-gradient(150deg, #fbeadf, #f5d8c6);
  color: var(--accent);
  font-size: 26px;
  box-shadow:
    inset 0 1px 0 rgba(255, 255, 255, 0.8),
    0 10px 22px -16px rgba(169, 74, 46, 0.5);
  margin-bottom: 12px;
}

.dropzone__title {
  font-family: var(--font-display);
  font-size: 19px;
  font-weight: 700;
  color: var(--ink);
  letter-spacing: 0.01em;
  line-height: 1.4;
}

.dropzone__sub {
  margin-top: 4px;
  font-size: 12px;
  color: var(--muted);
  letter-spacing: 0.02em;
}

.dropzone__cta {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 38px;
  padding: 0 20px;
  margin-top: 13px;
  border-radius: 999px;
  font-size: 13px;
  font-weight: 600;
  color: #fff9f2;
  background: linear-gradient(135deg, #d37a55 0%, #c65f3e 55%, #b65233 100%);
  box-shadow: 0 10px 22px -12px rgba(169, 74, 46, 0.75);
  transition:
    transform 0.2s var(--ease-out),
    box-shadow 0.2s ease;
}

.dropzone:hover .dropzone__cta {
  transform: translateY(-1px);
  box-shadow: 0 14px 26px -12px rgba(169, 74, 46, 0.85);
}

.dropzone__rules {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 6px;
  margin-top: 17px;
  max-width: 620px;
}

.dropzone__rules li {
  padding: 4px 10px;
  border-radius: 999px;
  background: rgba(255, 253, 249, 0.86);
  border: 1px solid var(--line);
  color: var(--muted);
  font-size: 10.5px;
  line-height: 1.5;
  letter-spacing: 0.02em;
}

/* ---------------- 工具条与列表 ---------------- */

.upload-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 11px;
}

.upload-toolbar__info {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 4px 10px;
  min-width: 0;
}

.upload-count {
  font-size: 12.5px;
  color: var(--ink-soft);
}

.upload-count strong {
  color: var(--accent-strong);
  font-size: 15px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.upload-toolbar__tip {
  font-size: 11px;
  color: var(--muted-light);
}

.upload-list {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding-bottom: 4px;
  border-radius: 18px;
  transition: box-shadow 0.2s ease;
}

.upload-list.is-drag {
  box-shadow: 0 0 0 2px var(--accent);
}

.upload-list__dropmask {
  position: absolute;
  inset: 0;
  z-index: 6;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 18px;
  background: rgba(255, 247, 240, 0.88);
  border: 1.5px dashed var(--accent);
  color: var(--accent-strong);
  font-size: 14px;
  font-weight: 600;
  letter-spacing: 0.04em;
  backdrop-filter: blur(4px);
  -webkit-backdrop-filter: blur(4px);
  pointer-events: none;
}

.upload-item {
  padding: 12px 13px 12px;
  border-radius: 19px;
  background: rgba(255, 253, 249, 0.82);
  border: 1px solid var(--line);
  box-shadow: 0 8px 22px -22px rgba(60, 42, 24, 0.5);
  transition:
    border-color 0.24s ease,
    background-color 0.24s ease,
    box-shadow 0.24s ease;
}

.upload-item.is-uploading {
  border-color: rgba(198, 95, 62, 0.36);
  background: rgba(255, 252, 248, 0.96);
  box-shadow: 0 14px 30px -26px rgba(169, 74, 46, 0.55);
}

.upload-item.is-success {
  border-color: rgba(94, 127, 93, 0.28);
  background: rgba(251, 253, 248, 0.9);
}

.upload-item.is-failed {
  border-color: rgba(182, 74, 60, 0.32);
  background: rgba(255, 251, 249, 0.96);
}

.upload-item.has-validation-error {
  border-color: rgba(182, 74, 60, 0.28);
  background: rgba(253, 248, 245, 0.9);
}

.upload-item__top {
  display: flex;
  align-items: flex-start;
  gap: 11px;
}

.upload-item__thumb {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 52px;
  height: 58px;
  border-radius: 12px;
  overflow: hidden;
  background: var(--paper-deep);
  color: var(--muted);
  font-size: 20px;
  box-shadow: inset 0 0 0 1px rgba(74, 54, 38, 0.06);
}

.upload-item__thumb img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.upload-item__thumb.is-video {
  background: linear-gradient(150deg, #e9ddd0, #d9c6b4);
  color: #6b5141;
}

.upload-item__thumb.is-image {
  background: linear-gradient(150deg, #f1e2d2, #ead4c0);
}

.upload-item__thumb.is-unknown {
  background: var(--danger-wash);
  color: var(--danger);
}

.upload-item__summary {
  flex: 1;
  min-width: 0;
  padding-top: 1px;
}

.upload-item__name-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 8px;
}

.upload-item__name {
  flex: 0 1 auto;
  min-width: 0;
  max-width: 100%;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ink);
  line-height: 1.45;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.item-type-pill {
  display: inline-flex;
  align-items: center;
  height: 20px;
  padding: 0 8px;
  border-radius: 999px;
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.04em;
  flex: none;
}

.item-type-pill.is-image {
  background: var(--sage-wash);
  color: #4f6d4d;
}

.item-type-pill.is-video {
  background: var(--gold-wash);
  color: #8a6225;
}

.item-type-pill.is-unknown {
  background: var(--danger-wash);
  color: var(--danger);
}

.upload-item__meta {
  margin-top: 2px;
  font-size: 11px;
  color: var(--muted);
  line-height: 1.5;
  font-variant-numeric: tabular-nums;
}

.upload-item__validation {
  display: flex;
  align-items: flex-start;
  gap: 5px;
  margin-top: 6px;
  padding: 6px 9px;
  border-radius: 9px;
  background: var(--danger-wash);
  color: var(--danger-strong);
  font-size: 11.5px;
  line-height: 1.55;
  overflow-wrap: anywhere;
}

.upload-item__validation .el-icon {
  flex: none;
  margin-top: 2px;
  font-size: 12px;
}

.upload-item__side {
  flex: none;
  display: flex;
  align-items: center;
  gap: 2px;
}

.item-status {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 24px;
  padding: 0 9px;
  border-radius: 999px;
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.02em;
  white-space: nowrap;
}

.item-status .el-icon {
  font-size: 12px;
}

.item-status.is-pending {
  color: var(--muted);
  background: rgba(74, 54, 38, 0.06);
}

.item-status.is-uploading {
  color: var(--accent-strong);
  background: var(--accent-wash);
}

.item-status.is-success {
  color: #4c6c4a;
  background: var(--success-wash);
}

.item-status.is-failed {
  color: var(--danger);
  background: var(--danger-wash);
}

.mini-spinner {
  width: 11px;
  height: 11px;
  border-radius: 50%;
  border: 1.6px solid currentColor;
  border-top-color: transparent;
  animation: spin 0.8s linear infinite;
  display: inline-block;
  flex: none;
}

.upload-item__remove {
  width: 30px;
  height: 30px;
}

.upload-item__remove .el-icon {
  font-size: 14px;
}

/* 条目表单 */
.upload-item__fields {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.35fr);
  gap: 10px 12px;
  margin-top: 11px;
  padding-top: 11px;
  border-top: 1px dashed var(--line);
}

.field-block {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.field-block--visibility {
  grid-column: 1 / -1;
  max-width: 430px;
}

.field-block__label {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: var(--muted);
  line-height: 1.4;
}

.field-block__label em {
  font-style: normal;
  font-weight: 500;
  font-size: 10px;
  color: var(--muted-light);
}

.field-block__label em.is-required {
  color: var(--accent-strong);
  font-weight: 600;
}

/* 覆盖 Element 输入高度，使上传条目更紧凑 */
.upload-item :deep(.el-input) {
  --el-input-height: 40px;
}

.upload-item :deep(.el-input__inner) {
  height: 38px;
  line-height: 38px;
  font-size: 13px;
}

.upload-item :deep(.el-input__wrapper) {
  border-radius: 11px;
  padding: 1px 11px;
}

.upload-item :deep(.el-input.is-disabled .el-input__wrapper) {
  background-color: rgba(244, 239, 232, 0.72);
}

.upload-item :deep(.visibility-option) {
  padding: 7px 5px;
  border-radius: 10px;
}

.upload-item :deep(.visibility-option__label) {
  font-size: 12px;
}

/* 上传进度 */
.upload-progress {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 11px;
}

.upload-progress__track {
  flex: 1;
  height: 6px;
  border-radius: 999px;
  background: rgba(198, 95, 62, 0.14);
  overflow: hidden;
}

.upload-progress__track span {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #e19a77, var(--accent));
  transition: width 0.28s ease;
  position: relative;
  overflow: hidden;
}

.upload-progress__track span::after {
  content: '';
  position: absolute;
  inset: 0;
  background: linear-gradient(
    90deg,
    rgba(255, 255, 255, 0) 0%,
    rgba(255, 255, 255, 0.4) 50%,
    rgba(255, 255, 255, 0) 100%
  );
  animation: upload-sheen 1.4s linear infinite;
}

@keyframes upload-sheen {
  from {
    transform: translateX(-100%);
  }
  to {
    transform: translateX(100%);
  }
}

.upload-progress__num {
  flex: none;
  min-width: 34px;
  text-align: right;
  font-size: 11px;
  font-weight: 600;
  color: var(--accent-strong);
  font-variant-numeric: tabular-nums;
}

/* 失败信息 */
.upload-item__failure {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin-top: 10px;
  padding: 8px 10px;
  border-radius: 10px;
  background: var(--danger-wash);
  color: var(--danger-strong);
  font-size: 11.5px;
  line-height: 1.55;
}

.upload-item__failure > .el-icon {
  flex: none;
  margin-top: 2px;
  font-size: 13px;
}

.upload-item__failure-text {
  flex: 1;
  min-width: 0;
  overflow-wrap: anywhere;
}

/* 第 4 期：上传成功、后台压缩 / 转码中 */
.upload-item__processing {
  display: flex;
  align-items: center;
  gap: 7px;
  margin-top: 10px;
  padding: 8px 10px;
  border-radius: 10px;
  border: 1px dashed rgba(198, 95, 62, 0.28);
  background: rgba(251, 236, 228, 0.72);
  color: var(--accent-strong);
  font-size: 11.5px;
  line-height: 1.55;
}

.upload-item__processing .mini-spinner {
  flex: none;
  width: 12px;
  height: 12px;
  color: var(--accent);
}

.upload-item__processing-text {
  flex: 1;
  min-width: 0;
  overflow-wrap: anywhere;
}

.retry-link {
  flex: none;
  padding: 1px 9px;
  border-radius: 999px;
  background: rgba(255, 253, 249, 0.9);
  border: 1px solid rgba(182, 74, 60, 0.3);
  color: var(--danger-strong);
  font-size: 11px;
  font-weight: 600;
  line-height: 1.7;
  transition:
    background-color 0.2s ease,
    border-color 0.2s ease;
}

.retry-link:hover:not(:disabled) {
  background: #fffdf9;
  border-color: var(--danger);
}

.retry-link:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

/* ---------------- 底部栏 ---------------- */

.upload-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
}

.upload-footer__summary {
  flex: 1 1 260px;
  min-width: 0;
  /* Element 的 el-dialog__footer 默认 text-align: right，会继承到提示文字上 */
  text-align: left;
}

.upload-footer__stats {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 7px;
  font-size: 11.5px;
  color: var(--muted);
  line-height: 1.6;
}

.upload-footer__stats strong {
  color: var(--ink);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.upload-footer__stats i {
  font-style: normal;
  color: var(--muted-light);
}

.upload-footer__stats .is-success strong {
  color: var(--success);
}

.upload-footer__stats .is-failed strong {
  color: var(--danger);
}

.upload-footer__hint {
  margin-top: 3px;
  font-size: 11px;
  line-height: 1.55;
  color: var(--muted);
  letter-spacing: 0.01em;
}

.upload-footer__hint.is-warn {
  color: var(--accent-strong);
  font-weight: 500;
}

.overall-progress {
  display: flex;
  align-items: center;
  gap: 10px;
}

.overall-progress__track {
  flex: 1;
  max-width: 260px;
  height: 6px;
  border-radius: 999px;
  background: rgba(198, 95, 62, 0.14);
  overflow: hidden;
}

.overall-progress__track span {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #e19a77, var(--accent));
  transition: width 0.3s ease;
}

.overall-progress__text {
  flex: none;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--accent-strong);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.upload-footer__actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  flex: none;
}

.upload-footer__actions .el-button {
  min-width: 78px;
}

.upload-footer__primary {
  min-width: 124px !important;
}

.upload-footer__clear {
  color: var(--muted);
}

/* ---------------- 响应式 ---------------- */

@media (max-width: 640px) {
  .dropzone--hero {
    padding: 22px 14px 18px;
    min-height: 300px;
    border-radius: 18px;
  }

  .dropzone__icon {
    width: 50px;
    height: 50px;
    font-size: 22px;
    margin-bottom: 10px;
  }

  .dropzone__title {
    font-size: 17px;
  }

  .dropzone__rules {
    gap: 5px;
    margin-top: 13px;
  }

  .dropzone__rules li {
    font-size: 10px;
    padding: 3px 8px;
  }

  .upload-toolbar {
    align-items: flex-start;
  }

  .upload-toolbar__tip {
    display: none;
  }

  .upload-item {
    padding: 10px 10px 11px;
    border-radius: 16px;
  }

  .upload-item__top {
    gap: 8px;
  }

  .upload-item__thumb {
    width: 44px;
    height: 50px;
    border-radius: 10px;
    font-size: 18px;
  }

  .upload-item__side {
    flex-direction: column-reverse;
    align-items: flex-end;
    gap: 0;
  }

  .upload-item__name {
    font-size: 12.5px;
    max-width: calc(100vw - 190px);
  }

  .upload-item__fields {
    grid-template-columns: minmax(0, 1fr);
    gap: 9px;
    margin-top: 9px;
    padding-top: 9px;
  }

  .field-block--visibility {
    max-width: none;
  }

  .upload-footer {
    flex-direction: column;
    align-items: stretch;
    gap: 10px;
  }

  .upload-footer__summary {
    flex: none;
  }

  .upload-footer__actions {
    display: grid;
    grid-template-columns: auto 1fr 1.35fr;
    gap: 6px;
  }

  .upload-footer__actions .el-button {
    min-width: 0;
    padding: 0 8px;
    height: 42px;
    font-size: 13px;
    margin: 0;
  }

  .upload-footer__clear {
    padding: 0 10px !important;
  }

  .upload-footer__primary {
    min-width: 0 !important;
  }

  .overall-progress__track {
    max-width: none;
  }
}
</style>
