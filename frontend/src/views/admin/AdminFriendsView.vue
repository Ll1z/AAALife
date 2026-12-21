<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ArrowDown,
  Calendar,
  Close,
  Connection,
  Message,
  Refresh,
  Search,
} from '@element-plus/icons-vue'
import { adminFriendApplies, adminFriends } from '@/api/admin'
import type { AdminFriendApplyVO, AdminFriendVO } from '@/types/admin'
import type { FriendApplyStatus } from '@/types/api'
import { ADMIN_PAGE_SIZE } from '@/types/admin'
import { toApiError } from '@/api/http'
import { formatDateTimeCN } from '@/utils/format'
import {
  ADMIN_APPLY_STATUS_OPTIONS,
  adminApplyStatusClass,
  adminApplyStatusLabel,
  formatAdminNumber,
  isAdminApplyStatus,
  parseAdminKeyword,
  parseAdminPage,
} from '@/utils/admin'
import AdminPagination from '@/components/admin/AdminPagination.vue'
import AdminState from '@/components/admin/AdminState.vue'
import UserAvatar from '@/components/UserAvatar.vue'

/**
 * 第 3 期 · 好友管理（只读审计）：好友关系 / 好友申请 两个 Tab。
 * - 好友关系：GET /api/admin/friends → 每对好友去重一条（userA ↔ userB、邮箱、成为好友时间）；
 * - 好友申请：GET /api/admin/friend-applies → 全部历史状态（PENDING/ACCEPTED/REJECTED/CANCELLED），
 *   可按状态与关键词筛选；
 * - 两 Tab 通过 ?tab=applies 与 URL 同步；搜索 / 状态 / 分页亦同步 URL，刷新与前进后退保持；
 * - 全程只读：不提供同意、拒绝、撤销、删除等任何写操作。
 */
type TabName = 'relations' | 'applies'

const route = useRoute()
const router = useRouter()

const activeTab = computed<TabName>(() => (route.query.tab === 'applies' ? 'applies' : 'relations'))
const keyword = computed(() => parseAdminKeyword(route.query.keyword))
const page = computed(() => parseAdminPage(route.query.page))
const statusFilter = computed<FriendApplyStatus | ''>(() => {
  const raw = route.query.status
  return typeof raw === 'string' && isAdminApplyStatus(raw) ? raw : ''
})

const keywordInput = ref(keyword.value)
watch(keyword, (value) => {
  keywordInput.value = value
})

/* ------------------------------ 好友关系 ------------------------------ */

const relations = ref<AdminFriendVO[]>([])
const relationsTotal = ref(0)
const relationsTotalPages = ref(0)
const relationsLoading = ref(true)
const relationsLoaded = ref(false)
const relationsError = ref('')
let relationsSeq = 0

/* ------------------------------ 好友申请 ------------------------------ */

const applies = ref<AdminFriendApplyVO[]>([])
const appliesTotal = ref(0)
const appliesTotalPages = ref(0)
const appliesLoading = ref(true)
const appliesLoaded = ref(false)
const appliesError = ref('')
let appliesSeq = 0

const activeLoading = computed(() =>
  activeTab.value === 'relations' ? relationsLoading.value : appliesLoading.value,
)
const hasActiveFilters = computed(
  () => Boolean(keyword.value || (activeTab.value === 'applies' && statusFilter.value)),
)

/* ------------------------------ URL query 同步 ------------------------------ */

/** 生成 query：关系 Tab 仅 keyword/page；申请 Tab 固定带 tab=applies，并带 status。未指定项默认 page=1 */
function buildQuery(patch: {
  keyword?: string
  page?: number
  status?: FriendApplyStatus | ''
}): Record<string, string> {
  const nextKeyword = patch.keyword !== undefined ? patch.keyword : keyword.value
  const nextPage = patch.page !== undefined ? patch.page : 1
  const nextStatus =
    patch.status !== undefined ? patch.status : statusFilter.value
  const query: Record<string, string> = {}
  if (activeTab.value === 'applies') {
    query.tab = 'applies'
    if (nextStatus) query.status = nextStatus
  }
  if (nextKeyword) query.keyword = nextKeyword
  if (nextPage > 1) query.page = String(nextPage)
  return query
}

function updateQuery(patch: {
  keyword?: string
  page?: number
  status?: FriendApplyStatus | ''
}): void {
  void router.replace({ name: 'admin-friends', query: buildQuery(patch) }).catch(() => undefined)
}

function setTab(tab: TabName): void {
  if (activeTab.value === tab) return
  // 切换 Tab 时清空搜索 / 状态 / 页码，避免两套筛选条件互相污染
  keywordInput.value = ''
  const query: Record<string, string> = tab === 'applies' ? { tab: 'applies' } : {}
  void router.replace({ name: 'admin-friends', query }).catch(() => undefined)
}

function onTabKeydown(event: KeyboardEvent, current: TabName): void {
  if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') return
  event.preventDefault()
  const next: TabName = current === 'relations' ? 'applies' : 'relations'
  setTab(next)
  void nextTick(() => {
    document
      .getElementById(
        next === 'relations' ? 'admin-friends-tab-relations' : 'admin-friends-tab-applies',
      )
      ?.focus()
  })
}

function applySearch(): void {
  const next = keywordInput.value.trim().slice(0, 100)
  keywordInput.value = next
  if (next === keyword.value && page.value === 1) {
    reloadActive()
    return
  }
  updateQuery({ keyword: next, page: 1 })
}

function clearSearch(): void {
  keywordInput.value = ''
  if (!keyword.value) return
  updateQuery({ keyword: '', page: 1 })
}

function onStatusChange(event: Event): void {
  const value = (event.target as HTMLSelectElement).value
  const next: FriendApplyStatus | '' = isAdminApplyStatus(value) ? value : ''
  if (next === statusFilter.value) return
  updateQuery({ status: next, page: 1 })
}

function clearAllFilters(): void {
  keywordInput.value = ''
  const query: Record<string, string> = activeTab.value === 'applies' ? { tab: 'applies' } : {}
  if (!hasActiveFilters.value && page.value === 1) {
    reloadActive()
    return
  }
  void router.replace({ name: 'admin-friends', query }).catch(() => undefined)
}

function onPageChange(target: number): void {
  if (target === page.value) return
  updateQuery({ page: target })
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

/* ------------------------------ 数据加载 ------------------------------ */

async function loadRelations(): Promise<void> {
  const requestSeq = ++relationsSeq
  relationsLoading.value = true
  relationsError.value = ''
  try {
    const result = await adminFriends({
      page: page.value,
      size: ADMIN_PAGE_SIZE,
      keyword: keyword.value || undefined,
    })
    if (requestSeq !== relationsSeq) return
    relations.value = Array.isArray(result.items) ? result.items : []
    relationsTotal.value =
      typeof result.total === 'number' && Number.isFinite(result.total) ? result.total : 0
    relationsTotalPages.value =
      typeof result.totalPages === 'number' && Number.isFinite(result.totalPages)
        ? result.totalPages
        : 0
    relationsLoaded.value = true
    const lastPage = Math.max(1, relationsTotalPages.value)
    if (page.value > lastPage) updateQuery({ page: lastPage })
  } catch (error) {
    if (requestSeq !== relationsSeq) return
    const apiError = toApiError(error)
    if (apiError.status === 401) return
    relationsError.value = apiError.message || '好友关系加载失败，请稍后重试'
  } finally {
    if (requestSeq === relationsSeq) relationsLoading.value = false
  }
}

async function loadApplies(): Promise<void> {
  const requestSeq = ++appliesSeq
  appliesLoading.value = true
  appliesError.value = ''
  try {
    const result = await adminFriendApplies({
      page: page.value,
      size: ADMIN_PAGE_SIZE,
      keyword: keyword.value || undefined,
      status: statusFilter.value || undefined,
    })
    if (requestSeq !== appliesSeq) return
    applies.value = Array.isArray(result.items) ? result.items : []
    appliesTotal.value =
      typeof result.total === 'number' && Number.isFinite(result.total) ? result.total : 0
    appliesTotalPages.value =
      typeof result.totalPages === 'number' && Number.isFinite(result.totalPages)
        ? result.totalPages
        : 0
    appliesLoaded.value = true
    const lastPage = Math.max(1, appliesTotalPages.value)
    if (page.value > lastPage) updateQuery({ page: lastPage })
  } catch (error) {
    if (requestSeq !== appliesSeq) return
    const apiError = toApiError(error)
    if (apiError.status === 401) return
    appliesError.value = apiError.message || '好友申请加载失败，请稍后重试'
  } finally {
    if (requestSeq === appliesSeq) appliesLoading.value = false
  }
}

function retryRelations(): void {
  void loadRelations()
}

function retryApplies(): void {
  void loadApplies()
}

function reloadActive(): void {
  if (activeTab.value === 'relations') void loadRelations()
  else void loadApplies()
}

function retryActive(): void {
  reloadActive()
}

watch(
  [activeTab, keyword, page, statusFilter],
  () => {
    if (activeTab.value === 'relations') void loadRelations()
    else void loadApplies()
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  relationsSeq += 1
  appliesSeq += 1
})
</script>

<template>
  <div id="admin-friends" class="admin-page admin-friends-page">
    <header class="admin-page__head">
      <div class="admin-page__head-main">
        <p class="admin-eyebrow">RELATIONS &amp; APPLIES · 好友管理</p>
        <h1 class="admin-title">好友管理</h1>
        <p class="admin-desc">
          只读查看全站好友关系与好友申请历史：每对好友仅一条去重记录；申请保留 PENDING / ACCEPTED / REJECTED / CANCELLED 全部状态。只供审计，不提供同意、拒绝、撤销或删除操作。
        </p>
      </div>
      <div class="admin-head-actions">
        <button type="button" class="admin-btn" :disabled="activeLoading" @click="retryActive">
          <el-icon :class="{ 'is-spinning': activeLoading }"><Refresh /></el-icon>
          {{ activeLoading ? '加载中…' : '刷新' }}
        </button>
      </div>
    </header>

    <!-- Tab -->
    <div class="af-tabs-row">
      <div class="af-tabs" role="tablist" aria-label="好友管理视图">
        <button
          id="admin-friends-tab-relations"
          type="button"
          role="tab"
          class="af-tab"
          :class="{ 'is-active': activeTab === 'relations' }"
          :aria-selected="activeTab === 'relations'"
          aria-controls="admin-friends-panel-relations"
          :tabindex="activeTab === 'relations' ? 0 : -1"
          @click="setTab('relations')"
          @keydown="onTabKeydown($event, 'relations')"
        >
          <el-icon><Connection /></el-icon>
          <span>好友关系</span>
          <span v-if="relationsLoaded" class="af-tab__count" aria-hidden="true">
            {{ relationsTotal }}
          </span>
        </button>
        <button
          id="admin-friends-tab-applies"
          type="button"
          role="tab"
          class="af-tab"
          :class="{ 'is-active': activeTab === 'applies' }"
          :aria-selected="activeTab === 'applies'"
          aria-controls="admin-friends-panel-applies"
          :tabindex="activeTab === 'applies' ? 0 : -1"
          @click="setTab('applies')"
          @keydown="onTabKeydown($event, 'applies')"
        >
          <el-icon><Message /></el-icon>
          <span>好友申请</span>
          <span v-if="appliesLoaded" class="af-tab__count" aria-hidden="true">
            {{ appliesTotal }}
          </span>
        </button>
      </div>
      <p class="af-tabs-hint">只读审计 · 无同意 / 拒绝 / 删除按钮</p>
    </div>

    <!-- 公共搜索 + 申请状态筛选（随 Tab 自适应，避免重复输入控件） -->
    <section class="admin-filters af-filters" aria-label="好友管理搜索与筛选">
      <form class="admin-filters__row admin-filters__row--primary" role="search" @submit.prevent="applySearch">
        <div class="admin-search">
          <div class="admin-search__field">
            <el-icon><Search /></el-icon>
            <input
              v-model="keywordInput"
              class="admin-search__input"
              type="search"
              name="keyword"
              :aria-label="
                activeTab === 'relations'
                  ? '搜索好友关系（匹配双方用户名、昵称或邮箱）'
                  : '搜索好友申请（匹配双方用户名、昵称或邮箱）'
              "
              :placeholder="
                activeTab === 'relations'
                  ? '搜索好友关系：用户名 / 昵称 / 邮箱…'
                  : '搜索好友申请：用户名 / 昵称 / 邮箱…'
              "
              maxlength="100"
              autocomplete="off"
              spellcheck="false"
            />
            <button
              v-if="keywordInput"
              type="button"
              class="admin-search__clear"
              aria-label="清空搜索"
              @click="clearSearch"
            >
              <el-icon><Close /></el-icon>
            </button>
          </div>
          <button type="submit" class="admin-btn admin-btn--primary">
            <el-icon><Search /></el-icon>
            搜索
          </button>
          <button v-if="hasActiveFilters || page > 1" type="button" class="admin-btn" @click="clearAllFilters">
            <el-icon><Refresh /></el-icon>
            重置筛选
          </button>
        </div>

        <div v-if="activeTab === 'applies'" class="af-status-filter">
          <label for="af-status" class="admin-filter__label">申请状态</label>
          <span class="admin-select-wrap">
            <select
              id="af-status"
              class="admin-select"
              name="status"
              :value="statusFilter"
              @change="onStatusChange"
            >
              <option v-for="option in ADMIN_APPLY_STATUS_OPTIONS" :key="option.value" :value="option.value">
                {{ option.label }}
              </option>
            </select>
            <el-icon><ArrowDown /></el-icon>
          </span>
        </div>
      </form>
    </section>

    <!-- ==================== 好友关系 ==================== -->
    <section
      v-show="activeTab === 'relations'"
      id="admin-friends-panel-relations"
      class="af-panel"
      role="tabpanel"
      aria-labelledby="admin-friends-tab-relations"
    >
      <p class="sr-only" role="status" aria-live="polite">
        {{
          relationsLoading
            ? '正在加载好友关系…'
            : relationsError
              ? '好友关系加载失败'
              : `共 ${relationsTotal} 对好友`
        }}
      </p>

      <div v-if="activeTab === 'relations' && relationsLoading" class="admin-panel">
        <div class="admin-panel__body">
          <div class="af-skeleton" aria-hidden="true">
            <div v-for="index in 5" :key="index" class="af-sk-row">
              <span class="admin-sk admin-sk--circle" style="width: 34px; height: 34px"></span>
              <span class="af-sk-lines">
                <span class="admin-sk admin-sk--title" style="width: 32%"></span>
                <span class="admin-sk admin-sk--line" style="width: 48%"></span>
              </span>
              <span class="af-sk-arrow admin-sk admin-sk--pill" style="width: 26px"></span>
              <span class="af-sk-lines">
                <span class="admin-sk admin-sk--title" style="width: 36%"></span>
                <span class="admin-sk admin-sk--line" style="width: 56%"></span>
              </span>
              <span class="admin-sk admin-sk--line" style="width: 90px"></span>
            </div>
          </div>
        </div>
      </div>

      <div v-else-if="relationsError && relations.length === 0" class="admin-panel">
        <AdminState variant="error" title="好友关系没有加载出来" :description="relationsError">
          <button type="button" class="admin-btn admin-btn--primary" @click="retryRelations">
            <el-icon><Refresh /></el-icon>
            重新加载
          </button>
        </AdminState>
      </div>

      <div v-else-if="relations.length === 0" class="admin-panel">
        <AdminState
          :variant="keyword ? 'filter' : 'empty'"
          :title="keyword ? '没有匹配的好友关系' : '暂无好友关系'"
          :description="
            keyword
              ? `没有找到与「${keyword}」相关的好友关系（匹配双方用户名、昵称或邮箱）。`
              : '当两位用户成为好友后，这里会出现一条去重后的好友关系记录（每对仅一条）。'
          "
        >
          <button v-if="keyword" type="button" class="admin-btn admin-btn--primary" @click="clearAllFilters">
            <el-icon><Refresh /></el-icon>
            清空搜索条件
          </button>
        </AdminState>
      </div>

      <template v-else>
        <div class="admin-toolbar">
          <p class="admin-toolbar__meta">
            <el-icon><Connection /></el-icon>
            <span>共 <strong>{{ formatAdminNumber(relationsTotal) }}</strong> 对好友</span>
            <span v-if="keyword" class="af-keyword-note">· 关键词「{{ keyword }}」</span>
            <span class="af-toolbar-readonly">· 每对好友仅一条 · 只读</span>
          </p>
        </div>

        <div v-if="relationsError" class="admin-alert is-error" role="alert">
          <el-icon><Close /></el-icon>
          <span>刷新失败：{{ relationsError }}</span>
          <button type="button" class="admin-btn admin-btn--sm" @click="retryRelations">重试</button>
        </div>

        <div class="admin-panel">
          <div class="af-panel__body">
            <!-- 桌面：表格 -->
            <div class="admin-table-wrap">
              <table class="admin-table af-relations-table">
                <caption class="sr-only">
                  好友关系列表
                </caption>
                <thead>
                  <tr>
                    <th scope="col">好友关系（A ↔ B）</th>
                    <th scope="col">成为好友时间</th>
                    <th scope="col">关系 ID</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="relation in relations" :key="relation.id">
                    <td>
                      <div class="af-pair">
                        <div class="af-pair__user">
                          <span class="af-pair__avatar">
                            <UserAvatar
                              :src="relation.userA.avatarUrl"
                              :name="relation.userA.nickname || relation.userA.username"
                              :size="32"
                              decorative
                            />
                          </span>
                          <span class="af-pair__text">
                            <span class="af-pair__name-line">
                              <span class="af-pair__name">{{ relation.userA.nickname || relation.userA.username }}</span>
                              <span class="af-pair__handle">@{{ relation.userA.username }}</span>
                            </span>
                            <span class="af-pair__email">{{ relation.userA.email }}</span>
                          </span>
                        </div>
                        <span class="af-pair__arrow" aria-hidden="true">↔</span>
                        <div class="af-pair__user">
                          <span class="af-pair__avatar">
                            <UserAvatar
                              :src="relation.userB.avatarUrl"
                              :name="relation.userB.nickname || relation.userB.username"
                              :size="32"
                              decorative
                            />
                          </span>
                          <span class="af-pair__text">
                            <span class="af-pair__name-line">
                              <span class="af-pair__name">{{ relation.userB.nickname || relation.userB.username }}</span>
                              <span class="af-pair__handle">@{{ relation.userB.username }}</span>
                            </span>
                            <span class="af-pair__email">{{ relation.userB.email }}</span>
                          </span>
                        </div>
                      </div>
                    </td>
                    <td>
                      <span class="admin-table__time">
                        <el-icon><Calendar /></el-icon>
                        {{ formatDateTimeCN(relation.createdAt) }}
                      </span>
                    </td>
                    <td>
                      <span class="af-id">#{{ relation.id }}</span>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>

            <!-- 移动端：卡片 -->
            <div class="admin-mobile-cards af-mobile-cards">
              <article v-for="relation in relations" :key="`m-${relation.id}`" class="af-mcard">
                <div class="af-mcard__pairs">
                  <div class="af-pair__user af-pair__user--stack">
                    <span class="af-pair__avatar">
                      <UserAvatar
                        :src="relation.userA.avatarUrl"
                        :name="relation.userA.nickname || relation.userA.username"
                        :size="32"
                        decorative
                      />
                    </span>
                    <span class="af-pair__text">
                      <span class="af-pair__name-line">
                        <span class="af-pair__name">{{ relation.userA.nickname || relation.userA.username }}</span>
                        <span class="af-pair__handle">@{{ relation.userA.username }}</span>
                      </span>
                      <span class="af-pair__email">{{ relation.userA.email }}</span>
                    </span>
                  </div>
                  <span class="af-mcard__arrow" aria-hidden="true">↔</span>
                  <div class="af-pair__user af-pair__user--stack">
                    <span class="af-pair__avatar">
                      <UserAvatar
                        :src="relation.userB.avatarUrl"
                        :name="relation.userB.nickname || relation.userB.username"
                        :size="32"
                        decorative
                      />
                    </span>
                    <span class="af-pair__text">
                      <span class="af-pair__name-line">
                        <span class="af-pair__name">{{ relation.userB.nickname || relation.userB.username }}</span>
                        <span class="af-pair__handle">@{{ relation.userB.username }}</span>
                      </span>
                      <span class="af-pair__email">{{ relation.userB.email }}</span>
                    </span>
                  </div>
                </div>
                <div class="af-mcard__foot">
                  <span class="af-mcard__time">
                    <el-icon><Calendar /></el-icon>
                    成为好友于 {{ formatDateTimeCN(relation.createdAt) }}
                  </span>
                  <span class="af-id">#{{ relation.id }}</span>
                </div>
              </article>
            </div>

            <AdminPagination
              :page="page"
              :total-pages="relationsTotalPages"
              :total="relationsTotal"
              :size="ADMIN_PAGE_SIZE"
              :disabled="relationsLoading"
              @change="onPageChange"
            />
          </div>
        </div>
      </template>
    </section>

    <!-- ==================== 好友申请 ==================== -->
    <section
      v-show="activeTab === 'applies'"
      id="admin-friends-panel-applies"
      class="af-panel"
      role="tabpanel"
      aria-labelledby="admin-friends-tab-applies"
    >
      <p class="sr-only" role="status" aria-live="polite">
        {{
          appliesLoading
            ? '正在加载好友申请…'
            : appliesError
              ? '好友申请加载失败'
              : `共 ${appliesTotal} 条申请记录`
        }}
      </p>

      <div v-if="activeTab === 'applies' && appliesLoading" class="admin-panel">
        <div class="admin-panel__body">
          <div class="af-skeleton" aria-hidden="true">
            <div v-for="index in 5" :key="index" class="af-sk-row af-sk-row--applies">
              <span class="admin-sk admin-sk--line" style="width: 34px"></span>
              <span class="af-sk-lines">
                <span class="admin-sk admin-sk--title" style="width: 34%"></span>
                <span class="admin-sk admin-sk--line" style="width: 52%"></span>
              </span>
              <span class="admin-sk admin-sk--pill" style="width: 58px"></span>
              <span class="admin-sk admin-sk--line" style="width: 94px"></span>
              <span class="admin-sk admin-sk--line" style="width: 94px"></span>
            </div>
          </div>
        </div>
      </div>

      <div v-else-if="appliesError && applies.length === 0" class="admin-panel">
        <AdminState variant="error" title="好友申请没有加载出来" :description="appliesError">
          <button type="button" class="admin-btn admin-btn--primary" @click="retryApplies">
            <el-icon><Refresh /></el-icon>
            重新加载
          </button>
        </AdminState>
      </div>

      <div v-else-if="applies.length === 0" class="admin-panel">
        <AdminState
          :variant="hasActiveFilters ? 'filter' : 'empty'"
          :title="hasActiveFilters ? '没有符合条件的申请记录' : '暂无好友申请记录'"
          :description="
            hasActiveFilters
              ? '当前关键词或申请状态下没有记录，试试调整状态筛选或搜索关键词。'
              : '用户发送、同意、拒绝或撤销好友申请后，历史记录都会保留在这里。'
          "
        >
          <button v-if="hasActiveFilters || page > 1" type="button" class="admin-btn admin-btn--primary" @click="clearAllFilters">
            <el-icon><Refresh /></el-icon>
            清空筛选条件
          </button>
        </AdminState>
      </div>

      <template v-else>
        <div class="admin-toolbar">
          <p class="admin-toolbar__meta">
            <el-icon><Message /></el-icon>
            <span>共 <strong>{{ formatAdminNumber(appliesTotal) }}</strong> 条申请记录</span>
            <span v-if="keyword" class="af-keyword-note">· 关键词「{{ keyword }}」</span>
            <span v-if="statusFilter" class="af-keyword-note">· 状态：{{ adminApplyStatusLabel(statusFilter) }}</span>
            <span class="af-toolbar-readonly">· 全部历史状态 · 只读</span>
          </p>
        </div>

        <div v-if="appliesError" class="admin-alert is-error" role="alert">
          <el-icon><Close /></el-icon>
          <span>刷新失败：{{ appliesError }}</span>
          <button type="button" class="admin-btn admin-btn--sm" @click="retryApplies">重试</button>
        </div>

        <div class="admin-panel">
          <div class="af-panel__body">
            <!-- 桌面：表格 -->
            <div class="admin-table-wrap">
              <table class="admin-table af-applies-table">
                <caption class="sr-only">
                  好友申请记录列表
                </caption>
                <thead>
                  <tr>
                    <th scope="col">申请编号</th>
                    <th scope="col">申请人 → 被申请人</th>
                    <th scope="col">状态</th>
                    <th scope="col">申请时间</th>
                    <th scope="col">更新时间</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="apply in applies" :key="apply.id">
                    <td>
                      <span class="af-id">#{{ apply.id }}</span>
                    </td>
                    <td>
                      <div class="af-pair af-pair--apply">
                        <div class="af-pair__user">
                          <span class="af-pair__avatar">
                            <UserAvatar
                              :src="apply.fromUser.avatarUrl"
                              :name="apply.fromUser.nickname || apply.fromUser.username"
                              :size="32"
                              decorative
                            />
                          </span>
                          <span class="af-pair__text">
                            <span class="af-pair__name-line">
                              <span class="af-pair__name">{{ apply.fromUser.nickname || apply.fromUser.username }}</span>
                              <span class="af-pair__handle">@{{ apply.fromUser.username }}</span>
                            </span>
                            <span class="af-pair__email">{{ apply.fromUser.email }}</span>
                          </span>
                        </div>
                        <span class="af-pair__arrow af-pair__arrow--direct" aria-hidden="true">→</span>
                        <div class="af-pair__user">
                          <span class="af-pair__avatar">
                            <UserAvatar
                              :src="apply.toUser.avatarUrl"
                              :name="apply.toUser.nickname || apply.toUser.username"
                              :size="32"
                              decorative
                            />
                          </span>
                          <span class="af-pair__text">
                            <span class="af-pair__name-line">
                              <span class="af-pair__name">{{ apply.toUser.nickname || apply.toUser.username }}</span>
                              <span class="af-pair__handle">@{{ apply.toUser.username }}</span>
                            </span>
                            <span class="af-pair__email">{{ apply.toUser.email }}</span>
                          </span>
                        </div>
                      </div>
                    </td>
                    <td>
                      <span class="admin-chip" :class="adminApplyStatusClass(apply.status)">
                        {{ adminApplyStatusLabel(apply.status) }}
                      </span>
                    </td>
                    <td>
                      <span class="admin-table__time">
                        <el-icon><Calendar /></el-icon>
                        {{ formatDateTimeCN(apply.createdAt) }}
                      </span>
                    </td>
                    <td>
                      <span class="admin-table__time">
                        <el-icon><Calendar /></el-icon>
                        {{ formatDateTimeCN(apply.updatedAt) }}
                      </span>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>

            <!-- 移动端：卡片 -->
            <div class="admin-mobile-cards af-mobile-cards">
              <article v-for="apply in applies" :key="`m-${apply.id}`" class="af-mcard">
                <div class="af-mcard__head">
                  <span class="af-id">申请 #{{ apply.id }}</span>
                  <span class="admin-chip" :class="adminApplyStatusClass(apply.status)">
                    {{ adminApplyStatusLabel(apply.status) }}
                  </span>
                </div>
                <div class="af-mcard__pairs">
                  <div class="af-pair__user af-pair__user--stack">
                    <span class="af-pair__avatar">
                      <UserAvatar
                        :src="apply.fromUser.avatarUrl"
                        :name="apply.fromUser.nickname || apply.fromUser.username"
                        :size="32"
                        decorative
                      />
                    </span>
                    <span class="af-pair__text">
                      <span class="af-pair__name-line">
                        <span class="af-pair__name">{{ apply.fromUser.nickname || apply.fromUser.username }}</span>
                        <span class="af-pair__handle">@{{ apply.fromUser.username }}</span>
                      </span>
                      <span class="af-pair__email">{{ apply.fromUser.email }}</span>
                    </span>
                  </div>
                  <span class="af-mcard__arrow af-mcard__arrow--direct" aria-hidden="true">→</span>
                  <div class="af-pair__user af-pair__user--stack">
                    <span class="af-pair__avatar">
                      <UserAvatar
                        :src="apply.toUser.avatarUrl"
                        :name="apply.toUser.nickname || apply.toUser.username"
                        :size="32"
                        decorative
                      />
                    </span>
                    <span class="af-pair__text">
                      <span class="af-pair__name-line">
                        <span class="af-pair__name">{{ apply.toUser.nickname || apply.toUser.username }}</span>
                        <span class="af-pair__handle">@{{ apply.toUser.username }}</span>
                      </span>
                      <span class="af-pair__email">{{ apply.toUser.email }}</span>
                    </span>
                  </div>
                </div>
                <div class="af-mcard__times">
                  <span><el-icon><Calendar /></el-icon>申请 {{ formatDateTimeCN(apply.createdAt) }}</span>
                  <span><el-icon><Calendar /></el-icon>更新 {{ formatDateTimeCN(apply.updatedAt) }}</span>
                </div>
              </article>
            </div>

            <AdminPagination
              :page="page"
              :total-pages="appliesTotalPages"
              :total="appliesTotal"
              :size="ADMIN_PAGE_SIZE"
              :disabled="appliesLoading"
              @change="onPageChange"
            />
          </div>
        </div>
      </template>
    </section>
  </div>
</template>

<style scoped>
.is-spinning {
  animation: admin-spin 0.8s linear infinite;
}

/* ---------------- Tabs ---------------- */

.af-tabs-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 14px;
}

.af-tabs {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 4px;
  border-radius: 14px;
  border: 1px solid var(--adm-border);
  background: rgba(24, 20, 17, 0.78);
  box-shadow: var(--adm-shadow-soft);
}

.af-tab {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  height: 38px;
  padding: 0 14px;
  border: 1px solid transparent;
  border-radius: 10px;
  background: transparent;
  color: var(--adm-muted);
  font-size: 12.5px;
  font-weight: 600;
  letter-spacing: 0.02em;
  white-space: nowrap;
  transition:
    background-color 0.22s ease,
    color 0.22s ease,
    border-color 0.22s ease;
}

.af-tab .el-icon {
  font-size: 14px;
}

.af-tab:hover:not(.is-active) {
  color: var(--adm-text);
  background: rgba(255, 255, 255, 0.035);
}

.af-tab.is-active {
  color: var(--adm-gold-soft);
  border-color: rgba(216, 173, 106, 0.32);
  background: linear-gradient(90deg, rgba(216, 173, 106, 0.2), rgba(216, 173, 106, 0.05));
}

.af-tab:focus-visible {
  outline: 2px solid var(--adm-gold);
  outline-offset: 2px;
}

.af-tab__count {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 20px;
  height: 19px;
  padding: 0 5px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.07);
  color: var(--adm-text-soft);
  font-size: 9.5px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.af-tab.is-active .af-tab__count {
  background: rgba(216, 173, 106, 0.22);
  color: var(--adm-gold-soft);
}

.af-tabs-hint {
  font-size: 10px;
  letter-spacing: 0.02em;
  color: var(--adm-muted-light);
}

/* ---------------- 筛选 ---------------- */

.af-filters {
  padding: 13px 16px;
}

.af-filters :deep(.admin-filters__row) {
  align-items: flex-end;
}

.af-status-filter {
  display: flex;
  flex-direction: column;
  gap: 5px;
  flex: 0 1 172px;
  min-width: 150px;
}

.af-status-filter .admin-select-wrap {
  width: 100%;
}

.af-keyword-note {
  color: var(--adm-gold-soft);
  overflow-wrap: anywhere;
}

.af-toolbar-readonly {
  color: var(--adm-muted-light);
}

/* ---------------- 面板 / 骨架 ---------------- */

.af-panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.af-panel__body {
  padding: 14px 16px 16px;
}

.af-skeleton {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.af-sk-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 6px;
  border-bottom: 1px solid var(--adm-border-soft);
}

.af-sk-row:last-child {
  border-bottom: 0;
}

.af-sk-lines {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.af-sk-arrow {
  flex: none;
  opacity: 0.6;
}

/* ---------------- 用户对 ---------------- */

.af-pair {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.af-pair__user {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex: 1 1 0;
}

.af-pair__avatar {
  flex: none;
  display: inline-flex;
  border-radius: 50%;
  box-shadow:
    0 0 0 2px rgba(21, 17, 14, 0.95),
    0 0 0 3px rgba(216, 173, 106, 0.24);
}

.af-pair__text {
  display: flex;
  flex-direction: column;
  gap: 0;
  min-width: 0;
}

.af-pair__name-line {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 2px 6px;
  min-width: 0;
}

.af-pair__name {
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.45;
  color: var(--adm-text);
  overflow-wrap: anywhere;
}

.af-pair__handle {
  font-family: var(--font-mono);
  font-size: 9.5px;
  line-height: 1.5;
  color: var(--adm-muted);
  overflow-wrap: anywhere;
}

.af-pair__email {
  font-size: 10px;
  line-height: 1.55;
  color: var(--adm-muted);
  overflow-wrap: anywhere;
}

.af-pair__arrow {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  border-radius: 50%;
  border: 1px solid var(--adm-border-strong);
  background: var(--adm-gold-wash);
  color: var(--adm-gold-strong);
  font-size: 13px;
  line-height: 1;
}

.af-pair__arrow--direct {
  font-size: 14px;
}

.af-id {
  font-family: var(--font-mono);
  font-size: 9.5px;
  color: var(--adm-muted);
  letter-spacing: 0.015em;
  white-space: nowrap;
}

.af-relations-table {
  min-width: 860px;
}

.af-applies-table {
  min-width: 980px;
}

.af-relations-table .af-pair__user {
  min-width: 170px;
}

.af-applies-table .af-pair__user {
  min-width: 160px;
}

/* ---------------- 移动端卡片 ---------------- */

.af-mcard {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 13px 13px 11px;
  border-radius: 16px;
  border: 1px solid var(--adm-border);
  background: linear-gradient(165deg, rgba(34, 28, 23, 0.82), rgba(20, 17, 14, 0.86));
}

.af-mcard__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.af-mcard__pairs {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.af-pair__user--stack {
  align-items: center;
  gap: 9px;
  padding: 5px 0;
}

.af-pair__user--stack .af-pair__name {
  font-size: 13px;
}

.af-pair__user--stack .af-pair__email {
  font-size: 10.5px;
}

.af-mcard__arrow {
  align-self: flex-start;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  margin-left: 5px;
  border-radius: 50%;
  border: 1px solid var(--adm-border-strong);
  background: var(--adm-gold-wash);
  color: var(--adm-gold-strong);
  font-size: 12px;
  line-height: 1;
}

.af-mcard__arrow--direct {
  font-size: 13px;
}

.af-mcard__foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 5px 8px;
  padding-top: 9px;
  border-top: 1px dashed var(--adm-border);
}

.af-mcard__time {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 10px;
  color: var(--adm-muted);
  line-height: 1.5;
}

.af-mcard__time .el-icon,
.af-mcard__times .el-icon {
  font-size: 10px;
  color: var(--adm-muted-light);
}

.af-mcard__times {
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding-top: 9px;
  border-top: 1px dashed var(--adm-border);
  font-size: 9.5px;
  line-height: 1.6;
  color: var(--adm-muted);
}

.af-mcard__times > span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

@media (max-width: 760px) {
  .af-tabs-row {
    gap: 6px;
  }

  .af-tabs {
    width: 100%;
    padding: 3px;
  }

  .af-tab {
    flex: 1 1 0;
    height: 40px;
    padding: 0 8px;
    gap: 5px;
    font-size: 12.5px;
  }

  .af-tabs-hint {
    display: none;
  }

  .af-filters {
    padding: 12px;
  }

  .af-filters :deep(.admin-filters__row) {
    flex-direction: column;
    align-items: stretch;
  }

  .af-status-filter {
    flex: 1 1 auto;
    width: 100%;
    min-width: 0;
  }

  .af-panel__body {
    padding: 12px 12px 14px;
  }

  .af-mobile-cards {
    gap: 9px;
  }
}
</style>
