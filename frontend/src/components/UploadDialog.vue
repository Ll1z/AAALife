<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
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
import type { MediaProcessStatus, MediaType, UploadRules, Visibility } from '@/types/api'
import { getUploadRules, uploadMedia } from '@/api/media'
import { toApiError } from '@/api/http'
import { defaultMediaTitle, formatFileSize, getExtension } from '@/utils/format'
import {
  MEDIA_TYPE_LABEL,
  mediaProcessErrorMessage,
  mediaTypeFromExtension,
  normalizeProcessStatus,
} from '@/utils/media'
import EmptyState from './EmptyState.vue'
import VisibilityPicker from './VisibilityPicker.vue'

type UploadStatus = 'pending' | 'uploading' | 'success' | 'failed'

interface UploadItem {
  uid: string
  file: File
  name: string
  size: number
  mediaType: MediaType | null
  /** 仅图片生成本地 objectURL 作为缩略图；关闭/移除时必须 revoke */
  previewUrl: string | null
  title: string
  description: string
  visibility: Visibility | ''
  /** 前端预校验错误（空文件 / 扩展名 / 大小）；非空时不允许上传 */
  validationError: string
  status: UploadStatus
  progress: number
  errorMessage: string
  /** 第 4 期：上传成功后服务端返回的处理状态；旧后端 / legacy 缺省按 READY */
  processStatus: MediaProcessStatus | null
}

const props = defineProps<{ modelValue: boolean }>()

const emit = defineEmits<{
  (event: 'update:modelValue', value: boolean): void
  /** 一轮上传结束且至少成功一个：通知父级刷新素材列表 */
  (event: 'uploaded'): void
}>()

const DEFAULT_IMAGE_EXTS = ['jpg', 'jpeg', 'png', 'gif', 'webp']
// 第 4b 期：默认视频扩展名 / accept 增加 mov（正常仍以 /api/meta/upload-rules 返回为准）
const DEFAULT_VIDEO_EXTS = ['mp4', 'webm', 'mov']
const DEFAULT_ACCEPT =
  'image/jpeg,image/png,image/gif,image/webp,video/mp4,video/webm,video/quicktime'
const PLAYBACK_HINT = '视频默认提供 720p 流畅播放版，高清版可下载'
const FALLBACK_MAX_BATCH = 20
const UPLOAD_CONCURRENCY = 2

/* ------------------------------ 状态 ------------------------------ */

const rules = ref<UploadRules | null>(null)
const rulesLoading = ref(false)
const rulesError = ref('')
let rulesSeq = 0

const items = ref<UploadItem[]>([])
const uploading = ref(false)
const dragActive = ref(false)
let dragDepth = 0

const fileInput = ref<HTMLInputElement | null>(null)
/** 当前这一轮上传包含的条目 uid（用于统计整体进度） */
const runTargetIds = ref<string[]>([])

let destroyed = false

const maxCount = computed(() => {
  const value = rules.value?.maxBatchCount ?? FALLBACK_MAX_BATCH
  return value > 0 ? value : FALLBACK_MAX_BATCH
})

const remainingSlots = computed(() => Math.max(0, maxCount.value - items.value.length))

const extSummary = computed(() => {
  const current = rules.value
  const all = current
    ? [...current.imageExtensions, ...current.videoExtensions]
    : [...DEFAULT_IMAGE_EXTS, ...DEFAULT_VIDEO_EXTS]
  return Array.from(new Set(all.map((ext) => ext.toUpperCase()))).join(' / ')
})

const limitSummary = computed(() => {
  const current = rules.value
  if (!current) return ''
  const imagePart = `图片 ≤ ${formatFileSize(current.imageMaxBytes)}`
  const videoPart =
    current.videoMaxBytes === -1
      ? '视频大小不限'
      : `视频 ≤ ${formatFileSize(current.videoMaxBytes)}`
  return `${imagePart} · ${videoPart}`
})

const accept = computed(() => rules.value?.accept || DEFAULT_ACCEPT)

const pendingItems = computed(() => items.value.filter((item) => item.status === 'pending'))
const failedItems = computed(() => items.value.filter((item) => item.status === 'failed'))
const successItems = computed(() => items.value.filter((item) => item.status === 'success'))
/** 第 4 期：上传成功但仍在后台压缩 / 转码（PENDING / PROCESSING）的条目 */
const processingSuccessItems = computed(() =>
  items.value.filter(
    (item) =>
      item.status === 'success' && item.processStatus !== null && item.processStatus !== 'READY',
  ),
)
const hasProcessingSuccess = computed(() => processingSuccessItems.value.length > 0)

/** 该条目是否已上传成功、仍在后台处理（用于状态标签与提示） */
function isItemProcessing(item: UploadItem): boolean {
  return (
    item.status === 'success' && item.processStatus !== null && item.processStatus !== 'READY'
  )
}

/** 上传成功后的处理中提示文案（图片压缩 / 视频转码） */
function successNotice(item: UploadItem): string {
  return `上传成功，正在${item.mediaType === 'VIDEO' ? '转码' : '压缩'}，稍后可见`
}

/** 还需要执行上传的条目（未上传 / 失败待重试） */
const actionableItems = computed(() =>
  items.value.filter((item) => item.status === 'pending' || item.status === 'failed'),
)
const invalidActionable = computed(() =>
  actionableItems.value.filter((item) => Boolean(item.validationError)),
)
const missingVisibility = computed(() =>
  actionableItems.value.filter((item) => !item.validationError && !item.visibility),
)

const canAddFiles = computed(() => !uploading.value && Boolean(rules.value))

const canStart = computed(
  () =>
    !uploading.value &&
    Boolean(rules.value) &&
    actionableItems.value.length > 0 &&
    invalidActionable.value.length === 0 &&
    missingVisibility.value.length === 0,
)

const primaryDisabled = computed(() => {
  if (uploading.value || !rules.value) return true
  if (actionableItems.value.length === 0) return successItems.value.length === 0
  return !canStart.value
})

const primaryLabel = computed(() => {
  if (uploading.value) return '正在上传…'
  if (actionableItems.value.length === 0) {
    return successItems.value.length > 0 ? '完成' : '开始上传'
  }
  if (failedItems.value.length > 0) {
    return pendingItems.value.length > 0
      ? `继续上传（${pendingItems.value.length + failedItems.value.length}）`
      : `重试失败项（${failedItems.value.length}）`
  }
  return `开始上传（${pendingItems.value.length}）`
})

const startHint = computed(() => {
  if (!rules.value || uploading.value) return ''
  if (actionableItems.value.length === 0) {
    if (successItems.value.length > 0) {
      return hasProcessingSuccess.value
        ? '上传成功，正在压缩 / 转码，稍后可见；可点击「完成」关闭窗口'
        : '全部处理完成，点击「完成」关闭窗口'
    }
    if (items.value.length === 0) return '选择文件后，为每一项选择可见范围即可开始上传'
    return ''
  }
  if (invalidActionable.value.length > 0) {
    return `有 ${invalidActionable.value.length} 个文件未通过校验，请先移除后再上传`
  }
  if (missingVisibility.value.length > 0) {
    return `还有 ${missingVisibility.value.length} 个文件未选择可见范围，逐条选择后才能开始上传`
  }
  return '全部就绪，可以开始上传；上传期间请保持窗口打开'
})

const hasBlockingHint = computed(
  () => invalidActionable.value.length > 0 || missingVisibility.value.length > 0,
)

const overallPercent = computed(() => {
  if (!uploading.value || runTargetIds.value.length === 0) return 0
  let sum = 0
  for (const uid of runTargetIds.value) {
    const item = items.value.find((entry) => entry.uid === uid)
    if (!item) continue
    if (item.status === 'success' || item.status === 'failed') sum += 100
    else sum += item.progress
  }
  return Math.round(sum / runTargetIds.value.length)
})

const runDone = computed(() => {
  return runTargetIds.value.filter((uid) => {
    const item = items.value.find((entry) => entry.uid === uid)
    return item ? item.status === 'success' || item.status === 'failed' : false
  }).length
})

/* ------------------------------ 规则加载与重置 ------------------------------ */

function normalizeRules(raw: UploadRules): UploadRules {
  const imageExtensions = Array.isArray(raw.imageExtensions) && raw.imageExtensions.length
    ? raw.imageExtensions.map((ext) => String(ext).replace(/^\./, '').toLowerCase())
    : DEFAULT_IMAGE_EXTS
  const videoExtensions = Array.isArray(raw.videoExtensions) && raw.videoExtensions.length
    ? raw.videoExtensions.map((ext) => String(ext).replace(/^\./, '').toLowerCase())
    : DEFAULT_VIDEO_EXTS
  return {
    imageExtensions,
    videoExtensions,
    imageMaxBytes:
      typeof raw.imageMaxBytes === 'number' && raw.imageMaxBytes > 0
        ? raw.imageMaxBytes
        : 52428800,
    // 第 4 期：契约视频上限 1GiB；仅在后端未返回规则时兜底，实际以 /meta/upload-rules 为准
    videoMaxBytes:
      typeof raw.videoMaxBytes === 'number' && Number.isFinite(raw.videoMaxBytes)
        ? raw.videoMaxBytes
        : 1073741824,
    maxBatchCount:
      typeof raw.maxBatchCount === 'number' && raw.maxBatchCount > 0
        ? Math.floor(raw.maxBatchCount)
        : FALLBACK_MAX_BATCH,
    accept: raw.accept || DEFAULT_ACCEPT,
  }
}

async function loadRules(): Promise<void> {
  const seq = ++rulesSeq
  rulesLoading.value = true
  rulesError.value = ''
  try {
    const data = await getUploadRules()
    if (seq !== rulesSeq || destroyed) return
    rules.value = normalizeRules(data)
  } catch (error) {
    if (seq !== rulesSeq || destroyed) return
    rules.value = null
    rulesError.value = toApiError(error).message || '上传规则加载失败，请稍后重试'
  } finally {
    if (seq === rulesSeq && !destroyed) rulesLoading.value = false
  }
}

function cleanupUrls(): void {
  for (const item of items.value) {
    if (item.previewUrl) {
      try {
        URL.revokeObjectURL(item.previewUrl)
      } catch {
        // 忽略
      }
      item.previewUrl = null
    }
  }
}

function resetSession(): void {
  cleanupUrls()
  items.value = []
  rules.value = null
  rulesError.value = ''
  rulesLoading.value = false
  uploading.value = false
  dragActive.value = false
  dragDepth = 0
  runTargetIds.value = []
  rulesSeq += 1
}

function openSession(): void {
  resetSession()
  void loadRules()
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) openSession()
    else {
      dragActive.value = false
      dragDepth = 0
    }
  },
)

function handleDialogVisible(value: boolean): void {
  emit('update:modelValue', value)
}

function handleClosed(): void {
  resetSession()
}

onBeforeUnmount(() => {
  destroyed = true
  cleanupUrls()
})

/* ------------------------------ 添加文件与预校验 ------------------------------ */

function makeUid(): string {
  try {
    return crypto.randomUUID()
  } catch {
    return `${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
  }
}

function fileKey(file: File): string {
  return `${file.name}::${file.size}::${file.lastModified}`
}

function buildItem(file: File, currentRules: UploadRules): UploadItem {
  const ext = getExtension(file.name)
  const mediaType = mediaTypeFromExtension(
    ext,
    currentRules.imageExtensions,
    currentRules.videoExtensions,
  )
  let previewUrl: string | null = null
  if (mediaType === 'IMAGE') {
    try {
      previewUrl = URL.createObjectURL(file)
    } catch {
      previewUrl = null
    }
  }

  let validationError = ''
  if (file.size <= 0) {
    validationError = '这是一个空文件（0 字节），无法上传'
  } else if (!ext) {
    validationError = '无法识别文件类型：文件名缺少扩展名'
  } else if (!mediaType) {
    validationError = `不支持的文件类型 .${ext}，仅支持 ${extSummary.value}`
  } else if (
    mediaType === 'IMAGE' &&
    currentRules.imageMaxBytes > 0 &&
    file.size > currentRules.imageMaxBytes
  ) {
    // 用精确字节数说明“为什么超限”，避免 50MiB+1 被格式化成 50 MB 时出现“50 MB 超过 50 MB”的困惑
    validationError = `图片超过 ${formatFileSize(currentRules.imageMaxBytes)} 的大小上限（当前文件 ${file.size.toLocaleString('en-US')} 字节）`
  } else if (
    mediaType === 'VIDEO' &&
    currentRules.videoMaxBytes >= 0 &&
    file.size > currentRules.videoMaxBytes
  ) {
    validationError = `视频超过 ${formatFileSize(currentRules.videoMaxBytes)} 的大小上限（当前文件 ${file.size.toLocaleString('en-US')} 字节）`
  }

  return {
    uid: makeUid(),
    file,
    name: file.name || '未命名文件',
    size: file.size,
    mediaType,
    previewUrl,
    title: defaultMediaTitle(file.name || '未命名拾光'),
    description: '',
    visibility: '',
    validationError,
    status: 'pending',
    progress: 0,
    errorMessage: '',
    processStatus: null,
  }
}

function addFiles(files: File[]): void {
  const currentRules = rules.value
  if (!currentRules || uploading.value || files.length === 0) return

  const existingKeys = new Set(items.value.map((item) => fileKey(item.file)))
  const unique: File[] = []
  for (const file of files) {
    const key = fileKey(file)
    if (existingKeys.has(key)) continue
    existingKeys.add(key)
    unique.push(file)
  }

  const duplicates = files.length - unique.length
  if (unique.length === 0) {
    ElMessage.info('选中的文件已经在列表里了，无需重复添加')
    return
  }

  // 超过单次最大数量：整批拒绝，不做截断，避免用户误以为都已添加
  if (items.value.length + unique.length > maxCount.value) {
    ElMessage.warning({
      message: `一次最多上传 ${maxCount.value} 个文件，当前已有 ${items.value.length} 个，本次选择的 ${unique.length} 个文件未添加`,
      duration: 3800,
      grouping: true,
    })
    return
  }

  for (const file of unique) {
    items.value.push(buildItem(file, currentRules))
  }
  if (duplicates > 0) {
    ElMessage.info(`已跳过 ${duplicates} 个重复文件`)
  }
}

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

/* ------------------------------ 条目操作 ------------------------------ */

function itemLocked(item: UploadItem): boolean {
  return uploading.value || item.status === 'uploading' || item.status === 'success'
}

function canRemove(item: UploadItem): boolean {
  return !uploading.value && (item.status === 'pending' || item.status === 'failed')
}

function setItemVisibility(item: UploadItem, value: Visibility): void {
  if (itemLocked(item)) return
  item.visibility = value
}

function removeItem(item: UploadItem): void {
  if (!canRemove(item)) return
  if (item.previewUrl) {
    try {
      URL.revokeObjectURL(item.previewUrl)
    } catch {
      // 忽略
    }
    item.previewUrl = null
  }
  items.value = items.value.filter((entry) => entry.uid !== item.uid)
}

function clearAll(): void {
  if (uploading.value) return
  cleanupUrls()
  items.value = []
  runTargetIds.value = []
  dragActive.value = false
  dragDepth = 0
}

function statusLabel(item: UploadItem): string {
  if (item.status === 'uploading') return '上传中'
  // 旧行为（READY）保持「已上传」；处理中则显示「上传成功」+ 下方处理提示
  if (item.status === 'success') return isItemProcessing(item) ? '上传成功' : '已上传'
  if (item.status === 'failed') return '上传失败'
  return '待上传'
}

/* ------------------------------ 上传执行 ------------------------------ */

function describeUploadFailure(error: unknown): string {
  const apiError = toApiError(error)
  // 第 4 期：40930 / 40931 给友好提示（上传响应若携带处理状态冲突）
  const processMessage = mediaProcessErrorMessage(apiError.code, apiError.message)
  if (processMessage) return processMessage
  const details = Object.values(apiError.fieldErrors)
  if (details.length > 0 && apiError.message) return `${apiError.message}：${details.join('；')}`
  if (apiError.status === 413) return apiError.message || '文件大小超过限制'
  if (apiError.status === 415) return apiError.message || '文件类型不支持，或文件内容与扩展名不一致'
  if (apiError.status === 401) return '登录状态已失效，请重新登录后再试'
  return apiError.message || '上传失败，请稍后重试'
}

/**
 * 逐个文件 POST /api/media（multipart），同时最多 2 个请求（并发不超过 2）。
 * 全部结束后，只要有一个成功就通知父级刷新列表；失败项保留在列表中可重试。
 */
async function runUpload(targets: UploadItem[]): Promise<void> {
  if (uploading.value) return
  const queue = targets.filter(
    (item) =>
      (item.status === 'pending' || item.status === 'failed') &&
      !item.validationError &&
      Boolean(item.visibility),
  )
  if (queue.length === 0) return

  uploading.value = true
  runTargetIds.value = queue.map((item) => item.uid)
  let cursor = 0
  let successCount = 0

  const worker = async (): Promise<void> => {
    while (cursor < queue.length) {
      const item = queue[cursor]
      cursor += 1
      if (!item || !item.visibility) continue

      item.status = 'uploading'
      item.progress = 0
      item.errorMessage = ''
      item.processStatus = null

      try {
        const trimmedTitle = item.title.trim()
        const updated = await uploadMedia({
          file: item.file,
          visibility: item.visibility,
          // 留空则交给后端按原文件名兜底（接口契约：title 不传或空白时默认取原文件名）
          title: trimmedTitle ? trimmedTitle : undefined,
          description: item.description.trim(),
          onProgress: (percent) => {
            if (item.status === 'uploading') item.progress = Math.max(item.progress, percent)
          },
        })
        if (!updated) throw new Error('上传响应为空')
        item.status = 'success'
        item.progress = 100
        item.errorMessage = ''
        // 第 4 期：新后端返回 PENDING（处理中）；legacy 直接 READY，保持旧「已上传」行为
        item.processStatus = normalizeProcessStatus(updated.processStatus)
        successCount += 1
      } catch (error) {
        item.status = 'failed'
        item.errorMessage = describeUploadFailure(error)
      }
    }
  }

  try {
    const workerCount = Math.min(UPLOAD_CONCURRENCY, queue.length)
    await Promise.all(Array.from({ length: workerCount }, () => worker()))
  } finally {
    uploading.value = false
  }

  // 即使有失败项，成功项也已入库：刷新列表；失败项保留，可再次重试
  if (successCount > 0 && !destroyed) {
    emit('uploaded')
    const processingCount = queue.filter((item) => isItemProcessing(item)).length
    if (processingCount > 0) {
      ElMessage.success({
        message: `上传成功，正在压缩 / 转码，稍后可见（${processingCount} 件）`,
        duration: 4200,
        grouping: true,
      })
    }
  }
}

function handlePrimary(): void {
  if (uploading.value) return
  if (actionableItems.value.length === 0) {
    if (successItems.value.length > 0) requestClose()
    return
  }
  if (!canStart.value) {
    if (invalidActionable.value.length > 0) {
      ElMessage.warning('请先移除未通过校验的文件，再开始上传')
    } else if (missingVisibility.value.length > 0) {
      ElMessage.warning('请先为每个文件选择可见范围')
    }
    return
  }
  void runUpload([...actionableItems.value])
}

function retrySingle(item: UploadItem): void {
  if (uploading.value || item.status !== 'failed') return
  if (item.validationError) {
    ElMessage.warning('该文件未通过校验，请移除后重新选择')
    return
  }
  if (!item.visibility) {
    ElMessage.warning('请先为该文件选择可见范围')
    return
  }
  void runUpload([item])
}

/* ------------------------------ 关闭与失败项确认 ------------------------------ */

function confirmDiscardFailures(onConfirm: () => void): void {
  if (failedItems.value.length === 0) {
    onConfirm()
    return
  }
  ElMessageBox.confirm(
    `还有 ${failedItems.value.length} 个文件没有上传成功。关闭窗口后，这些失败项及已填写的标题、描述与可见范围将不会保留。`,
    '还有失败项未处理',
    {
      confirmButtonText: '仍要关闭',
      cancelButtonText: '继续重试',
      type: 'warning',
      confirmButtonClass: 'btn-danger',
      distinguishCancelAndClose: true,
      closeOnClickModal: false,
      customClass: 'app-message-box',
    },
  )
    .then(() => onConfirm())
    .catch(() => undefined)
}

function requestClose(): void {
  if (uploading.value) {
    ElMessage.info('正在上传，请等待当前文件上传完成')
    return
  }
  confirmDiscardFailures(() => emit('update:modelValue', false))
}

function handleBeforeClose(done: () => void): void {
  if (uploading.value) {
    ElMessage.warning('正在上传，请等待上传完成后再关闭窗口')
    return
  }
  confirmDiscardFailures(done)
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    class="app-dialog upload-dialog"
    width="min(960px, 96vw)"
    append-to-body
    destroy-on-close
    :close-on-click-modal="false"
    :close-on-press-escape="!uploading"
    :before-close="handleBeforeClose"
    @update:model-value="handleDialogVisible"
    @closed="handleClosed"
  >
    <template #header>
      <div class="dialog-heading upload-heading">
        <p class="dialog-eyebrow">ADD NEW MEMORIES</p>
        <h2 class="dialog-title">添一份新的拾光</h2>
        <p class="dialog-sub">
          一次最多 <strong>{{ maxCount }}</strong> 个文件；逐条选择可见范围并补上标题与描述，上传期间请保持窗口打开。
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
              一次同时上传 {{ UPLOAD_CONCURRENCY }} 个文件以内，请保持窗口打开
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
            @click="clearAll"
          >
            清空
          </el-button>
          <el-button class="btn-soft" :disabled="uploading" @click="requestClose">
            {{ uploading ? '上传中…' : failedItems.length > 0 ? '稍后再说' : '关闭' }}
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
