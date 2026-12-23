import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { MediaProcessStatus, MediaType, UploadRules, Visibility } from '@/types/api'
import { getMediaDetail, getUploadRules, uploadMedia } from '@/api/media'
import { toApiError } from '@/api/http'
import { defaultMediaTitle, formatFileSize, getExtension } from '@/utils/format'
import {
  mediaProcessErrorMessage,
  mediaTypeFromExtension,
  normalizeProcessStatus,
} from '@/utils/media'

/**
 * 第 4c 期 · 应用内后台上传（模块级单例 manager）。
 *
 * 上传会话（规则 / items / 进度 / 并发执行循环）不再属于 UploadDialog / ProfileView：
 *  - UploadDialog 只是视图，关闭 / Esc / 后台运行 = 隐藏弹窗，上传继续；
 *  - UploadDock（App.vue 内、普通用户前台全局挂载）读取同一状态，切路由不丢；
 *  - ProfileView 通过 `uploadManager.openDialog()` 打开当前会话，并 watch `completedSeq` 自动刷新；
 *  - /admin/** 不渲染 UploadDialog / UploadDock，但 manager 仍存活（不中断进行中的上传）；
 *  - 刷新 / 关闭标签页会中断浏览器 HTTP 上传：仅 uploading 时注册 beforeunload 提示（不做续传/SW）。
 */

export type UploadStatus = 'pending' | 'uploading' | 'success' | 'failed'
export type UploadState = 'idle' | 'uploading' | 'processing' | 'done' | 'failed'

export interface UploadItem {
  uid: string
  file: File
  name: string
  size: number
  mediaType: MediaType | null
  /** 仅图片生成本地 objectURL 作为缩略图；会话清理 / 移除时必须 revoke */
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
  /** 第 4c 期：上传成功后的素材 id（用于后台轮询 PENDING/PROCESSING → READY，更新 Dock 处理状态） */
  mediaId: number | null
}

export const DEFAULT_IMAGE_EXTS = ['jpg', 'jpeg', 'png', 'gif', 'webp']
// 第 4b 期：默认视频扩展名 / accept 增加 mov（正常仍以 /api/meta/upload-rules 返回为准）
export const DEFAULT_VIDEO_EXTS = ['mp4', 'webm', 'mov']
export const DEFAULT_ACCEPT =
  'image/jpeg,image/png,image/gif,image/webp,video/mp4,video/webm,video/quicktime'
export const PLAYBACK_HINT = '视频默认提供 720p 流畅播放版，高清版可下载'
export const FALLBACK_MAX_BATCH = 20
export const UPLOAD_CONCURRENCY = 2

/* ------------------------------ 状态（模块级单例） ------------------------------ */

/** 上传弹窗是否可见（false = 已最小化/后台运行；上传会话与执行循环不受影响） */
const visible = ref(false)

const rules = ref<UploadRules | null>(null)
const rulesLoading = ref(false)
const rulesError = ref('')
let rulesSeq = 0

const items = ref<UploadItem[]>([])
const uploading = ref(false)
/** 当前这一轮上传包含的条目 uid（用于统计整体进度） */
const runTargetIds = ref<string[]>([])

/** 每轮上传结束且至少成功 1 件时 +1：供 ProfileView 自动刷新当前列表（不需要 ProfileView 存活） */
const completedSeq = ref(0)

/* ------------------------------ 派生状态 ------------------------------ */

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
  return '全部就绪，可以开始上传；上传后可在后台继续，关闭窗口不影响上传（请勿刷新 / 关闭标签页）'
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

/**
 * 会话状态（Dock `data-upload-state`）：
 *  - uploading：当前这一轮队列仍在执行（即使之前有失败）；
 *  - failed：本轮结束且存在失败项（Dock 保留重试入口）；
 *  - processing：全部上传成功，部分/全部素材仍在服务端压缩 / 转码；
 *  - done：全部上传成功且 READY（legacy 下立即 done）；
 *  - idle：无成功 / 失败 / 上传中（未开始 / 仅待上传）。
 */
const uploadState = computed<UploadState>(() => {
  if (uploading.value) return 'uploading'
  if (failedItems.value.length > 0) return 'failed'
  if (processingSuccessItems.value.length > 0) return 'processing'
  if (successItems.value.length > 0) return 'done'
  return 'idle'
})

/** Dock 仅在弹窗隐藏且会话已开始（上传中 / 已有成功或失败）时显示；纯待上传不显示 */
const dockVisible = computed(
  () =>
    !visible.value &&
    items.value.length > 0 &&
    (uploading.value || successItems.value.length > 0 || failedItems.value.length > 0),
)

/* ------------------------------ 规则加载 / 会话清理 ------------------------------ */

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
    if (seq !== rulesSeq) return
    rules.value = normalizeRules(data)
  } catch (error) {
    if (seq !== rulesSeq) return
    rules.value = null
    rulesError.value = toApiError(error).message || '上传规则加载失败，请稍后重试'
  } finally {
    if (seq === rulesSeq) rulesLoading.value = false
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

/** 清理会话数据（不回显/不改 visible；调用方决定弹窗是否隐藏） */
function cleanupSessionData(): void {
  stopProcessPolling()
  detachBeforeUnload()
  cleanupUrls()
  items.value = []
  rules.value = null
  rulesError.value = ''
  rulesLoading.value = false
  uploading.value = false
  runTargetIds.value = []
  rulesSeq += 1
}

/** 关闭 / 完成时清理会话（revoke objectURL、清空 items、回到新会话）；上传中不允许调用 */
function discardSession(): void {
  if (uploading.value) return
  visible.value = false
  cleanupSessionData()
}

/** 弹窗主按钮「完成」：全部处理完成（无失败项）时清理会话并收起弹窗 / Dock */
function finishSession(): void {
  if (uploading.value) return
  visible.value = false
  cleanupSessionData()
}

/* ------------------------------ 弹窗打开 / 最小化 / 关闭 ------------------------------ */

/** 打开上传弹窗：已有会话（上传中 / 已完成 / 失败）直接继续，不重置；已清理则新会话并加载规则 */
function openDialog(): void {
  visible.value = true
  if (!rules.value && !rulesLoading.value) void loadRules()
}

/** 后台运行 / X / Esc：只隐藏弹窗，上传会话继续（Dock 接管显示） */
function minimize(): void {
  visible.value = false
}

async function confirmDiscardFailures(): Promise<boolean> {
  if (failedItems.value.length === 0) return true
  try {
    await ElMessageBox.confirm(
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
    return true
  } catch {
    return false
  }
}

/**
 * 弹窗关闭请求（X / Esc / 底栏「关闭 / 后台运行」）：
 *  - 上传中：最小化，绝不弹确认、不中断；
 *  - 不在上传且有失败项：沿用失败丢弃确认（取消则保持弹窗）；
 *  - 仅成功 / 处理中：最小化，Dock 保留完成态，点「完成」/关闭 Dock 才清理；
 *  - 仅待上传（尚未开始）：直接丢弃会话（清理 objectURL），沿用旧行为。
 * 返回 true 表示弹窗应关闭。
 */
async function requestClose(): Promise<boolean> {
  if (uploading.value) {
    minimize()
    return true
  }
  if (failedItems.value.length > 0) {
    const confirmed = await confirmDiscardFailures()
    if (!confirmed) return false
    discardSession()
    return true
  }
  if (successItems.value.length > 0) {
    minimize()
    return true
  }
  discardSession()
  return true
}

/** Dock 关闭：上传完成 / 失败后清理会话；有失败时沿用失败确认，不静默丢失败项 */
async function closeDock(): Promise<void> {
  if (uploading.value) return
  if (failedItems.value.length > 0) {
    const confirmed = await confirmDiscardFailures()
    if (!confirmed) return
  }
  discardSession()
}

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
    mediaId: null,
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

/** 弹窗「清空」：只清空条目（保留规则）；上传中禁用 */
function clearAll(): void {
  if (uploading.value) return
  cleanupUrls()
  items.value = []
  runTargetIds.value = []
}

function statusLabel(item: UploadItem): string {
  if (item.status === 'uploading') return '上传中'
  // 旧行为（READY）保持「已上传」；处理中则显示「上传成功」+ 下方处理提示
  if (item.status === 'success') return isItemProcessing(item) ? '上传成功' : '已上传'
  if (item.status === 'failed') return '上传失败'
  return '待上传'
}

/* ------------------------------ beforeunload（仅上传中） ------------------------------ */

function beforeUnloadHandler(event: BeforeUnloadEvent): string | undefined {
  event.preventDefault()
  event.returnValue = ''
  return ''
}

let beforeUnloadAttached = false

function attachBeforeUnload(): void {
  if (typeof window === 'undefined' || beforeUnloadAttached) return
  window.addEventListener('beforeunload', beforeUnloadHandler)
  beforeUnloadAttached = true
}

function detachBeforeUnload(): void {
  if (typeof window === 'undefined' || !beforeUnloadAttached) return
  window.removeEventListener('beforeunload', beforeUnloadHandler)
  beforeUnloadAttached = false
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
 * 上传会话独立于弹窗：弹窗隐藏 / 切换路由 / 进入 admin 均不中止；
 * 一轮结束且至少成功 1 件时 completedSeq +1（ProfileView 自动刷新），并给出全局 Toast。
 * 失败项保留在列表中，可在弹窗 / Dock 重试。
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

  stopProcessPolling()
  uploading.value = true
  attachBeforeUnload()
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
        item.mediaId = updated.id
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
    detachBeforeUnload()
  }

  // 即使有失败项，成功项也已入库：completedSeq 通知当前已挂载的本人主页刷新；失败项保留可重试
  if (successCount > 0) {
    completedSeq.value += 1
    const processingCount = queue.filter((item) => isItemProcessing(item)).length
    const failedCount = queue.filter((item) => item.status === 'failed').length
    if (processingCount > 0) {
      const suffix =
        failedCount > 0 ? `；${failedCount} 件上传失败，可在上传面板重试` : ''
      ElMessage.success({
        message: `上传成功，正在压缩 / 转码，稍后可见（${processingCount} 件）${suffix}`,
        duration: 4200,
        grouping: true,
      })
    } else if (failedCount > 0) {
      ElMessage.warning({
        message: `上传完成 ${successCount} 件，${failedCount} 件上传失败，可在上传面板重试`,
        duration: 4200,
        grouping: true,
      })
    } else {
      ElMessage.success({
        message: `上传完成 · ${successCount} 件`,
        duration: 3200,
        grouping: true,
      })
    }
  } else {
    const failedCount = queue.filter((item) => item.status === 'failed').length
    if (failedCount > 0) {
      ElMessage.error({
        message: `上传失败 ${failedCount} 件，可在上传面板重试`,
        duration: 4200,
        grouping: true,
      })
    }
  }
  // 第 4c 期：上传 HTTP 完成后，后台轮询服务端处理状态；Dock 的「正在处理」会随 READY 自动转「上传完成」。
  if (processingSuccessItems.value.length > 0) startProcessPolling()
}

/* ------------------------------ 处理状态轮询（第 4c 期） ------------------------------ */

let processPollTimer: number | null = null
let processPollSeq = 0

/** 停掉后台处理状态轮询（清理会话 / 新上传开始 / 组件卸载）。 */
function stopProcessPolling(): void {
  processPollSeq += 1
  if (processPollTimer !== null) {
    window.clearTimeout(processPollTimer)
    processPollTimer = null
  }
}

/**
 * 上传 HTTP 成功后，服务端还要压缩/转码（PENDING/PROCESSING）。轮询详情接口更新每个条目的
 * processStatus，使 Dock 能从「正在处理 N 件」自动变为「上传完成」并停止；会话清理/新上传会停掉旧轮询。
 * 说明：详情接口对 owner 的非 READY 素材返回 40930（处理中）/ 40931（失败），按错误码更新状态。
 */
function startProcessPolling(): void {
  stopProcessPolling()
  const seq = processPollSeq
  const tick = async (): Promise<void> => {
    if (seq !== processPollSeq) return
    const pending = items.value.filter(
      (item) =>
        item.status === 'success' &&
        item.mediaId !== null &&
        (item.processStatus === 'PENDING' || item.processStatus === 'PROCESSING'),
    )
    if (pending.length === 0) {
      processPollTimer = null
      return
    }
    await Promise.all(
      pending.map(async (item) => {
        try {
          const detail = await getMediaDetail(item.mediaId as number)
          if (seq !== processPollSeq) return
          item.processStatus = normalizeProcessStatus(detail.processStatus)
        } catch (error) {
          if (seq !== processPollSeq) return
          const apiError = toApiError(error)
          if (apiError.code === 40930) {
            item.processStatus = 'PROCESSING'
          } else if (apiError.code === 40931) {
            // 后台处理失败：当作上传失败保留条目，允许从弹窗/Dock 重新上传
            item.processStatus = 'FAILED'
            item.status = 'failed'
            item.errorMessage = '后台处理失败，请重新上传'
          }
          // 其他错误（断网等）保留当前状态，下轮继续尝试
        }
      }),
    )
    if (seq !== processPollSeq) return
    if (
      items.value.some(
        (item) =>
          item.status === 'success' &&
          item.mediaId !== null &&
          (item.processStatus === 'PENDING' || item.processStatus === 'PROCESSING'),
      )
    ) {
      processPollTimer = window.setTimeout(() => {
        void tick()
      }, 2500)
    } else {
      processPollTimer = null
    }
  }
  processPollTimer = window.setTimeout(() => {
    void tick()
  }, 1200)
}

function handlePrimary(): void {
  if (uploading.value) return
  if (actionableItems.value.length === 0) {
    if (successItems.value.length > 0) finishSession()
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

/** Dock「重试」/ 失败项批量重试（等价于弹窗主按钮「重试失败项」） */
function retryFailed(): void {
  if (uploading.value) return
  const targets = failedItems.value.filter((item) => !item.validationError && item.visibility)
  if (targets.length === 0) return
  void runUpload(targets)
}

/* ------------------------------ 单例导出 ------------------------------ */

export const uploadManager = {
  // 弹窗 / 会话
  visible,
  rules,
  rulesLoading,
  rulesError,
  items,
  uploading,
  runTargetIds,
  completedSeq,
  // 派生
  maxCount,
  remainingSlots,
  extSummary,
  limitSummary,
  accept,
  pendingItems,
  failedItems,
  successItems,
  processingSuccessItems,
  hasProcessingSuccess,
  actionableItems,
  invalidActionable,
  missingVisibility,
  canAddFiles,
  canStart,
  primaryDisabled,
  primaryLabel,
  startHint,
  hasBlockingHint,
  overallPercent,
  runDone,
  uploadState,
  dockVisible,
  // 动作
  loadRules,
  addFiles,
  openDialog,
  minimize,
  requestClose,
  closeDock,
  discardSession,
  finishSession,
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
  retryFailed,
}
