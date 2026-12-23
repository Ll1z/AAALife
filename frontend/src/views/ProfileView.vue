<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowLeft, Picture, Plus, Refresh, VideoPlay } from '@element-plus/icons-vue'
import type {
  FriendStatusVO,
  MediaSort,
  MediaTypeFilter,
  MediaVO,
  UserPrivateVO,
  UserPublicVO,
  Visibility,
} from '@/types/api'
import { deleteMedia, updateMedia } from '@/api/media'
import {
  acceptFriendRequest,
  cancelFriendRequest,
  getFriendStatus,
  rejectFriendRequest,
  removeFriend,
  sendFriendRequest,
} from '@/api/friends'
import { getUserMedia, getUserProfile, uploadMyAvatar } from '@/api/users'
import { toApiError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { uploadManager } from '@/composables/useUploadManager'
import { validateAvatarFile } from '@/utils/avatar'
import { copyText } from '@/utils/clipboard'
import { triggerDownload } from '@/utils/download'
import { toAbsoluteUrl } from '@/utils/format'
import { confirmRemoveFriend, type FriendAction } from '@/utils/friends'
import {
  MEDIA_FILTER_OPTIONS,
  MEDIA_SORT_OPTIONS,
  PROFILE_PAGE_SIZE,
  hasUnfinishedMedia,
  isMediaReady,
  mediaProcessErrorMessage,
  mediaProcessStatus,
  parsePageQuery,
  parseSortQuery,
  parseTypeQuery,
  visibilityLabel,
} from '@/utils/media'
import ProfileHero from '@/components/ProfileHero.vue'
import MediaCard from '@/components/MediaCard.vue'
import MediaGridSkeleton from '@/components/MediaGridSkeleton.vue'
import EmptyState from '@/components/EmptyState.vue'
import PaginationBar from '@/components/PaginationBar.vue'
import PreviewDialog from '@/components/PreviewDialog.vue'
import EditProfileDialog from '@/components/EditProfileDialog.vue'
import EditMediaDialog from '@/components/EditMediaDialog.vue'

type ProfileErrorKind = 'not-found' | 'network' | 'forbidden' | 'unknown'

interface ProfileErrorState {
  kind: ProfileErrorKind
  message: string
}

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const username = computed(() => String(route.params.username ?? ''))

/* ------------------------------ 页面数据 ------------------------------ */

const profile = ref<UserPublicVO | null>(null)
const profileLoading = ref(true)
const profileError = ref<ProfileErrorState | null>(null)

const items = ref<MediaVO[]>([])
const total = ref(0)
const totalPages = ref(0)
const listLoading = ref(true)
const listError = ref('')

const activeType = ref<MediaTypeFilter>(parseTypeQuery(route.query.type))
const activeSort = ref<MediaSort>(parseSortQuery(route.query.sort))
const activePage = ref<number>(parsePageQuery(route.query.page))

const galleryRef = ref<HTMLElement | null>(null)

let profileSeq = 0
let listSeq = 0

/* ------------------------------ 第 4 期 · 处理中轮询 ------------------------------ */

/** 存在 PENDING / PROCESSING 时，每 2.5 秒静默刷新当前列表页，直至全部完成 */
const PROCESS_POLL_MS = 2500
let processPollTimer: number | null = null

// 注意：hasProcessingMedia 依赖下面的 isSelf（computed 定义顺序），在 isSelf 定义之后再声明并 watch。

function stopProcessPoll(): void {
  if (processPollTimer !== null) {
    window.clearTimeout(processPollTimer)
    processPollTimer = null
  }
}

function scheduleProcessPoll(): void {
  if (processPollTimer !== null) return
  if (!hasProcessingMedia.value) return
  if (typeof document !== 'undefined' && document.visibilityState === 'hidden') return
  processPollTimer = window.setTimeout(() => {
    processPollTimer = null
    void runProcessPoll()
  }, PROCESS_POLL_MS)
}

async function runProcessPoll(): Promise<void> {
  // 页面不可见 / 已离开 / 没有未完成项：停止轮询
  if (typeof document !== 'undefined' && document.visibilityState === 'hidden') return
  if (!hasProcessingMedia.value) return
  // 有非静默加载（筛选 / 翻页）在进行：让那次请求完成，稍后再轮询，避免抢占结果
  if (listLoading.value) {
    scheduleProcessPoll()
    return
  }
  await loadMedia({ silent: true })
  // 轮询结果落地后：若仍有未完成项，继续下一轮；否则 watch(hasProcessingMedia) 会停止
  scheduleProcessPoll()
}

function onVisibilityChange(): void {
  if (typeof document === 'undefined') return
  if (document.visibilityState === 'hidden') {
    stopProcessPoll()
    return
  }
  if (hasProcessingMedia.value) {
    void runProcessPoll()
  }
}

/** 正在改可见范围 / 删除的素材 id（避免重复操作） */
const busyIds = reactive(new Set<number>())

/* ------------------------------ 好友关系（第 2 期，仅登录用户查看他人主页） ------------------------------ */

const friendStatus = ref<FriendStatusVO | null>(null)
const friendLoading = ref(false)
const friendError = ref('')
const friendAction = ref<FriendAction | null>(null)
const friendBusy = computed(() => friendAction.value !== null)
let friendSeq = 0

/* ------------------------------ 弹窗状态 ------------------------------ */

const editProfileVisible = ref(false)
const editMediaVisible = ref(false)
const editingMedia = ref<MediaVO | null>(null)
const previewId = ref<number | null>(null)

const previewMedia = computed<MediaVO | null>(
  () => items.value.find((item) => item.id === previewId.value) ?? null,
)
const previewOpen = computed(() => previewId.value !== null && previewMedia.value !== null)

/* ------------------------------ 身份与视图（仅控制 UI；权限由后端判定） ------------------------------ */

/** 以后端 profile.isSelf 为准；同时要求内存登录态与主页用户一致，退出登录后立即隐藏本人控件 */
const isSelf = computed(
  () =>
    Boolean(profile.value?.isSelf) &&
    auth.isAuthenticated &&
    Boolean(auth.user) &&
    auth.user?.id === profile.value?.id,
)
const isGuest = computed(() => !auth.isAuthenticated)

/* ------------------------------ 第 4 期 · 处理中轮询触发 ------------------------------ */

/** 仅本人主页且当前列表存在 PENDING / PROCESSING 时轮询；依赖 isSelf，故放在 isSelf 之后 */
const hasProcessingMedia = computed(
  () => isSelf.value && hasUnfinishedMedia(items.value),
)

watch(hasProcessingMedia, (needs) => {
  if (needs) scheduleProcessPoll()
  else stopProcessPoll()
})

/* ------------------------------ 第 4c 期 · 后台上传完成自动刷新 ------------------------------ */

/**
 * 上传会话由全局 uploadManager 持有（弹窗 / 路由切换不中断）。
 * 一轮上传结束且至少成功 1 件时 completedSeq +1 → 若当前正停留在本人主页，静默刷新当前列表；
 * 离开后返回主页由 onMounted 的 loadMedia 自然拿到新素材。
 */
watch(
  () => uploadManager.completedSeq.value,
  () => {
    if (!isSelf.value) return
    void handleUploadCompleted()
  },
)

/* ------------------------------ 头像上传 ------------------------------ */

const avatarUploading = ref(false)
const avatarProgress = ref(0)

/* ------------------------------ 数据加载 ------------------------------ */

function describeProfileError(error: unknown): ProfileErrorState {
  const apiError = toApiError(error)
  if (apiError.code === 40401 || apiError.status === 404) {
    return { kind: 'not-found', message: apiError.message || '用户不存在' }
  }
  if (apiError.status === 403) {
    return { kind: 'forbidden', message: apiError.message || '没有权限查看该主页' }
  }
  if (apiError.isNetworkError || apiError.isTimeout) {
    return { kind: 'network', message: apiError.message || '网络连接失败，请稍后重试' }
  }
  return { kind: 'unknown', message: apiError.message || '主页加载失败，请稍后重试' }
}

async function loadProfile(options: { syncFriend?: boolean } = {}): Promise<void> {
  const seq = ++profileSeq
  const target = username.value
  profileLoading.value = true
  profileError.value = null
  try {
    const data = await getUserProfile(target)
    if (seq !== profileSeq || target !== username.value) return
    profile.value = data
    document.title = `${data.nickname || data.username} 的拾光主页 · 半亩`
    // 资料就绪后再决定是否加载好友状态（仅登录用户查看他人主页；本人 / 游客不请求）
    if (options.syncFriend !== false) syncFriendStatusForProfile(data)
  } catch (error) {
    if (seq !== profileSeq || target !== username.value) return
    profile.value = null
    profileError.value = describeProfileError(error)
    resetFriendState()
    document.title =
      profileError.value.kind === 'not-found'
        ? '主页不存在 · 半亩'
        : '主页加载失败 · 半亩'
  } finally {
    if (seq === profileSeq) profileLoading.value = false
  }
}

/**
 * 加载当前页素材列表。
 * silent=true 用于处理中轮询：不显示骨架、不清空当前列表、失败静默（保留旧数据，下轮重试），
 * 且保留当前筛选 / 排序 / 页码 / 编辑弹窗状态。
 */
async function loadMedia(options: { silent?: boolean } = {}): Promise<void> {
  const silent = options.silent === true
  const seq = ++listSeq
  const target = username.value
  const requestedPage = activePage.value
  if (!silent) {
    listLoading.value = true
    listError.value = ''
  }
  try {
    // 后端已经按当前身份过滤可见素材；前端不再按 visibility 做二次过滤
    const result = await getUserMedia(target, {
      type: activeType.value,
      sort: activeSort.value,
      page: requestedPage,
      size: PROFILE_PAGE_SIZE,
    })
    if (seq !== listSeq || target !== username.value) return

    const list = Array.isArray(result.items) ? result.items : []
    const nextTotal = Number(result.total) || 0
    const nextTotalPages = Number(result.totalPages) || 0

    // 删除 / 登录态变化 / URL 手动改页码后可能落在空页：静默回到有效页码
    if (nextTotal === 0 && requestedPage > 1) {
      setQuery({ page: 1 })
      return
    }
    if (list.length === 0 && nextTotal > 0 && requestedPage > Math.max(1, nextTotalPages)) {
      setQuery({ page: Math.max(1, nextTotalPages) })
      return
    }

    items.value = list
    total.value = nextTotal
    totalPages.value = nextTotalPages
    listError.value = ''
  } catch (error) {
    if (seq !== listSeq || target !== username.value) return
    // 轮询失败不打断当前列表 / 编辑状态，保留旧数据等待下一轮
    if (silent) return
    const apiError = toApiError(error)
    if (apiError.code === 40401) {
      // 主页用户不存在：以主页级 404 状态呈现
      profile.value = null
      profileError.value = { kind: 'not-found', message: apiError.message || '用户不存在' }
      document.title = '主页不存在 · 半亩'
    } else {
      listError.value = apiError.message || '素材列表加载失败，请稍后重试'
    }
    items.value = []
    total.value = 0
    totalPages.value = 0
  } finally {
    // 轮询可能接替了一次尚未完成的非静默加载：同样负责收尾 loading 标志
    if (seq === listSeq) listLoading.value = false
  }
}

function retryAll(): void {
  void loadProfile()
  void loadMedia()
}

/* ------------------------------ 好友关系加载 / 主页好友操作（第 2 期） ------------------------------ */

function isFriendStatusEligible(userId: number): boolean {
  return auth.isAuthenticated && Boolean(auth.user) && auth.user?.id !== userId
}

function resetFriendState(): void {
  friendSeq += 1
  friendStatus.value = null
  friendLoading.value = false
  friendError.value = ''
  friendAction.value = null
}

/** profile 加载成功后同步好友状态；本人 / 游客会重置状态，不发起请求 */
function syncFriendStatusForProfile(data: UserPublicVO): void {
  if (isFriendStatusEligible(data.id)) {
    void loadFriendStatus(data.id)
  } else {
    resetFriendState()
  }
}

async function loadFriendStatus(userId?: number): Promise<void> {
  const targetId = userId ?? profile.value?.id
  if (!targetId || !isFriendStatusEligible(targetId)) {
    resetFriendState()
    return
  }
  const seq = ++friendSeq
  friendLoading.value = true
  friendError.value = ''
  try {
    const data = await getFriendStatus(targetId)
    if (seq !== friendSeq) return
    // 请求期间若已切换主页 / 退出登录，则丢弃结果
    if (!profile.value || profile.value.id !== targetId) return
    friendStatus.value = data
  } catch (error) {
    if (seq !== friendSeq) return
    const apiError = toApiError(error)
    if (apiError.status === 401) {
      // 401 已由 Axios 拦截器统一处理（单飞 refresh 后重试，或清态跳登录）
      return
    }
    friendStatus.value = null
    friendError.value = apiError.message || '好友状态加载失败，请稍后重试'
  } finally {
    if (seq === friendSeq) friendLoading.value = false
  }
}

/**
 * 好友关系变化后以服务端为准重新拉取：profile（好友 chip / isFriend）+ friend status + 素材列表。
 * 同意后 FRIENDS 素材出现、删除好友后 FRIENDS 素材立即消失，均由重新请求的列表结果决定；
 * 当前页因素材减少而超界时，loadMedia 会按既有逻辑自动回退到有效页码。
 */
async function refreshFriendContext(): Promise<void> {
  const current = profile.value
  if (!current) return
  const targetId = current.id
  await Promise.all([
    loadProfile({ syncFriend: false }),
    isFriendStatusEligible(targetId) ? loadFriendStatus(targetId) : Promise.resolve(),
    loadMedia(),
  ])
}

function currentPendingRequestId(): number | null {
  const id = friendStatus.value?.pendingRequestId
  return typeof id === 'number' && id > 0 ? id : null
}

async function runFriendAction(
  action: FriendAction,
  operation: () => Promise<unknown>,
  successMessage: string,
): Promise<void> {
  if (friendAction.value || !profile.value) return
  friendAction.value = action
  try {
    await operation()
    ElMessage.success(successMessage)
    // 成功后以服务端结果刷新状态 / 资料 / 素材；按钮 loading 保持到刷新结束
    await refreshFriendContext()
  } catch (error) {
    const apiError = toApiError(error)
    if (apiError.status === 401) {
      // 401 已由 Axios 拦截器统一提示并跳转登录，这里不再重复报错
      return
    }
    ElMessage.error(apiError.message || '好友操作失败，请稍后重试')
    // 409 冲突（对方已处理 / 关系已变化）、403、404、网络错误：重新拉取状态、资料与列表
    await refreshFriendContext()
  } finally {
    friendAction.value = null
  }
}

function handleFriendSend(): void {
  const current = profile.value
  if (!current || friendAction.value || !isFriendStatusEligible(current.id)) return
  void runFriendAction('send', () => sendFriendRequest(current.id), '好友申请已发送')
}

function handleFriendCancel(): void {
  if (friendAction.value) return
  const requestId = currentPendingRequestId()
  if (requestId === null) {
    ElMessage.info('好友申请状态已变化，正在刷新…')
    void loadFriendStatus()
    return
  }
  void runFriendAction('cancel', () => cancelFriendRequest(requestId), '已撤销好友申请')
}

function handleFriendAccept(): void {
  if (friendAction.value) return
  const requestId = currentPendingRequestId()
  if (requestId === null) {
    ElMessage.info('好友申请状态已变化，正在刷新…')
    void loadFriendStatus()
    return
  }
  void runFriendAction('accept', () => acceptFriendRequest(requestId), '已同意好友申请，你们已成为好友')
}

function handleFriendReject(): void {
  if (friendAction.value) return
  const requestId = currentPendingRequestId()
  if (requestId === null) {
    ElMessage.info('好友申请状态已变化，正在刷新…')
    void loadFriendStatus()
    return
  }
  void runFriendAction('reject', () => rejectFriendRequest(requestId), '已拒绝好友申请')
}

async function handleFriendRemove(): Promise<void> {
  const current = profile.value
  if (!current || friendAction.value) return
  const confirmed = await confirmRemoveFriend(current.nickname || current.username)
  if (!confirmed) return
  if (friendAction.value) return
  // 删除成功后 refreshFriendContext 会重拉 profile（去掉好友 chip）与列表（仅好友素材立即消失）
  await runFriendAction('remove', () => removeFriend(current.id), '已删除好友')
}

function handleFriendRetry(): void {
  if (friendLoading.value) return
  void loadFriendStatus(profile.value?.id)
}

/* ------------------------------ 筛选 / 排序 / 分页（同步到 URL query） ------------------------------ */

function setQuery(patch: { type?: MediaTypeFilter; sort?: MediaSort; page?: number }): void {
  const nextType = patch.type ?? activeType.value
  const nextSort = patch.sort ?? activeSort.value
  const nextPage = patch.page ?? activePage.value
  const query: Record<string, string> = {}
  if (nextType !== 'ALL') query.type = nextType
  if (nextSort !== 'NEWEST') query.sort = nextSort
  if (nextPage > 1) query.page = String(nextPage)
  void router.replace({ query }).catch(() => undefined)
}

function setType(type: MediaTypeFilter): void {
  if (type === activeType.value) return
  setQuery({ type, page: 1 })
}

function setSort(sort: MediaSort): void {
  if (sort === activeSort.value) return
  setQuery({ sort, page: 1 })
}

function prefersReducedMotion(): boolean {
  if (typeof window === 'undefined') return false
  return window.matchMedia('(prefers-reduced-motion: reduce)').matches
}

function onPageChange(page: number): void {
  if (page === activePage.value) return
  setQuery({ page })
  void nextTick(() => {
    galleryRef.value?.scrollIntoView({
      behavior: prefersReducedMotion() ? 'auto' : 'smooth',
      block: 'start',
    })
  })
}

// 浏览器前进/后退、筛选 URL 变化：同步状态并重新加载列表
watch(
  () => [route.query.type, route.query.sort, route.query.page] as const,
  () => {
    const nextType = parseTypeQuery(route.query.type)
    const nextSort = parseSortQuery(route.query.sort)
    const nextPage = parsePageQuery(route.query.page)
    const changed =
      nextType !== activeType.value || nextSort !== activeSort.value || nextPage !== activePage.value
    if (!changed) return
    activeType.value = nextType
    activeSort.value = nextSort
    activePage.value = nextPage
    if (!profileError.value) void loadMedia()
  },
)

// 登录态变化（退出登录 / 刷新失败 / 登录）：立刻清空旧列表，再以新身份重载
watch(
  () => auth.user?.id ?? null,
  (nextId, prevId) => {
    if (nextId === prevId) return
    items.value = []
    total.value = 0
    totalPages.value = 0
    listError.value = ''
    previewId.value = null
    busyIds.clear()
    reloadForViewerChange()
  },
)

function reloadForViewerChange(): void {
  // 登录态变化后旧的好友状态 / 在途动作一律作废，等新身份下的 profile 加载完成再决定是否重新请求
  resetFriendState()
  void loadProfile()
  // 回到第一页并清理 URL 中的 page 参数（保留当前筛选/排序）
  activePage.value = 1
  if (route.query.page !== undefined) {
    const query: Record<string, string> = {}
    const nextType = parseTypeQuery(route.query.type)
    const nextSort = parseSortQuery(route.query.sort)
    if (nextType !== 'ALL') query.type = nextType
    if (nextSort !== 'NEWEST') query.sort = nextSort
    void router.replace({ query }).catch(() => undefined)
  }
  void loadMedia()
}

/* ------------------------------ 个人主页操作 ------------------------------ */

const homeActionLabel = computed(() =>
  auth.isAuthenticated && auth.user ? '回到我的主页' : '去登录页',
)

const errorContent = computed(() => {
  const error = profileError.value
  if (!error) return null
  if (error.kind === 'not-found') {
    return {
      variant: 'not-found' as const,
      title: '没有找到这位拾光者',
      description: `@${username.value} 的主页不存在，可能用户名有拼写差异，或 TA 已经离开了这里。\n不如回到首页，看看其他正在发光的日常。`,
    }
  }
  if (error.kind === 'network') {
    return {
      variant: 'error' as const,
      title: '网络好像开了小差',
      description: `没能加载 @${username.value} 的主页，请检查网络连接后再试一次。`,
    }
  }
  if (error.kind === 'forbidden') {
    return {
      variant: 'locked' as const,
      title: '这扇门暂时没有为你打开',
      description: error.message || '当前身份无法查看这个主页。',
    }
  }
  return {
    variant: 'error' as const,
    title: '主页暂时没有加载出来',
    description: error.message || '请稍后重试，或回到首页看看其他拾光。',
  }
})

const emptyState = computed(() => {
  if (activeType.value !== 'ALL') {
    const label = activeType.value === 'IMAGE' ? '照片' : '视频'
    return {
      variant: 'filter' as const,
      title: `还没有${label}作品`,
      description: isSelf.value
        ? `换个分类看看，或者上传第一份${label}，把这一刻也收进来。`
        : '换个分类看看，也许其他拾光正在等你。',
    }
  }
  if (isSelf.value) {
    return {
      variant: 'empty' as const,
      title: '这里还没有你的拾光',
      description: '从第一张照片或第一段视频开始，\n把今天收进这册温柔里吧。',
    }
  }
  return {
    variant: 'empty' as const,
    title: '暂时还没有可展示的拾光',
    description: '这里还很安静，晚点再来看看，\n或者去发现其他拾光者的主页。',
  }
})

function goHome(): void {
  void router.push('/')
}

function goLogin(): void {
  void router.push({ name: 'login' })
}

function openUpload(): void {
  if (!isSelf.value) return
  // 第 4c 期：打开全局上传会话（上传中 / 失败中继续当前会话；已清理则新会话并加载规则）
  uploadManager.openDialog()
}

function openEditProfile(): void {
  if (!isSelf.value) return
  editProfileVisible.value = true
}

async function handleCopyHomepage(): Promise<void> {
  const current = profile.value
  if (!current) return
  const path = current.homepagePath || `/u/${current.username}`
  const url = toAbsoluteUrl(path)
  const ok = await copyText(url)
  if (ok) {
    ElMessage.success('主页地址已复制，快分享给重要的人吧')
  } else {
    ElMessage.error(`复制失败了，请手动复制：${url}`)
  }
}

/** 编辑资料 / 更换头像成功后：同步 auth store（顶部栏）与当前主页资料 */
function handleUserSaved(user: UserPrivateVO): void {
  auth.updateUser(user)
  if (profile.value) {
    profile.value = {
      ...profile.value,
      nickname: user.nickname,
      bio: user.bio,
      avatarUrl: user.avatarUrl,
    }
  }
  document.title = `${user.nickname || user.username} 的拾光主页 · 半亩`
}

async function handleAvatarFile(file: File): Promise<void> {
  if (!isSelf.value || avatarUploading.value) return
  const validation = validateAvatarFile(file)
  if (validation) {
    ElMessage.error(validation)
    return
  }
  avatarUploading.value = true
  avatarProgress.value = 0
  try {
    const user = await uploadMyAvatar(file, (percent) => {
      avatarProgress.value = percent
    })
    handleUserSaved(user)
    ElMessage.success('头像已更新')
  } catch (error) {
    const apiError = toApiError(error)
    ElMessage.error(apiError.message || '头像上传失败，请稍后重试')
  } finally {
    avatarUploading.value = false
    avatarProgress.value = 0
  }
}

/* ------------------------------ 素材操作 ------------------------------ */

function openPreview(media: MediaVO): void {
  // 非 READY 禁止预览：给友好提示并触发一次静默刷新（可能刚好处理完成）
  if (!isMediaReady(media)) {
    const kind = mediaProcessStatus(media) === 'FAILED' ? 'failed' : 'processing'
    const message =
      mediaProcessErrorMessage(kind === 'failed' ? 40931 : 40930) ??
      '素材正在处理中，请稍后再试'
    if (kind === 'failed') ElMessage.warning(message)
    else ElMessage.info(message)
    if (isSelf.value) void loadMedia({ silent: true })
    return
  }
  previewId.value = media.id
}

function onPreviewVisibility(value: boolean): void {
  if (!value) previewId.value = null
}

function onPreviewNavigate(id: number): void {
  const target = items.value.find((item) => item.id === id)
  if (!target) return
  if (!isMediaReady(target)) {
    openPreview(target)
    return
  }
  previewId.value = id
}

/** 预览弹窗探测到 40930 / 40931（素材状态已变化）：静默刷新列表，让卡片状态追上服务端 */
function handlePreviewStale(): void {
  void loadMedia({ silent: true })
}

function handleDownload(media: MediaVO): void {
  // 防御：非 READY 不允许下载（后端也会返回 40930 / 40931）
  if (!isMediaReady(media)) {
    const kind = mediaProcessStatus(media) === 'FAILED' ? 'failed' : 'processing'
    const message =
      mediaProcessErrorMessage(kind === 'failed' ? 40931 : 40930) ??
      '素材正在处理中，请稍后再试'
    if (kind === 'failed') ElMessage.warning(message)
    else ElMessage.info(message)
    if (isSelf.value) void loadMedia({ silent: true })
    return
  }
  triggerDownload(media)
}

function openEditMedia(media: MediaVO): void {
  if (!isSelf.value) return
  editingMedia.value = media
  editMediaVisible.value = true
}

function handleMediaSaved(updated: MediaVO): void {
  items.value = items.value.map((item) => (item.id === updated.id ? updated : item))
}

/** 快速改可见范围：PATCH 必须携带完整 title / description / visibility */
async function handleVisibilityChange(media: MediaVO, visibility: Visibility): Promise<void> {
  if (!isSelf.value || busyIds.has(media.id)) return
  if (visibility === media.visibility) return
  busyIds.add(media.id)
  try {
    const updated = await updateMedia(media.id, {
      title: media.title,
      description: media.description,
      visibility,
    })
    items.value = items.value.map((item) => (item.id === updated.id ? updated : item))
    ElMessage.success(`可见范围已改为「${visibilityLabel(updated.visibility)}」`)
  } catch (error) {
    const apiError = toApiError(error)
    if (apiError.code === 40402) {
      ElMessage.info('这份素材已经不存在了，列表已刷新')
      await loadMedia()
    } else {
      ElMessage.error(apiError.message || '修改可见范围失败，请稍后重试')
    }
  } finally {
    busyIds.delete(media.id)
  }
}

async function askDelete(media: MediaVO): Promise<boolean> {
  try {
    await ElMessageBox.confirm(
      `「${media.title}」删除后无法恢复，原文件也会一并移除。`,
      '删除这份拾光？',
      {
        confirmButtonText: '删除',
        cancelButtonText: '再想想',
        type: 'warning',
        confirmButtonClass: 'btn-danger',
        distinguishCancelAndClose: true,
        closeOnClickModal: false,
      },
    )
    return true
  } catch {
    return false
  }
}

async function handleDelete(media: MediaVO): Promise<void> {
  if (!isSelf.value || busyIds.has(media.id)) return
  const confirmed = await askDelete(media)
  if (!confirmed) return
  if (busyIds.has(media.id)) return
  busyIds.add(media.id)
  try {
    await deleteMedia(media.id)
    ElMessage.success('已删除这份拾光')
    if (previewId.value === media.id) previewId.value = null
    if (items.value.length <= 1 && activePage.value > 1) {
      // 当前页只剩这一条：回到上一页
      setQuery({ page: activePage.value - 1 })
    } else {
      await loadMedia()
    }
  } catch (error) {
    const apiError = toApiError(error)
    if (apiError.code === 40402) {
      ElMessage.info('这份素材已经不存在了，列表已刷新')
      await loadMedia()
    } else {
      ElMessage.error(apiError.message || '删除失败，请稍后重试')
    }
  } finally {
    busyIds.delete(media.id)
  }
}

/**
 * 第 4c 期：后台上传一轮结束（至少成功一个）→ 本人主页静默刷新列表。
 * 新上传的拾光按最新排序出现在第一页（NEWEST 且不在第 1 页时回第 1 页，触发既有 watch 加载）；不显示骨架。
 */
async function handleUploadCompleted(): Promise<void> {
  if (!isSelf.value || profileError.value) return
  if (activeSort.value === 'NEWEST' && activePage.value !== 1) {
    setQuery({ page: 1 })
    return
  }
  await loadMedia({ silent: true })
}

/* ------------------------------ 生命周期 ------------------------------ */

onMounted(() => {
  document.addEventListener('visibilitychange', onVisibilityChange)
  void loadProfile()
  void loadMedia()
})

onBeforeUnmount(() => {
  // 使仍在途中的请求失效，避免卸载后改写 document.title 或状态
  profileSeq += 1
  listSeq += 1
  friendSeq += 1
  friendAction.value = null
  previewId.value = null
  // 第 4 期：离开页面立即停止处理中轮询并移除可见性监听
  stopProcessPoll()
  document.removeEventListener('visibilitychange', onVisibilityChange)
})
</script>

<template>
  <div class="profile-page">
    <div class="container profile-container">
      <!-- ============ 首次加载：骨架屏 ============ -->
      <template v-if="profileLoading && !profile">
        <div class="hero-skeleton" aria-hidden="true">
          <div class="hero-skeleton__banner"></div>
          <div class="hero-skeleton__body">
            <div class="hero-skeleton__avatar"></div>
            <div class="hero-skeleton__lines">
              <span class="hero-skeleton__line hero-skeleton__line--sm"></span>
              <span class="hero-skeleton__line hero-skeleton__line--lg"></span>
              <span class="hero-skeleton__line hero-skeleton__line--md"></span>
            </div>
          </div>
        </div>
        <div class="skeleton-section">
          <MediaGridSkeleton :count="8" />
        </div>
        <p class="sr-only" role="status">正在加载主页…</p>
      </template>

      <!-- ============ 主页加载失败 / 40401 ============ -->
      <section v-else-if="profileError && errorContent" class="profile-state-card">
        <p class="profile-state-card__eyebrow">A PAGE OUT OF PLACE</p>
        <EmptyState
          :variant="errorContent.variant"
          :title="errorContent.title"
          :description="errorContent.description"
        >
          <template v-if="profileError.kind === 'not-found' || profileError.kind === 'forbidden'">
            <el-button type="primary" size="large" @click="goHome">{{ homeActionLabel }}</el-button>
            <el-button class="btn-soft" size="large" :icon="ArrowLeft" @click="router.back()">
              返回上一页
            </el-button>
          </template>
          <template v-else>
            <el-button type="primary" size="large" :icon="Refresh" @click="retryAll">
              重新加载
            </el-button>
            <el-button class="btn-soft" size="large" @click="goHome">{{ homeActionLabel }}</el-button>
          </template>
        </EmptyState>
        <p class="profile-state-card__hint">
          主页地址 <code>/u/{{ username }}</code>
        </p>
      </section>

      <!-- ============ 正常主页 ============ -->
      <template v-else-if="profile">
        <div class="profile-reveal">
          <ProfileHero
            :profile="profile"
            :is-self="isSelf"
            :is-guest="isGuest"
            :avatar-uploading="avatarUploading"
            :avatar-progress="avatarProgress"
            :friend-status="friendStatus"
            :friend-loading="friendLoading"
            :friend-error="friendError"
            :friend-action="friendAction"
            :friend-busy="friendBusy"
            @upload="openUpload"
            @edit-profile="openEditProfile"
            @copy-homepage="handleCopyHomepage"
            @avatar-file="handleAvatarFile"
            @friend-send="handleFriendSend"
            @friend-cancel="handleFriendCancel"
            @friend-accept="handleFriendAccept"
            @friend-reject="handleFriendReject"
            @friend-remove="handleFriendRemove"
            @friend-retry="handleFriendRetry"
          />
        </div>

        <!-- 素材作品集 -->
        <section
          ref="galleryRef"
          class="gallery"
          aria-labelledby="gallery-title"
          :aria-busy="listLoading"
        >
          <div class="gallery__toolbar">
            <div class="gallery__heading">
              <p class="eyebrow">THE COLLECTION</p>
              <div class="gallery__title-row">
                <h2 id="gallery-title" class="gallery__title">
                  {{ isSelf ? '我的拾光作品集' : 'TA 的拾光作品集' }}
                </h2>
                <span v-if="!listLoading && !listError && !profileError" class="gallery__count">
                  共 {{ total }} 件
                </span>
              </div>
            </div>

            <div class="gallery__controls">
              <div class="segmented" role="group" aria-label="按素材类型筛选">
                <button
                  v-for="option in MEDIA_FILTER_OPTIONS"
                  :key="option.value"
                  type="button"
                  class="segmented__btn"
                  :class="{ 'is-active': activeType === option.value }"
                  :aria-pressed="activeType === option.value"
                  @click="setType(option.value)"
                >
                  <el-icon v-if="option.value === 'IMAGE'"><Picture /></el-icon>
                  <el-icon v-else-if="option.value === 'VIDEO'"><VideoPlay /></el-icon>
                  {{ option.label }}
                </button>
              </div>

              <div class="segmented segmented--sort" role="group" aria-label="素材排序方式">
                <button
                  v-for="option in MEDIA_SORT_OPTIONS"
                  :key="option.value"
                  type="button"
                  class="segmented__btn"
                  :class="{ 'is-active': activeSort === option.value }"
                  :aria-pressed="activeSort === option.value"
                  @click="setSort(option.value)"
                >
                  {{ option.label }}
                </button>
              </div>
            </div>
          </div>

          <p class="sr-only" role="status" aria-live="polite">
            {{ listLoading ? '正在加载素材…' : listError ? '' : `共 ${total} 件素材` }}
          </p>

          <!-- 列表错误 -->
          <div v-if="listError && !listLoading" class="gallery-state">
            <EmptyState
              variant="error"
              title="素材列表没有加载出来"
              :description="listError"
            >
              <el-button type="primary" :icon="Refresh" @click="loadMedia()">重新加载</el-button>
            </EmptyState>
          </div>

          <!-- 骨架屏 -->
          <MediaGridSkeleton v-else-if="listLoading" :count="8" />

          <!-- 空态 -->
          <div v-else-if="items.length === 0" class="gallery-state">
            <EmptyState
              :variant="emptyState.variant"
              :title="emptyState.title"
              :description="emptyState.description"
            >
              <template v-if="activeType !== 'ALL'">
                <el-button v-if="isSelf" type="primary" :icon="Plus" @click="openUpload">
                  上传新作品
                </el-button>
                <el-button
                  :type="isSelf ? 'default' : 'primary'"
                  :class="{ 'btn-soft': isSelf }"
                  @click="setType('ALL')"
                >
                  查看全部
                </el-button>
              </template>
              <template v-else>
                <el-button v-if="isSelf" type="primary" :icon="Plus" @click="openUpload">
                  上传第一份拾光
                </el-button>
                <el-button v-else-if="isGuest" class="btn-soft" @click="goLogin">
                  登录 / 注册
                </el-button>
              </template>
            </EmptyState>
          </div>

          <!-- 素材栅格 -->
          <template v-else>
            <div class="media-grid">
              <MediaCard
                v-for="media in items"
                :key="media.id"
                :media="media"
                :is-self="isSelf"
                :busy="busyIds.has(media.id)"
                @preview="openPreview"
                @download="handleDownload"
                @edit="openEditMedia"
                @delete="handleDelete"
                @visibility-change="handleVisibilityChange"
              />
            </div>

            <PaginationBar
              :page="activePage"
              :total-pages="totalPages"
              @change="onPageChange"
            />
          </template>
        </section>
      </template>
    </div>

    <!-- ============ 弹窗：统一挂载在页面底部，避免互相嵌套（上传弹窗已提升到 App.vue 全局） ============ -->
    <EditProfileDialog
      v-model="editProfileVisible"
      :profile="profile"
      @saved="handleUserSaved"
    />

    <EditMediaDialog
      v-model="editMediaVisible"
      :media="editingMedia"
      @saved="handleMediaSaved"
    />

    <PreviewDialog
      :model-value="previewOpen"
      :media="previewMedia"
      :items="items"
      :is-self="isSelf"
      @update:model-value="onPreviewVisibility"
      @navigate="onPreviewNavigate"
      @stale="handlePreviewStale"
    />
  </div>
</template>

<style scoped>
.profile-page {
  padding: 20px 0 8px;
}

.profile-container {
  max-width: calc(1180px + var(--gutter) * 2);
}

.profile-reveal {
  animation: fade-in-up 0.5s var(--ease-out) both;
}

/* ---------------- 首屏骨架 ---------------- */

.hero-skeleton {
  border-radius: 34px;
  overflow: hidden;
  background: rgba(255, 253, 249, 0.72);
  border: 1px solid rgba(255, 255, 255, 0.72);
  box-shadow: var(--shadow-sm);
  backdrop-filter: blur(14px);
}

.hero-skeleton__banner {
  height: 196px;
  background: linear-gradient(
    100deg,
    rgba(233, 214, 194, 0.75) 20%,
    rgba(247, 237, 226, 0.95) 40%,
    rgba(233, 214, 194, 0.75) 60%
  );
  background-size: 220% 100%;
  animation: shimmer 1.5s linear infinite;
}

.hero-skeleton__body {
  display: flex;
  align-items: flex-start;
  gap: 22px;
  padding: 0 34px 30px;
}

.hero-skeleton__avatar {
  flex: none;
  width: 122px;
  height: 122px;
  margin-top: -54px;
  border-radius: 50%;
  background: #f3eadf;
  border: 5px solid #fffdf9;
  box-shadow: 0 12px 26px -20px rgba(60, 40, 20, 0.5);
  position: relative;
  z-index: 1;
}

.hero-skeleton__lines {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-top: 18px;
}

.hero-skeleton__line {
  display: block;
  height: 12px;
  border-radius: 999px;
  background: linear-gradient(
    100deg,
    rgba(232, 221, 207, 0.72) 20%,
    rgba(246, 239, 229, 0.95) 40%,
    rgba(232, 221, 207, 0.72) 60%
  );
  background-size: 220% 100%;
  animation: shimmer 1.5s linear infinite;
}

.hero-skeleton__line--sm {
  width: 110px;
  height: 9px;
}

.hero-skeleton__line--lg {
  width: min(280px, 68%);
  height: 26px;
  margin-top: 4px;
}

.hero-skeleton__line--md {
  width: min(380px, 88%);
  margin-top: 8px;
}

.skeleton-section {
  margin-top: 30px;
}

/* ---------------- 错误 / 404 卡片 ---------------- */

.profile-state-card {
  position: relative;
  overflow: hidden;
  margin-top: 12px;
  padding: 26px 24px 30px;
  border-radius: 34px;
  background: rgba(255, 253, 249, 0.76);
  border: 1px solid rgba(255, 255, 255, 0.76);
  box-shadow: var(--shadow-md);
  backdrop-filter: blur(18px);
  -webkit-backdrop-filter: blur(18px);
  text-align: center;
}

.profile-state-card::before {
  content: '';
  position: absolute;
  inset: 0;
  pointer-events: none;
  background:
    radial-gradient(420px 280px at 8% 0%, rgba(247, 208, 178, 0.42), transparent 68%),
    radial-gradient(420px 300px at 94% 100%, rgba(193, 211, 178, 0.4), transparent 68%);
}

.profile-state-card > * {
  position: relative;
}

.profile-state-card__eyebrow {
  padding-top: 6px;
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.24em;
  color: var(--muted-light);
}

.profile-state-card :deep(.empty-state) {
  padding-top: 8px;
  padding-bottom: 14px;
}

.profile-state-card__hint {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  justify-content: center;
  gap: 5px;
  padding: 7px 14px;
  border-radius: 999px;
  background: rgba(255, 253, 249, 0.72);
  border: 1px solid var(--line);
  color: var(--muted);
  font-size: 11.5px;
}

.profile-state-card__hint code {
  font-family: var(--font-mono);
  font-size: 11px;
  color: var(--ink-soft);
  word-break: break-all;
}

/* ---------------- 作品集 ---------------- */

.gallery {
  margin-top: 34px;
  scroll-margin-top: 92px;
}

.gallery__toolbar {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 14px 20px;
  margin-bottom: 20px;
}

.gallery__heading {
  min-width: 0;
}

.gallery__title-row {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 8px 12px;
  margin-top: 5px;
}

.gallery__title {
  font-family: var(--font-cn-display);
  font-size: clamp(25px, 2.4vw, 31px);
  font-weight: 700;
  line-height: 1.3;
  letter-spacing: 0.02em;
  color: var(--ink);
}

.gallery__count {
  color: var(--muted);
  font-size: 12px;
  letter-spacing: 0.03em;
  font-variant-numeric: tabular-nums;
}

.gallery__controls {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.segmented {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 4px;
  border-radius: 999px;
  background: rgba(255, 253, 249, 0.7);
  border: 1px solid rgba(255, 255, 255, 0.74);
  box-shadow:
    0 8px 22px -18px rgba(81, 54, 32, 0.4),
    0 1px 2px rgba(81, 54, 32, 0.03);
  backdrop-filter: blur(14px);
  -webkit-backdrop-filter: blur(14px);
}

.segmented__btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  height: 34px;
  padding: 0 13px;
  border-radius: 999px;
  font-size: 12.5px;
  font-weight: 600;
  letter-spacing: 0.02em;
  color: var(--muted);
  white-space: nowrap;
  transition:
    background-color 0.2s ease,
    color 0.2s ease,
    box-shadow 0.2s ease;
}

.segmented__btn .el-icon {
  font-size: 13px;
}

.segmented__btn:hover:not(.is-active) {
  color: var(--ink);
  background: rgba(74, 54, 38, 0.055);
}

.segmented__btn:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

.segmented__btn.is-active {
  background: var(--ink);
  color: #fff9f0;
  box-shadow: 0 8px 16px -10px rgba(45, 37, 31, 0.65);
}

.segmented--sort .segmented__btn.is-active {
  background: var(--accent-wash);
  color: var(--accent-strong);
  box-shadow: inset 0 0 0 1px rgba(198, 95, 62, 0.2);
}

.gallery-state {
  border-radius: 28px;
  background: rgba(255, 253, 249, 0.62);
  border: 1px solid rgba(255, 255, 255, 0.68);
  box-shadow: var(--shadow-sm);
  backdrop-filter: blur(14px);
  -webkit-backdrop-filter: blur(14px);
}

.gallery :deep(.pagination) {
  margin-top: 36px;
}

/* ---------------- 响应式 ---------------- */

@media (max-width: 760px) {
  .profile-page {
    padding-top: 12px;
  }

  .hero-skeleton {
    border-radius: 25px;
  }

  .hero-skeleton__banner {
    height: 132px;
  }

  .hero-skeleton__body {
    padding: 0 17px 22px;
    gap: 13px;
  }

  .hero-skeleton__avatar {
    width: 92px;
    height: 92px;
    margin-top: -42px;
    border-width: 4px;
  }

  .hero-skeleton__lines {
    padding-top: 12px;
    gap: 8px;
  }

  .hero-skeleton__line--lg {
    height: 20px;
  }

  .skeleton-section {
    margin-top: 22px;
  }

  .profile-state-card {
    border-radius: 25px;
    padding: 16px 10px 22px;
    margin-top: 4px;
  }

  .gallery {
    margin-top: 24px;
  }

  .gallery__toolbar {
    align-items: flex-start;
    gap: 12px;
    margin-bottom: 14px;
  }

  .gallery__controls {
    width: 100%;
    flex-direction: column;
    align-items: stretch;
    gap: 7px;
  }

  .segmented {
    width: 100%;
  }

  .segmented__btn {
    flex: 1 1 0;
    height: 36px;
    padding: 0 6px;
    font-size: 12px;
  }

  .gallery-state {
    border-radius: 22px;
  }

  .gallery :deep(.pagination) {
    margin-top: 26px;
  }
}

@media (max-width: 360px) {
  .segmented__btn {
    font-size: 11.5px;
    gap: 3px;
  }

  .segmented__btn .el-icon {
    display: none;
  }
}
</style>
