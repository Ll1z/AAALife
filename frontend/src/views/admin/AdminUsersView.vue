<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  Calendar,
  Close,
  Picture,
  Refresh,
  Search,
  User,
} from '@element-plus/icons-vue'
import { adminUsers } from '@/api/admin'
import type { AdminUserVO } from '@/types/admin'
import { ADMIN_PAGE_SIZE } from '@/types/admin'
import { toApiError } from '@/api/http'
import { formatDateTimeCN } from '@/utils/format'
import {
  adminRoleLabel,
  formatAdminNumber,
  parseAdminKeyword,
  parseAdminPage,
} from '@/utils/admin'
import AdminPagination from '@/components/admin/AdminPagination.vue'
import AdminState from '@/components/admin/AdminState.vue'
import UserAvatar from '@/components/UserAvatar.vue'

/**
 * 第 3 期 · 用户总览（只读）。
 * GET /api/admin/users?page&size&keyword；搜索与分页同步到 URL query，刷新 / 前进后退保持。
 * 无编辑、禁用、删除等写操作；「查看素材」带 userId 跳到 /admin/media。
 */
const route = useRoute()
const router = useRouter()

const keyword = computed(() => parseAdminKeyword(route.query.keyword))
const page = computed(() => parseAdminPage(route.query.page))

const keywordInput = ref(keyword.value)
const items = ref<AdminUserVO[]>([])
const total = ref(0)
const totalPages = ref(0)
const loading = ref(true)
const error = ref('')
let seq = 0

watch(keyword, (value) => {
  keywordInput.value = value
})

const hasFilter = computed(() => Boolean(keyword.value))
const liveText = computed(() => {
  if (loading.value) return '正在加载用户列表…'
  if (error.value) return '用户列表加载失败'
  return `共 ${total.value} 位用户，当前第 ${page.value} 页`
})

function replaceQuery(next: { keyword?: string; page?: number }): void {
  const query: Record<string, string> = {}
  const nextKeyword = next.keyword !== undefined ? next.keyword : keyword.value
  const nextPage = next.page !== undefined ? next.page : page.value
  if (nextKeyword) query.keyword = nextKeyword
  if (nextPage > 1) query.page = String(nextPage)
  void router.replace({ name: 'admin-users', query }).catch(() => undefined)
}

async function load(): Promise<void> {
  const requestSeq = ++seq
  loading.value = true
  error.value = ''
  try {
    const result = await adminUsers({
      page: page.value,
      size: ADMIN_PAGE_SIZE,
      keyword: keyword.value || undefined,
    })
    if (requestSeq !== seq) return
    items.value = Array.isArray(result.items) ? result.items : []
    total.value = typeof result.total === 'number' && Number.isFinite(result.total) ? result.total : 0
    totalPages.value =
      typeof result.totalPages === 'number' && Number.isFinite(result.totalPages)
        ? result.totalPages
        : 0

    // 页码越界（数据减少 / 手动输入过大页码）：回退到最后一页或第 1 页，并让 URL 保持合法
    const lastPage = Math.max(1, totalPages.value)
    if (page.value > lastPage) {
      replaceQuery({ page: lastPage })
    }
  } catch (err) {
    if (requestSeq !== seq) return
    const apiError = toApiError(err)
    if (apiError.status === 401) return // 管理端拦截器统一清态跳登录
    error.value = apiError.message || '用户列表加载失败，请稍后重试'
  } finally {
    if (requestSeq === seq) loading.value = false
  }
}

function applySearch(): void {
  const next = keywordInput.value.trim().slice(0, 100)
  keywordInput.value = next
  if (next === keyword.value && page.value === 1) {
    void load()
    return
  }
  replaceQuery({ keyword: next, page: 1 })
}

function clearSearch(): void {
  keywordInput.value = ''
  if (!keyword.value && page.value === 1) return
  replaceQuery({ keyword: '', page: 1 })
}

function onPageChange(target: number): void {
  if (target === page.value) return
  replaceQuery({ page: target })
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

function retry(): void {
  void load()
}

watch(
  [keyword, page],
  () => {
    void load()
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  seq += 1
})
</script>

<template>
  <div id="admin-users" class="admin-page users-page">
    <header class="admin-page__head">
      <div class="admin-page__head-main">
        <p class="admin-eyebrow">USERS · 用户总览</p>
        <h1 class="admin-title">用户总览</h1>
        <p class="admin-desc">
          查看全部注册用户（包含管理员）：头像、昵称、用户名、邮箱、角色、素材数、好友数与注册时间。只读视图，不提供编辑、禁用或删除操作；可带用户进入「全部素材」审计其所有素材。
        </p>
      </div>
      <div class="admin-head-actions">
        <button type="button" class="admin-btn" :disabled="loading" @click="retry">
          <el-icon :class="{ 'is-spinning': loading }"><Refresh /></el-icon>
          {{ loading ? '加载中…' : '刷新' }}
        </button>
      </div>
    </header>

    <!-- 搜索栏 -->
    <form class="admin-filters users-filters" role="search" @submit.prevent="applySearch">
      <div class="admin-search">
        <div class="admin-search__field">
          <el-icon><Search /></el-icon>
          <input
            v-model="keywordInput"
            class="admin-search__input"
            type="search"
            name="keyword"
            aria-label="搜索用户（用户名、昵称或邮箱）"
            placeholder="搜索用户名 / 昵称 / 邮箱…"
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
        <button v-if="hasFilter" type="button" class="admin-btn" @click="clearSearch">
          清空筛选
        </button>
      </div>
    </form>

    <p class="sr-only" role="status" aria-live="polite">{{ liveText }}</p>

    <!-- 加载骨架 -->
    <div v-if="loading" class="admin-panel">
      <div class="admin-panel__body">
        <div class="users-skeleton" aria-hidden="true">
          <div v-for="index in 6" :key="index" class="users-sk-row">
            <span class="admin-sk admin-sk--circle" style="width: 38px; height: 38px"></span>
            <span class="users-sk-lines">
              <span class="admin-sk admin-sk--title" style="width: 34%"></span>
              <span class="admin-sk admin-sk--line" style="width: 52%"></span>
            </span>
            <span class="admin-sk admin-sk--line" style="width: 104px"></span>
            <span class="admin-sk admin-sk--pill" style="width: 64px"></span>
            <span class="admin-sk admin-sk--line" style="width: 74px"></span>
          </div>
        </div>
      </div>
    </div>

    <!-- 错误态 -->
    <div v-else-if="error" class="admin-panel">
      <AdminState variant="error" title="用户列表没有加载出来" :description="error">
        <button type="button" class="admin-btn admin-btn--primary" @click="retry">
          <el-icon><Refresh /></el-icon>
          重新加载
        </button>
      </AdminState>
    </div>

    <!-- 空态 -->
    <div v-else-if="items.length === 0" class="admin-panel">
      <AdminState
        :variant="hasFilter ? 'filter' : 'empty'"
        :title="hasFilter ? '没有找到匹配的用户' : '还没有用户记录'"
        :description="
          hasFilter
            ? `没有找到与「${keyword}」匹配的用户，试试其他用户名、昵称或邮箱关键词。`
            : '当用户完成注册后，会出现在用户总览中。'
        "
      >
        <button v-if="hasFilter" type="button" class="admin-btn admin-btn--primary" @click="clearSearch">
          <el-icon><Refresh /></el-icon>
          清空搜索条件
        </button>
      </AdminState>
    </div>

    <!-- 列表 -->
    <template v-else>
      <div class="admin-toolbar">
        <p class="admin-toolbar__meta">
          <el-icon><User /></el-icon>
          <span>共 <strong>{{ formatAdminNumber(total) }}</strong> 位用户</span>
          <span v-if="hasFilter" class="users-keyword-note">· 关键词「{{ keyword }}」</span>
          <span class="users-toolbar-readonly">· 只读</span>
        </p>
      </div>

      <div class="admin-panel users-panel">
        <div class="users-panel__body">
          <!-- 桌面：表格 -->
          <div class="admin-table-wrap">
            <table class="admin-table users-table">
              <caption class="sr-only">
                用户总览列表
              </caption>
              <thead>
                <tr>
                  <th scope="col">用户</th>
                  <th scope="col">邮箱</th>
                  <th scope="col">角色</th>
                  <th scope="col">素材数</th>
                  <th scope="col">好友数</th>
                  <th scope="col">注册时间</th>
                  <th scope="col" class="admin-table__actions">操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="user in items" :key="user.id">
                  <td>
                    <div class="admin-user-cell">
                      <span class="admin-user-cell__avatar">
                        <UserAvatar
                          :src="user.avatarUrl"
                          :name="user.nickname || user.username"
                          :size="38"
                          decorative
                        />
                      </span>
                      <span class="admin-user-cell__text">
                        <span class="admin-user-cell__name">
                          {{ user.nickname || user.username }}
                        </span>
                        <span class="admin-user-cell__sub">@{{ user.username }} · #{{ user.id }}</span>
                      </span>
                    </div>
                  </td>
                  <td>
                    <span class="users-email">{{ user.email }}</span>
                  </td>
                  <td>
                    <span class="admin-chip" :class="user.role === 'ADMIN' ? 'is-admin' : 'is-user'">
                      {{ adminRoleLabel(user.role) }}
                    </span>
                  </td>
                  <td>
                    <span class="admin-table__num">{{ formatAdminNumber(user.mediaCount) }}</span>
                  </td>
                  <td>
                    <span class="admin-table__num">{{ formatAdminNumber(user.friendCount) }}</span>
                  </td>
                  <td>
                    <span class="admin-table__time">
                      <el-icon><Calendar /></el-icon>
                      {{ formatDateTimeCN(user.createdAt) }}
                    </span>
                  </td>
                  <td class="admin-table__actions">
                    <RouterLink
                      :to="{ name: 'admin-media', query: { userId: String(user.id) } }"
                      class="admin-btn admin-btn--sm users-view-media"
                    >
                      <el-icon><Picture /></el-icon>
                      查看素材
                    </RouterLink>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>

          <!-- 移动端：卡片 -->
          <div class="admin-mobile-cards users-cards">
            <article v-for="user in items" :key="`m-${user.id}`" class="users-card">
              <div class="users-card__top">
                <span class="admin-user-cell__avatar">
                  <UserAvatar
                    :src="user.avatarUrl"
                    :name="user.nickname || user.username"
                    :size="44"
                    decorative
                  />
                </span>
                <div class="users-card__identity">
                  <div class="users-card__name-line">
                    <strong>{{ user.nickname || user.username }}</strong>
                    <span class="admin-chip" :class="user.role === 'ADMIN' ? 'is-admin' : 'is-user'">
                      {{ adminRoleLabel(user.role) }}
                    </span>
                  </div>
                  <p class="admin-user-cell__sub">@{{ user.username }} · #{{ user.id }}</p>
                  <p class="admin-user-cell__email">{{ user.email }}</p>
                </div>
              </div>

              <dl class="users-card__stats">
                <div>
                  <dt>素材数</dt>
                  <dd>{{ formatAdminNumber(user.mediaCount) }}</dd>
                </div>
                <div>
                  <dt>好友数</dt>
                  <dd>{{ formatAdminNumber(user.friendCount) }}</dd>
                </div>
                <div class="users-card__time">
                  <dt>注册时间</dt>
                  <dd>{{ formatDateTimeCN(user.createdAt) }}</dd>
                </div>
              </dl>

              <RouterLink
                :to="{ name: 'admin-media', query: { userId: String(user.id) } }"
                class="admin-btn admin-btn--sm users-card__action"
              >
                <el-icon><Picture /></el-icon>
                查看素材
              </RouterLink>
            </article>
          </div>

          <AdminPagination
            :page="page"
            :total-pages="totalPages"
            :total="total"
            :size="ADMIN_PAGE_SIZE"
            :disabled="loading"
            @change="onPageChange"
          />
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.users-filters {
  padding: 13px 16px;
}

.users-panel__body {
  padding: 14px 16px 16px;
}

.users-panel :deep(.admin-table-wrap) {
  border-color: var(--adm-border-soft);
}

.users-panel :deep(.admin-table) {
  min-width: 880px;
}

.users-email {
  font-size: 11.5px;
  line-height: 1.55;
  color: var(--adm-text-soft);
  overflow-wrap: anywhere;
}

.users-view-media {
  text-decoration: none;
}

.users-keyword-note {
  color: var(--adm-gold-soft);
  overflow-wrap: anywhere;
}

.users-toolbar-readonly {
  color: var(--adm-muted-light);
}

.is-spinning {
  animation: admin-spin 0.8s linear infinite;
}

/* ---------------- 骨架 ---------------- */

.users-skeleton {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.users-sk-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 8px;
  border-bottom: 1px solid var(--adm-border-soft);
}

.users-sk-row:last-child {
  border-bottom: 0;
}

.users-sk-lines {
  display: flex;
  flex-direction: column;
  gap: 6px;
  flex: 1;
  min-width: 0;
}

/* ---------------- 移动端卡片 ---------------- */

.users-card {
  display: flex;
  flex-direction: column;
  gap: 11px;
  padding: 13px 13px 12px;
  border-radius: 16px;
  border: 1px solid var(--adm-border);
  background: linear-gradient(165deg, rgba(34, 28, 23, 0.82), rgba(20, 17, 14, 0.86));
}

.users-card__top {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  min-width: 0;
}

.users-card__identity {
  min-width: 0;
  flex: 1;
}

.users-card__name-line {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px 7px;
  min-width: 0;
}

.users-card__name-line strong {
  font-size: 14px;
  font-weight: 600;
  line-height: 1.45;
  color: var(--adm-text);
  overflow-wrap: anywhere;
}

.users-card__stats {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px 10px;
  margin: 0;
  padding-top: 10px;
  border-top: 1px dashed var(--adm-border);
}

.users-card__stats > div {
  min-width: 0;
}

.users-card__stats dt {
  font-size: 9px;
  letter-spacing: 0.08em;
  color: var(--adm-muted);
  line-height: 1.5;
}

.users-card__stats dd {
  margin: 2px 0 0;
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.5;
  color: var(--adm-text);
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}

.users-card__time {
  grid-column: span 2;
}

.users-card__time dd {
  font-family: var(--font-mono);
  font-size: 10.5px;
  font-weight: 500;
  color: var(--adm-muted);
}

.users-card__action {
  align-self: flex-start;
  text-decoration: none;
}

@media (max-width: 760px) {
  .users-filters {
    padding: 0;
    border: 0;
    background: transparent;
    box-shadow: none;
  }

  .users-panel {
    background: transparent;
    border: 0;
    box-shadow: none;
    border-radius: 0;
    overflow: visible;
  }

  .users-panel__body {
    padding: 0;
  }

  .users-panel :deep(.admin-pagination) {
    margin-top: 14px;
  }
}
</style>
