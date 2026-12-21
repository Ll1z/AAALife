<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ArrowRight,
  Calendar,
  Check,
  Clock,
  Message,
  Refresh,
  UserFilled,
} from '@element-plus/icons-vue'
import type { FriendApplyVO, FriendVO } from '@/types/api'
import {
  acceptFriendRequest,
  cancelFriendRequest,
  listFriendRequests,
  listFriends,
  rejectFriendRequest,
  removeFriend,
} from '@/api/friends'
import { toApiError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { formatDateTimeCN } from '@/utils/format'
import { confirmRemoveFriend } from '@/utils/friends'
import UserAvatar from '@/components/UserAvatar.vue'
import EmptyState from '@/components/EmptyState.vue'

type TabName = 'friends' | 'requests'
type LoadMode = 'skeleton' | 'silent'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

/** 两个 Tab 与 URL query 同步：?tab=requests 直达/刷新保持；默认「我的好友」 */
const activeTab = ref<TabName>(route.query.tab === 'requests' ? 'requests' : 'friends')

/* ------------------------------ 我的好友 ------------------------------ */

const friends = ref<FriendVO[]>([])
const friendTotal = ref(0)
const friendsLoading = ref(true)
const friendsError = ref('')
const friendsLoaded = ref(false)
let friendsSeq = 0

/* ------------------------------ 好友申请 ------------------------------ */

const incoming = ref<FriendApplyVO[]>([])
const outgoing = ref<FriendApplyVO[]>([])
const requestsLoading = ref(true)
const requestsError = ref('')
const requestsLoaded = ref(false)
let requestsSeq = 0

const incomingCount = computed(() => incoming.value.length)
const outgoingCount = computed(() => outgoing.value.length)
const requestTotal = computed(() => incomingCount.value + outgoingCount.value)

/** 当前正在执行的动作（如 accept-12 / remove-3），用于按钮 loading 与全页防重复点击 */
const actingKey = ref<string | null>(null)
const actionBusy = computed(() => actingKey.value !== null)

const EMPTY_FRIENDS_DESC =
  '打开对方主页，点「加好友」发送申请（无需搜索）。\n对方同意后就会出现在这里，你们也可以互相看到「仅好友」的拾光。'
const EMPTY_REQUESTS_DESC =
  '当有人通过你的主页向你发送好友申请，或你向别人发出申请后，都会出现在这里。\n想认识新朋友？打开对方的主页，点「加好友」即可。'

/* ------------------------------ 加载（骨架 / 静默刷新） ------------------------------ */

async function loadFriends(mode: LoadMode = 'silent'): Promise<boolean> {
  const seq = ++friendsSeq
  if (mode === 'skeleton' || !friendsLoaded.value) friendsLoading.value = true
  friendsError.value = ''
  try {
    const result = await listFriends()
    if (seq !== friendsSeq) return false
    friends.value = Array.isArray(result.items) ? result.items : []
    friendTotal.value =
      typeof result.total === 'number' && Number.isFinite(result.total)
        ? result.total
        : friends.value.length
    friendsLoaded.value = true
    return true
  } catch (error) {
    if (seq !== friendsSeq) return false
    const apiError = toApiError(error)
    if (apiError.status !== 401) {
      friendsError.value = apiError.message || '好友列表加载失败，请稍后重试'
    }
    return false
  } finally {
    if (seq === friendsSeq) friendsLoading.value = false
  }
}

async function loadRequests(mode: LoadMode = 'silent'): Promise<boolean> {
  const seq = ++requestsSeq
  if (mode === 'skeleton' || !requestsLoaded.value) requestsLoading.value = true
  requestsError.value = ''
  try {
    const result = await listFriendRequests()
    if (seq !== requestsSeq) return false
    incoming.value = Array.isArray(result.incoming) ? result.incoming : []
    outgoing.value = Array.isArray(result.outgoing) ? result.outgoing : []
    requestsLoaded.value = true
    return true
  } catch (error) {
    if (seq !== requestsSeq) return false
    const apiError = toApiError(error)
    if (apiError.status !== 401) {
      requestsError.value = apiError.message || '好友申请加载失败，请稍后重试'
    }
    return false
  } finally {
    if (seq === requestsSeq) requestsLoading.value = false
  }
}

function retryFriends(): void {
  void loadFriends('skeleton')
}

function retryRequests(): void {
  void loadRequests('skeleton')
}

/**
 * 动作结束后的静默刷新：好友列表 + 申请列表（含计数）。
 * 不展示骨架，避免操作后页面闪烁；任何错误都会进入对应 Tab 的错误态。
 */
async function refreshAfterAction(): Promise<void> {
  await Promise.all([loadFriends('silent'), loadRequests('silent')])
}

/* ------------------------------ Tab / URL ------------------------------ */

function setTab(tab: TabName): void {
  if (activeTab.value === tab) return
  activeTab.value = tab
  void router
    .replace({ query: tab === 'requests' ? { tab: 'requests' } : {} })
    .catch(() => undefined)
}

watch(
  () => route.query.tab,
  (tab) => {
    const next: TabName = tab === 'requests' ? 'requests' : 'friends'
    if (next !== activeTab.value) activeTab.value = next
  },
)

function onTabKeydown(event: KeyboardEvent, current: TabName): void {
  if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') return
  event.preventDefault()
  const next: TabName = current === 'friends' ? 'requests' : 'friends'
  setTab(next)
  void nextTick(() => {
    document
      .getElementById(next === 'friends' ? 'friends-tab-friends' : 'friends-tab-requests')
      ?.focus()
  })
}

const liveStatus = computed(() => {
  if (activeTab.value === 'friends') {
    if (friendsLoading.value) return '正在加载好友列表…'
    if (friendsError.value) return '好友列表加载失败'
    return friendsLoaded.value ? `共 ${friends.value.length} 位好友` : ''
  }
  if (requestsLoading.value) return '正在加载好友申请…'
  if (requestsError.value) return '好友申请加载失败'
  return requestsLoaded.value
    ? `收到 ${incomingCount.value} 份申请，已发出 ${outgoingCount.value} 份申请`
    : ''
})

/* ------------------------------ 操作：同意 / 拒绝 / 撤销 / 删除 ------------------------------ */

async function handleActionFailure(error: unknown): Promise<void> {
  const apiError = toApiError(error)
  if (apiError.status === 401) {
    // 401 已由 Axios 单飞 refresh / 跳转登录统一处理
    return
  }
  ElMessage.error(apiError.message || '操作失败，请稍后重试')
  // 409（申请已处理/已撤销/关系已变化）、403、404、网络错误：以服务端为准重拉两个列表
  await refreshAfterAction()
}

async function handleAccept(apply: FriendApplyVO): Promise<void> {
  if (actingKey.value) return
  actingKey.value = `accept-${apply.id}`
  try {
    await acceptFriendRequest(apply.id)
    ElMessage.success('已同意好友申请，对方已加入你的好友列表')
    // 先本地移除以即时反馈，再静默刷新（以服务端结果为准；好友列表会新增对方）
    incoming.value = incoming.value.filter((item) => item.id !== apply.id)
    await refreshAfterAction()
  } catch (error) {
    await handleActionFailure(error)
  } finally {
    actingKey.value = null
  }
}

async function handleReject(apply: FriendApplyVO): Promise<void> {
  if (actingKey.value) return
  actingKey.value = `reject-${apply.id}`
  try {
    await rejectFriendRequest(apply.id)
    ElMessage.success('已拒绝好友申请')
    incoming.value = incoming.value.filter((item) => item.id !== apply.id)
    await refreshAfterAction()
  } catch (error) {
    await handleActionFailure(error)
  } finally {
    actingKey.value = null
  }
}

async function handleCancel(apply: FriendApplyVO): Promise<void> {
  if (actingKey.value) return
  actingKey.value = `cancel-${apply.id}`
  try {
    await cancelFriendRequest(apply.id)
    ElMessage.success('已撤销好友申请')
    outgoing.value = outgoing.value.filter((item) => item.id !== apply.id)
    await refreshAfterAction()
  } catch (error) {
    await handleActionFailure(error)
  } finally {
    actingKey.value = null
  }
}

async function handleRemoveFriend(friend: FriendVO): Promise<void> {
  if (actingKey.value) return
  const confirmed = await confirmRemoveFriend(friend.nickname || friend.username)
  if (!confirmed) return
  if (actingKey.value) return
  actingKey.value = `remove-${friend.id}`
  try {
    await removeFriend(friend.id)
    ElMessage.success('已删除好友，双方的仅好友可见素材将不再互相可见')
    friends.value = friends.value.filter((item) => item.id !== friend.id)
    friendTotal.value = Math.max(0, friendTotal.value - 1)
    await refreshAfterAction()
  } catch (error) {
    await handleActionFailure(error)
  } finally {
    actingKey.value = null
  }
}

/* ------------------------------ 导航与生命周期 ------------------------------ */

function goMyProfile(): void {
  if (auth.user) {
    void router.push({ name: 'profile', params: { username: auth.user.username } })
  } else {
    void router.push('/')
  }
}

onMounted(() => {
  // 首屏并行拉取两个 Tab 的数据，便于展示 Tab 计数；错误状态各自独立
  void loadFriends('skeleton')
  void loadRequests('skeleton')
})

onBeforeUnmount(() => {
  friendsSeq += 1
  requestsSeq += 1
  actingKey.value = null
})
</script>

<template>
  <div class="friends-page">
    <div class="container friends-container">
      <!-- ============ 页面头部 ============ -->
      <section class="friends-hero" aria-labelledby="friends-page-title">
        <div class="friends-hero__copy">
          <p class="eyebrow">MY CIRCLE · 好友管理</p>
          <h1 id="friends-page-title" class="friends-hero__title">把重要的人，留在拾光里。</h1>
          <p class="friends-hero__desc">
            好友可以看见你设置为「仅好友」的拾光；解除好友后，双方会立即看不到对方的仅好友可见素材。在对方的主页点「加好友」发送申请，无需搜索。
          </p>
          <div
            v-if="friendsLoaded || requestsLoaded"
            class="friends-hero__stats"
            aria-label="好友概况"
          >
            <span v-if="friendsLoaded" class="friends-stat">
              <el-icon><UserFilled /></el-icon>
              好友 <strong>{{ friendTotal }}</strong> 位
            </span>
            <span
              v-if="requestsLoaded"
              class="friends-stat"
              :class="{ 'is-alert': incomingCount > 0 }"
            >
              <el-icon><Message /></el-icon>
              待处理申请 <strong>{{ incomingCount }}</strong> 份
            </span>
            <span v-if="requestsLoaded && outgoingCount > 0" class="friends-stat">
              <el-icon><Clock /></el-icon>
              已发出 <strong>{{ outgoingCount }}</strong> 份
            </span>
          </div>
        </div>

        <div class="friends-hero__art" aria-hidden="true">
          <svg viewBox="0 0 220 170" fill="none" xmlns="http://www.w3.org/2000/svg">
            <circle cx="110" cy="86" r="72" fill="#fbe9dd" opacity="0.55" />
            <circle
              cx="110"
              cy="86"
              r="56"
              stroke="#dba983"
              stroke-opacity="0.35"
              stroke-width="1.4"
              stroke-dasharray="2 7"
            />
            <g transform="rotate(-7 72 84)">
              <rect
                x="36"
                y="50"
                width="76"
                height="86"
                rx="18"
                fill="#fffdf9"
                stroke="#e5d3c2"
                stroke-width="1.4"
              />
              <circle cx="74" cy="82" r="22" fill="#e7bc9e" />
              <circle cx="74" cy="75" r="8" fill="#fff6e8" />
              <path d="M56 102 c3 -11 10 -16 18 -16 s15 5 18 16" fill="#fff6e8" />
              <rect x="54" y="116" width="40" height="5" rx="2.5" fill="#ecdccb" />
            </g>
            <g transform="rotate(8 146 90)">
              <rect
                x="108"
                y="58"
                width="76"
                height="86"
                rx="18"
                fill="#fffdf9"
                stroke="#e5d3c2"
                stroke-width="1.4"
              />
              <circle cx="146" cy="90" r="22" fill="#b4c7a7" />
              <circle cx="146" cy="83" r="8" fill="#fff6e8" />
              <path d="M128 110 c3 -11 10 -16 18 -16 s15 5 18 16" fill="#fff6e8" />
              <rect x="126" y="124" width="40" height="5" rx="2.5" fill="#dce5d3" />
            </g>
            <path
              d="M110 74 c-5 -8 -17 -5 -17 4 c0 8 10 13 17 19 c7 -6 17 -11 17 -19 c0 -9 -12 -12 -17 -4z"
              fill="#c65f3e"
            />
            <path
              d="M30 36 l2 4.2 4.5 .6 -3.3 3.2 .8 4.4 -4 -2.2 -4 2.2 .8 -4.4 -3.3 -3.2 4.5 -.6z"
              fill="#e0b276"
            />
            <circle cx="188" cy="42" r="4" fill="#d9b7a0" />
            <circle cx="194" cy="138" r="3" fill="#bccdb1" />
            <path
              d="M28 130 q 9 -7 18 0"
              stroke="#d9b69c"
              stroke-width="1.6"
              stroke-linecap="round"
            />
          </svg>
        </div>
      </section>

      <p class="sr-only" role="status" aria-live="polite">{{ liveStatus }}</p>

      <!-- ============ Tab 栏 ============ -->
      <div class="friends-tabs-row">
        <div class="friends-tabs" role="tablist" aria-label="好友管理">
          <button
            id="friends-tab-friends"
            type="button"
            role="tab"
            class="friends-tab"
            :class="{ 'is-active': activeTab === 'friends' }"
            :aria-selected="activeTab === 'friends'"
            aria-controls="friends-panel-friends"
            :tabindex="activeTab === 'friends' ? 0 : -1"
            @click="setTab('friends')"
            @keydown="onTabKeydown($event, 'friends')"
          >
            <el-icon><UserFilled /></el-icon>
            <span>我的好友</span>
            <span v-if="friendsLoaded" class="friends-tab__count" aria-hidden="true">
              {{ friendTotal }}
            </span>
          </button>
          <button
            id="friends-tab-requests"
            type="button"
            role="tab"
            class="friends-tab"
            :class="{ 'is-active': activeTab === 'requests' }"
            :aria-selected="activeTab === 'requests'"
            aria-controls="friends-panel-requests"
            :tabindex="activeTab === 'requests' ? 0 : -1"
            @click="setTab('requests')"
            @keydown="onTabKeydown($event, 'requests')"
          >
            <el-icon><Message /></el-icon>
            <span>好友申请</span>
            <span
              v-if="requestsLoaded"
              class="friends-tab__count"
              :class="{ 'is-alert': incomingCount > 0 }"
              aria-hidden="true"
            >
              {{ requestTotal }}
            </span>
          </button>
        </div>
        <p class="friends-tabs-hint">不提供搜索 · 通过对方主页「加好友」建立联系</p>
      </div>

      <!-- ============ 我的好友 ============ -->
      <section
        v-show="activeTab === 'friends'"
        id="friends-panel-friends"
        class="friends-panel"
        role="tabpanel"
        aria-labelledby="friends-tab-friends"
      >
        <!-- 加载骨架 -->
        <div v-if="friendsLoading" class="friend-skeleton-grid" aria-hidden="true">
          <div v-for="index in 4" :key="index" class="friend-skeleton">
            <span class="friend-skeleton__avatar"></span>
            <div class="friend-skeleton__lines">
              <span class="friend-skeleton__line friend-skeleton__line--name"></span>
              <span class="friend-skeleton__line friend-skeleton__line--handle"></span>
              <span class="friend-skeleton__line friend-skeleton__line--bio"></span>
            </div>
            <span class="friend-skeleton__pill"></span>
          </div>
        </div>

        <!-- 加载失败 -->
        <div v-else-if="friendsError" class="friends-state-card">
          <EmptyState
            variant="error"
            title="好友列表没有加载出来"
            :description="friendsError"
          >
            <el-button type="primary" :icon="Refresh" @click="retryFriends">重新加载</el-button>
          </EmptyState>
        </div>

        <!-- 空态 -->
        <div v-else-if="friends.length === 0" class="friends-state-card">
          <EmptyState
            variant="empty"
            title="还没有好友"
            :description="EMPTY_FRIENDS_DESC"
          >
            <el-button type="primary" :icon="UserFilled" @click="goMyProfile">
              回到我的主页
            </el-button>
            <el-button
              v-if="incomingCount > 0"
              class="btn-soft"
              @click="setTab('requests')"
            >
              查看 {{ incomingCount }} 份待处理申请
            </el-button>
          </EmptyState>
        </div>

        <!-- 好友卡片（桌面双列 / 手机单列） -->
        <div v-else class="friends-grid">
          <article v-for="friend in friends" :key="friend.id" class="friend-card">
            <RouterLink
              :to="{ name: 'profile', params: { username: friend.username } }"
              class="friend-card__person"
              :aria-label="`查看 ${friend.nickname || friend.username} 的主页`"
            >
              <span class="friend-card__avatar">
                <UserAvatar
                  :src="friend.avatarUrl"
                  :name="friend.nickname || friend.username"
                  :size="58"
                  decorative
                />
              </span>
              <span class="friend-card__main">
                <span class="friend-card__name-row">
                  <span class="friend-card__name">{{ friend.nickname || friend.username }}</span>
                  <span class="friend-since-badge">
                    <el-icon><Check /></el-icon>
                    好友
                  </span>
                </span>
                <span class="friend-card__handle">@{{ friend.username }}</span>
              </span>
            </RouterLink>

            <p class="friend-card__bio" :class="{ 'is-empty': !(friend.bio || '').trim() }">
              {{ (friend.bio || '').trim() || '这个人很安静，还没有留下简介。' }}
            </p>

            <div class="friend-card__foot">
              <span class="friend-card__meta">
                <el-icon><Calendar /></el-icon>
                成为好友于 {{ formatDateTimeCN(friend.becameFriendsAt) }}
              </span>
              <div class="friend-card__actions">
                <RouterLink
                  :to="{ name: 'profile', params: { username: friend.username } }"
                  class="friend-home-link"
                >
                  查看主页
                  <el-icon><ArrowRight /></el-icon>
                </RouterLink>
                <el-button
                  class="btn-soft friend-remove-btn"
                  size="small"
                  :loading="actingKey === `remove-${friend.id}`"
                  :disabled="actionBusy"
                  @click="handleRemoveFriend(friend)"
                >
                  删除好友
                </el-button>
              </div>
            </div>
          </article>
        </div>
      </section>

      <!-- ============ 好友申请 ============ -->
      <section
        v-show="activeTab === 'requests'"
        id="friends-panel-requests"
        class="friends-panel"
        role="tabpanel"
        aria-labelledby="friends-tab-requests"
      >
        <!-- 加载骨架 -->
        <div v-if="requestsLoading" class="friend-skeleton-list" aria-hidden="true">
          <div v-for="index in 4" :key="index" class="friend-skeleton">
            <span class="friend-skeleton__avatar"></span>
            <div class="friend-skeleton__lines">
              <span class="friend-skeleton__line friend-skeleton__line--name"></span>
              <span class="friend-skeleton__line friend-skeleton__line--handle"></span>
              <span class="friend-skeleton__line friend-skeleton__line--bio"></span>
            </div>
            <span class="friend-skeleton__pill"></span>
          </div>
        </div>

        <!-- 加载失败 -->
        <div v-else-if="requestsError" class="friends-state-card">
          <EmptyState
            variant="error"
            title="好友申请没有加载出来"
            :description="requestsError"
          >
            <el-button type="primary" :icon="Refresh" @click="retryRequests">重新加载</el-button>
          </EmptyState>
        </div>

        <!-- 空态：无任何申请 -->
        <div v-else-if="requestTotal === 0" class="friends-state-card">
          <EmptyState
            variant="empty"
            title="暂时没有待处理的好友申请"
            :description="EMPTY_REQUESTS_DESC"
          >
            <el-button type="primary" :icon="UserFilled" @click="goMyProfile">
              回到我的主页
            </el-button>
            <el-button
              v-if="friends.length > 0"
              class="btn-soft"
              @click="setTab('friends')"
            >
              查看我的好友
            </el-button>
          </EmptyState>
        </div>

        <template v-else>
          <!-- 收到的申请 -->
          <div class="request-group">
            <div class="request-group__head">
              <div class="request-group__title-wrap">
                <span class="request-group__icon is-incoming" aria-hidden="true">
                  <el-icon><Message /></el-icon>
                </span>
                <div class="request-group__titles">
                  <h2 class="request-group__title">收到的申请</h2>
                  <p class="request-group__hint">
                    同意后你们将互为好友，并可以看见对方的「仅好友」素材
                  </p>
                </div>
              </div>
              <span
                class="request-group__count"
                :class="{ 'is-alert': incomingCount > 0 }"
                :aria-label="`收到 ${incomingCount} 份申请`"
              >
                {{ incomingCount }}
              </span>
            </div>

            <div v-if="incoming.length === 0" class="request-group__empty">
              暂时没有收到新的好友申请
            </div>
            <div v-else class="request-list">
              <article
                v-for="apply in incoming"
                :key="apply.id"
                class="request-card request-card--incoming"
              >
                <RouterLink
                  :to="{ name: 'profile', params: { username: apply.fromUser.username } }"
                  class="request-card__person"
                  :aria-label="`查看 ${apply.fromUser.nickname || apply.fromUser.username} 的主页`"
                >
                  <span class="request-card__avatar">
                    <UserAvatar
                      :src="apply.fromUser.avatarUrl"
                      :name="apply.fromUser.nickname || apply.fromUser.username"
                      :size="52"
                      decorative
                    />
                  </span>
                  <span class="request-card__info">
                    <span class="request-card__name-row">
                      <span class="request-card__name">
                        {{ apply.fromUser.nickname || apply.fromUser.username }}
                      </span>
                      <span class="request-tag request-tag--incoming">想加你为好友</span>
                    </span>
                    <span class="request-card__handle">@{{ apply.fromUser.username }}</span>
                    <span class="request-card__time">
                      <el-icon><Clock /></el-icon>
                      {{ formatDateTimeCN(apply.createdAt) }} 发来申请
                    </span>
                  </span>
                </RouterLink>

                <div class="request-card__actions">
                  <el-button
                    class="btn-soft request-btn"
                    :loading="actingKey === `reject-${apply.id}`"
                    :disabled="actionBusy"
                    @click="handleReject(apply)"
                  >
                    拒绝
                  </el-button>
                  <el-button
                    type="primary"
                    class="request-btn"
                    :loading="actingKey === `accept-${apply.id}`"
                    :disabled="actionBusy"
                    @click="handleAccept(apply)"
                  >
                    同意
                  </el-button>
                </div>
              </article>
            </div>
          </div>

          <!-- 我发出的申请 -->
          <div class="request-group">
            <div class="request-group__head">
              <div class="request-group__title-wrap">
                <span class="request-group__icon is-outgoing" aria-hidden="true">
                  <el-icon><Clock /></el-icon>
                </span>
                <div class="request-group__titles">
                  <h2 class="request-group__title">我发出的申请</h2>
                  <p class="request-group__hint">等待对方处理；对方同意后即成为好友，也可以先撤销</p>
                </div>
              </div>
              <span
                class="request-group__count"
                :aria-label="`已发出 ${outgoingCount} 份申请`"
              >
                {{ outgoingCount }}
              </span>
            </div>

            <div v-if="outgoing.length === 0" class="request-group__empty">
              还没有发出的申请，去对方主页点「加好友」吧
            </div>
            <div v-else class="request-list">
              <article
                v-for="apply in outgoing"
                :key="apply.id"
                class="request-card request-card--outgoing"
              >
                <RouterLink
                  :to="{ name: 'profile', params: { username: apply.toUser.username } }"
                  class="request-card__person"
                  :aria-label="`查看 ${apply.toUser.nickname || apply.toUser.username} 的主页`"
                >
                  <span class="request-card__avatar">
                    <UserAvatar
                      :src="apply.toUser.avatarUrl"
                      :name="apply.toUser.nickname || apply.toUser.username"
                      :size="52"
                      decorative
                    />
                  </span>
                  <span class="request-card__info">
                    <span class="request-card__name-row">
                      <span class="request-card__name">
                        {{ apply.toUser.nickname || apply.toUser.username }}
                      </span>
                      <span class="request-tag request-tag--outgoing">等待对方处理</span>
                    </span>
                    <span class="request-card__handle">@{{ apply.toUser.username }}</span>
                    <span class="request-card__time">
                      <el-icon><Clock /></el-icon>
                      {{ formatDateTimeCN(apply.createdAt) }} 发出申请
                    </span>
                  </span>
                </RouterLink>

                <div class="request-card__actions">
                  <el-button
                    class="btn-soft request-btn"
                    :loading="actingKey === `cancel-${apply.id}`"
                    :disabled="actionBusy"
                    @click="handleCancel(apply)"
                  >
                    撤销申请
                  </el-button>
                </div>
              </article>
            </div>
          </div>
        </template>
      </section>
    </div>
  </div>
</template>

<style scoped>
.friends-page {
  padding: 18px 0 10px;
}

.friends-container {
  max-width: calc(1040px + var(--gutter) * 2);
}

/* ---------------- 页面头部 ---------------- */

.friends-hero {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
  padding: 30px 36px;
  border-radius: 32px;
  overflow: hidden;
  background:
    radial-gradient(480px 300px at 92% 0%, rgba(244, 205, 180, 0.55), transparent 68%),
    radial-gradient(380px 260px at 4% 100%, rgba(194, 212, 180, 0.46), transparent 70%),
    linear-gradient(135deg, rgba(255, 253, 249, 0.94), rgba(251, 240, 231, 0.86));
  border: 1px solid rgba(255, 255, 255, 0.8);
  box-shadow:
    0 28px 64px -38px rgba(78, 51, 30, 0.44),
    0 2px 8px rgba(78, 51, 30, 0.04);
  backdrop-filter: blur(18px);
  -webkit-backdrop-filter: blur(18px);
  animation: fade-in-up 0.5s var(--ease-out) both;
}

.friends-hero__copy {
  position: relative;
  z-index: 1;
  min-width: 0;
  max-width: 640px;
}

.friends-hero__title {
  margin-top: 9px;
  font-family: var(--font-cn-display);
  font-size: clamp(30px, 3.4vw, 40px);
  font-weight: 700;
  line-height: 1.32;
  letter-spacing: 0.02em;
  color: var(--ink);
  text-wrap: balance;
}

.friends-hero__desc {
  margin-top: 11px;
  max-width: 560px;
  font-size: 13px;
  line-height: 1.9;
  color: var(--ink-soft);
  letter-spacing: 0.01em;
}

.friends-hero__stats {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 16px;
}

.friends-stat {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 30px;
  padding: 0 12px;
  border-radius: 999px;
  background: rgba(255, 253, 249, 0.82);
  border: 1px solid var(--line);
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1;
  letter-spacing: 0.02em;
  white-space: nowrap;
}

.friends-stat .el-icon {
  font-size: 13px;
  color: var(--accent);
}

.friends-stat strong {
  color: var(--ink);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  margin: 0 1px;
}

.friends-stat.is-alert {
  background: var(--accent-wash);
  border-color: rgba(198, 95, 62, 0.24);
  color: var(--accent-strong);
}

.friends-stat.is-alert strong {
  color: var(--accent-strong);
}

.friends-hero__art {
  position: relative;
  z-index: 1;
  flex: none;
  width: 188px;
  margin-right: 2px;
}

.friends-hero__art svg {
  display: block;
  width: 100%;
  height: auto;
  overflow: visible;
  filter: drop-shadow(0 18px 22px rgba(96, 60, 34, 0.12));
}

/* ---------------- Tab 栏 ---------------- */

.friends-tabs-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px 16px;
  margin: 24px 2px 18px;
}

.friends-tabs {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 5px;
  border-radius: 999px;
  background: rgba(255, 253, 249, 0.74);
  border: 1px solid rgba(255, 255, 255, 0.78);
  box-shadow:
    0 10px 26px -20px rgba(81, 54, 32, 0.42),
    0 1px 2px rgba(81, 54, 32, 0.03);
  backdrop-filter: blur(14px);
  -webkit-backdrop-filter: blur(14px);
}

.friends-tab {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  height: 42px;
  padding: 0 18px;
  border-radius: 999px;
  font-size: 13.5px;
  font-weight: 600;
  letter-spacing: 0.02em;
  color: var(--muted);
  white-space: nowrap;
  transition:
    background-color 0.22s ease,
    color 0.22s ease,
    box-shadow 0.22s ease;
}

.friends-tab .el-icon {
  font-size: 15px;
}

.friends-tab:hover:not(.is-active) {
  color: var(--ink);
  background: rgba(74, 54, 38, 0.055);
}

.friends-tab:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

.friends-tab.is-active {
  background: var(--ink);
  color: #fff9f0;
  box-shadow: 0 10px 22px -14px rgba(45, 37, 31, 0.68);
}

.friends-tab__count {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 22px;
  height: 21px;
  padding: 0 6px;
  border-radius: 999px;
  background: rgba(74, 54, 38, 0.08);
  color: var(--ink-soft);
  font-size: 11px;
  font-weight: 700;
  line-height: 1;
  font-variant-numeric: tabular-nums;
  transition:
    background-color 0.22s ease,
    color 0.22s ease;
}

.friends-tab__count.is-alert {
  background: var(--accent);
  color: #fff9f0;
}

.friends-tab.is-active .friends-tab__count {
  background: rgba(255, 249, 240, 0.18);
  color: #fff9f0;
}

.friends-tab.is-active .friends-tab__count.is-alert {
  background: var(--accent);
  color: #fff9f0;
}

.friends-tabs-hint {
  color: var(--muted-light);
  font-size: 11.5px;
  letter-spacing: 0.02em;
}

/* ---------------- 面板 / 空错态 ---------------- */

.friends-panel {
  animation: fade-in-up 0.34s var(--ease-out) both;
}

.friends-state-card {
  border-radius: 28px;
  background: rgba(255, 253, 249, 0.66);
  border: 1px solid rgba(255, 255, 255, 0.74);
  box-shadow: var(--shadow-sm);
  backdrop-filter: blur(14px);
  -webkit-backdrop-filter: blur(14px);
  overflow: hidden;
}

/* ---------------- 骨架 ---------------- */

.friend-skeleton-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}

.friend-skeleton-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.friend-skeleton {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 20px 22px;
  border-radius: 24px;
  background: rgba(255, 253, 249, 0.72);
  border: 1px solid rgba(255, 255, 255, 0.74);
  box-shadow: var(--shadow-sm);
}

.friend-skeleton__avatar {
  flex: none;
  width: 56px;
  height: 56px;
  border-radius: 50%;
}

.friend-skeleton__lines {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.friend-skeleton__line {
  display: block;
  height: 11px;
  border-radius: 999px;
}

.friend-skeleton__line--name {
  width: 42%;
  height: 15px;
}

.friend-skeleton__line--handle {
  width: 28%;
}

.friend-skeleton__line--bio {
  width: 74%;
}

.friend-skeleton__pill {
  flex: none;
  width: 76px;
  height: 32px;
  border-radius: 999px;
}

.friend-skeleton__avatar,
.friend-skeleton__line,
.friend-skeleton__pill {
  background: linear-gradient(
    100deg,
    rgba(232, 221, 207, 0.72) 20%,
    rgba(246, 239, 229, 0.95) 40%,
    rgba(232, 221, 207, 0.72) 60%
  );
  background-size: 220% 100%;
  animation: shimmer 1.5s linear infinite;
}

/* ---------------- 好友卡片 ---------------- */

.friends-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}

.friend-card {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 11px;
  padding: 20px 22px 15px;
  border-radius: 24px;
  background: rgba(255, 253, 249, 0.86);
  border: 1px solid rgba(255, 255, 255, 0.78);
  box-shadow:
    0 10px 26px -22px rgba(81, 54, 32, 0.36),
    0 1px 2px rgba(81, 54, 32, 0.03);
  transition:
    transform 0.32s var(--ease-out),
    box-shadow 0.32s ease,
    border-color 0.3s ease;
  overflow: hidden;
}

.friend-card::before {
  content: '';
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  height: 3px;
  background: linear-gradient(90deg, var(--accent) 0%, rgba(217, 138, 134, 0.6) 42%, transparent 85%);
  opacity: 0.55;
  transition: opacity 0.3s ease;
}

.friend-card:hover {
  transform: translateY(-4px);
  border-color: rgba(255, 255, 255, 0.98);
  box-shadow:
    0 26px 50px -26px rgba(81, 54, 32, 0.42),
    0 4px 12px rgba(81, 54, 32, 0.05);
}

.friend-card:hover::before {
  opacity: 1;
}

.friend-card__person {
  display: flex;
  align-items: center;
  gap: 13px;
  min-width: 0;
  border-radius: 16px;
  outline: none;
}

.friend-card__person:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 4px;
}

.friend-card__avatar {
  flex: none;
  display: inline-flex;
  border-radius: 50%;
  box-shadow:
    0 0 0 3px rgba(255, 253, 249, 0.95),
    0 0 0 4px rgba(198, 95, 62, 0.16),
    0 10px 18px -12px rgba(60, 40, 24, 0.45);
  transition: transform 0.28s var(--ease-spring);
}

.friend-card__person:hover .friend-card__avatar {
  transform: rotate(-4deg) scale(1.04);
}

.friend-card__main {
  display: flex;
  flex-direction: column;
  min-width: 0;
  gap: 1px;
}

.friend-card__name-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 8px;
  min-width: 0;
}

.friend-card__name {
  font-family: var(--font-cn-display);
  font-size: 23px;
  font-weight: 700;
  line-height: 1.32;
  letter-spacing: 0.015em;
  color: var(--ink);
  overflow-wrap: anywhere;
}

.friend-since-badge {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  height: 20px;
  padding: 0 8px;
  border-radius: 999px;
  background: var(--gold-wash);
  color: #8a6225;
  border: 1px solid rgba(189, 146, 80, 0.26);
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.04em;
  white-space: nowrap;
  flex: none;
}

.friend-since-badge .el-icon {
  font-size: 10px;
}

.friend-card__handle {
  font-family: var(--font-mono);
  font-size: 10.5px;
  line-height: 1.5;
  letter-spacing: 0.02em;
  color: var(--muted);
}

.friend-card__bio {
  font-size: 12.5px;
  line-height: 1.8;
  color: var(--ink-soft);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  min-height: 2.9em;
  overflow-wrap: anywhere;
}

.friend-card__bio.is-empty {
  color: var(--muted-light);
  font-style: italic;
}

.friend-card__foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 10px;
  margin-top: auto;
  padding-top: 11px;
  border-top: 1px dashed var(--line);
}

.friend-card__meta {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 10.5px;
  color: var(--muted);
  letter-spacing: 0.015em;
  line-height: 1.5;
}

.friend-card__meta .el-icon {
  font-size: 12px;
  color: var(--muted-light);
}

.friend-card__actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  margin-left: auto;
}

.friend-home-link {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  height: 32px;
  padding: 0 11px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
  color: var(--accent-strong);
  transition:
    background-color 0.2s ease,
    color 0.2s ease;
}

.friend-home-link .el-icon {
  font-size: 11px;
  transition: transform 0.22s var(--ease-out);
}

.friend-home-link:hover {
  background: var(--accent-wash);
  color: var(--accent-deep);
}

.friend-home-link:hover .el-icon {
  transform: translateX(2px);
}

.el-button.friend-remove-btn {
  height: 32px;
  padding: 0 12px;
  font-size: 12px;
  --el-button-text-color: var(--danger);
  --el-button-hover-text-color: var(--danger-strong);
  --el-button-hover-bg-color: #fffaf8;
  --el-button-hover-border-color: rgba(182, 74, 60, 0.36);
}

/* ---------------- 好友申请分组 ---------------- */

.request-group + .request-group {
  margin-top: 28px;
}

.request-group__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 0 3px 12px;
}

.request-group__title-wrap {
  display: flex;
  align-items: center;
  gap: 11px;
  min-width: 0;
}

.request-group__icon {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 38px;
  height: 38px;
  border-radius: 12px;
  font-size: 18px;
}

.request-group__icon.is-incoming {
  background: var(--accent-wash);
  color: var(--accent-strong);
}

.request-group__icon.is-outgoing {
  background: var(--gold-wash);
  color: #8a6225;
}

.request-group__titles {
  min-width: 0;
}

.request-group__title {
  font-family: var(--font-cn-display);
  font-size: 23px;
  font-weight: 700;
  line-height: 1.3;
  letter-spacing: 0.02em;
  color: var(--ink);
}

.request-group__hint {
  margin-top: 2px;
  font-size: 11px;
  line-height: 1.6;
  color: var(--muted);
}

.request-group__count {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 32px;
  height: 28px;
  padding: 0 10px;
  border-radius: 999px;
  background: rgba(255, 253, 249, 0.8);
  border: 1px solid var(--line);
  color: var(--ink-soft);
  font-size: 12px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.request-group__count.is-alert {
  background: var(--accent);
  border-color: transparent;
  color: #fff9f0;
}

.request-group__empty {
  padding: 18px 20px;
  border-radius: 18px;
  border: 1px dashed var(--line-strong);
  background: rgba(255, 253, 249, 0.48);
  color: var(--muted);
  font-size: 12.5px;
  line-height: 1.6;
  text-align: center;
  letter-spacing: 0.02em;
}

.request-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.request-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  padding: 15px 20px;
  border-radius: 22px;
  background: rgba(255, 253, 249, 0.86);
  border: 1px solid rgba(255, 255, 255, 0.78);
  box-shadow:
    0 10px 26px -22px rgba(81, 54, 32, 0.36),
    0 1px 2px rgba(81, 54, 32, 0.03);
  transition:
    transform 0.3s var(--ease-out),
    box-shadow 0.3s ease,
    border-color 0.3s ease;
}

.request-card:hover {
  transform: translateY(-2px);
  border-color: rgba(255, 255, 255, 0.98);
  box-shadow:
    0 22px 44px -26px rgba(81, 54, 32, 0.42),
    0 3px 10px rgba(81, 54, 32, 0.045);
}

.request-card--incoming {
  background:
    linear-gradient(100deg, rgba(253, 243, 236, 0.92), rgba(255, 253, 249, 0.9));
}

.request-card--outgoing {
  background:
    linear-gradient(100deg, rgba(251, 245, 234, 0.9), rgba(255, 253, 249, 0.9));
}

.request-card__person {
  display: flex;
  align-items: center;
  gap: 12px;
  flex: 1;
  min-width: 0;
  border-radius: 16px;
  outline: none;
}

.request-card__person:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 4px;
}

.request-card__avatar {
  flex: none;
  display: inline-flex;
  border-radius: 50%;
  box-shadow:
    0 0 0 2.5px rgba(255, 253, 249, 0.95),
    0 0 0 3.5px rgba(198, 95, 62, 0.14),
    0 8px 16px -12px rgba(60, 40, 24, 0.42);
}

.request-card__info {
  display: flex;
  flex-direction: column;
  min-width: 0;
  gap: 1px;
}

.request-card__name-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 8px;
  min-width: 0;
}

.request-card__name {
  font-family: var(--font-cn-display);
  font-size: 21px;
  font-weight: 700;
  line-height: 1.35;
  letter-spacing: 0.015em;
  color: var(--ink);
  overflow-wrap: anywhere;
}

.request-tag {
  display: inline-flex;
  align-items: center;
  height: 20px;
  padding: 0 8px;
  border-radius: 999px;
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.02em;
  white-space: nowrap;
  flex: none;
}

.request-tag--incoming {
  background: var(--accent-wash);
  color: var(--accent-strong);
}

.request-tag--outgoing {
  background: var(--gold-wash);
  color: #8a6225;
}

.request-card__handle {
  font-family: var(--font-mono);
  font-size: 10.5px;
  line-height: 1.5;
  color: var(--muted);
}

.request-card__time {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin-top: 2px;
  font-size: 10.5px;
  line-height: 1.55;
  color: var(--muted-light);
}

.request-card__time .el-icon {
  font-size: 11px;
}

.request-card__actions {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 7px;
}

.el-button.request-btn {
  height: 36px;
  padding: 0 16px;
  font-size: 12.5px;
  min-width: 68px;
}

/* ---------------- 响应式 ---------------- */

@media (max-width: 900px) {
  .friends-hero {
    padding: 26px 26px;
  }

  .friends-hero__art {
    width: 150px;
  }
}

@media (max-width: 760px) {
  .friends-page {
    padding: 12px 0 6px;
  }

  .friends-hero {
    padding: 22px 20px 21px;
    border-radius: 25px;
    gap: 12px;
  }

  .friends-hero__title {
    margin-top: 8px;
    font-size: 29px;
  }

  .friends-hero__desc {
    margin-top: 9px;
    font-size: 12.5px;
    line-height: 1.82;
  }

  .friends-hero__stats {
    margin-top: 13px;
    gap: 6px;
  }

  .friends-stat {
    height: 28px;
    padding: 0 10px;
    font-size: 10.5px;
  }

  .friends-hero__art {
    display: none;
  }

  .friends-tabs-row {
    margin: 15px 0 12px;
    gap: 6px;
  }

  .friends-tabs {
    width: 100%;
    padding: 4px;
    gap: 2px;
  }

  .friends-tab {
    flex: 1 1 0;
    height: 42px;
    padding: 0 8px;
    gap: 5px;
    font-size: 13px;
  }

  .friends-tab .el-icon {
    font-size: 14px;
  }

  .friends-tabs-hint {
    display: none;
  }

  .friend-skeleton-grid,
  .friends-grid {
    grid-template-columns: minmax(0, 1fr);
    gap: 11px;
  }

  .friend-skeleton {
    padding: 15px 14px;
    border-radius: 19px;
    gap: 11px;
  }

  .friend-skeleton__avatar {
    width: 48px;
    height: 48px;
  }

  .friend-skeleton__pill {
    width: 68px;
    height: 30px;
  }

  .friend-card {
    padding: 16px 15px 13px;
    border-radius: 20px;
    gap: 10px;
  }

  .friend-card__person {
    gap: 11px;
  }

  .friend-card__avatar :deep(.user-avatar) {
    width: 50px !important;
    height: 50px !important;
    font-size: 18px !important;
  }

  .friend-card__name {
    font-size: 21px;
  }

  .friend-card__bio {
    font-size: 12px;
    line-height: 1.75;
    min-height: 2.85em;
  }

  .friend-card__foot {
    flex-direction: column;
    align-items: stretch;
    gap: 8px;
    padding-top: 10px;
  }

  .friend-card__meta {
    font-size: 10px;
  }

  .friend-card__actions {
    width: 100%;
    margin-left: 0;
    gap: 6px;
  }

  .friend-home-link {
    flex: 1;
    justify-content: center;
    height: 36px;
    border: 1px solid var(--line);
    background: rgba(255, 253, 249, 0.78);
  }

  .el-button.friend-remove-btn {
    flex: 1;
    height: 36px;
    justify-content: center;
  }

  .friends-state-card {
    border-radius: 22px;
  }

  .request-group + .request-group {
    margin-top: 22px;
  }

  .request-group__head {
    margin-bottom: 9px;
    align-items: flex-start;
    gap: 8px;
  }

  .request-group__icon {
    width: 34px;
    height: 34px;
    border-radius: 11px;
    font-size: 16px;
  }

  .request-group__title {
    font-size: 21px;
  }

  .request-group__hint {
    display: none;
  }

  .request-group__count {
    min-width: 28px;
    height: 26px;
    padding: 0 9px;
    font-size: 11.5px;
  }

  .request-group__empty {
    padding: 15px 12px;
    border-radius: 16px;
    font-size: 12px;
  }

  .request-card {
    flex-direction: column;
    align-items: stretch;
    gap: 12px;
    padding: 14px 13px;
    border-radius: 18px;
  }

  .request-card__person {
    align-items: flex-start;
    gap: 10px;
  }

  .request-card__avatar :deep(.user-avatar) {
    width: 46px !important;
    height: 46px !important;
    font-size: 17px !important;
  }

  .request-card__name {
    font-size: 20px;
  }

  .request-card__actions {
    width: 100%;
    gap: 7px;
  }

  .el-button.request-btn {
    flex: 1;
    height: 40px;
    font-size: 13px;
    min-width: 0;
  }
}

@media (max-width: 360px) {
  .friends-hero__title {
    font-size: 26px;
  }

  .friends-tab {
    font-size: 12px;
    gap: 4px;
  }

  .friends-tab .el-icon {
    display: none;
  }

  .friend-card__name,
  .request-card__name {
    font-size: 19px;
  }
}
</style>
