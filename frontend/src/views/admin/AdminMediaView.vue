<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ArrowDown,
  Calendar,
  Close,
  Download,
  Picture,
  Refresh,
  Search,
  User,
  VideoPlay,
  View,
} from '@element-plus/icons-vue'
import { adminMedia } from '@/api/admin'
import type { AdminMediaSort, AdminMediaVO } from '@/types/admin'
import { ADMIN_PAGE_SIZE } from '@/types/admin'
import type { MediaType, Visibility } from '@/types/api'
import { toApiError } from '@/api/http'
import { formatDateTimeCN, formatFileSize } from '@/utils/format'
import {
  adminMediaTypeLabel,
  adminVisibilityClass,
  adminVisibilityLabel,
  formatAdminNumber,
  isAdminMediaSort,
  isAdminMediaType,
  isAdminVisibility,
  parseAdminKeyword,
  parseAdminPage,
  parseAdminPositiveId,
} from '@/utils/admin'
import AdminPagination from '@/components/admin/AdminPagination.vue'
import AdminState from '@/components/admin/AdminState.vue'
import AdminMediaPreview from '@/components/admin/AdminMediaPreview.vue'
import UserAvatar from '@/components/UserAvatar.vue'

/**
 * 第 3 期 · 全部素材 / 上传记录（只读审计）。
 * GET /api/admin/media：keyword / userId / visibility / type / sort / page 全部同步 URL，刷新保持。
 * 管理员可查看所有可见性（含 PRIVATE），支持图片 / 视频预览（admin streamUrl）与下载原文件；
 * 不提供上传、编辑、删除操作。
 */
const route = useRoute()
const router = useRouter()

/* 从 URL query 派生筛选状态（非法值忽略，不发送给后端） */
const keyword = computed(() => parseAdminKeyword(route.query.keyword))
const page = computed(() => parseAdminPage(route.query.page))
const userId = computed(() => parseAdminPositiveId(route.query.userId))
const visibility = computed<Visibility | ''>(() => {
  const raw = route.query.visibility
  return typeof raw === 'string' && isAdminVisibility(raw) ? raw : ''
})
const mediaType = computed<MediaType | ''>(() => {
  const raw = route.query.type
  return typeof raw === 'string' && isAdminMediaType(raw) ? raw : ''
})
const sortBy = computed<AdminMediaSort>(() => {
  const raw = route.query.sort
  return typeof raw === 'string' && isAdminMediaSort(raw) ? raw : 'NEWEST'
})

const keywordInput = ref(keyword.value)
watch(keyword, (value) => {
  keywordInput.value = value
})

const items = ref<AdminMediaVO[]>([])
const total = ref(0)
const totalPages = ref(0)
const loading = ref(true)
const error = ref('')
const ownerLabel = ref('')
const previewItem = ref<AdminMediaVO | null>(null)
const failedThumbs = reactive(new Set<number>())
let seq = 0

const hasFilters = computed(() =>
  Boolean(
    keyword.value || userId.value || visibility.value || mediaType.value || sortBy.value !== 'NEWEST',
  ),
)
const ownerChipText = computed(() => {
  if (!userId.value) return ''
  return ownerLabel.value ? `${ownerLabel.value}（#${userId.value}）` : `用户 #${userId.value}`
})
const liveText = computed(() => {
  if (loading.value) return '正在加载素材列表…'
  if (error.value) return '素材列表加载失败'
  return `共 ${total.value} 条素材，当前第 ${page.value} 页`
})

/** 更新 URL query：未指定的筛选项沿用当前值；除分页外默认回第 1 页 */
function updateQuery(patch: {
  keyword?: string
  userId?: number | null
  visibility?: Visibility | ''
  type?: MediaType | ''
  sort?: AdminMediaSort
  page?: number
}): void {
  const nextKeyword = patch.keyword !== undefined ? patch.keyword : keyword.value
  const nextUserId = patch.userId !== undefined ? patch.userId : userId.value
  const nextVisibility = patch.visibility !== undefined ? patch.visibility : visibility.value
  const nextType = patch.type !== undefined ? patch.type : mediaType.value
  const nextSort = patch.sort !== undefined ? patch.sort : sortBy.value
  const nextPage = patch.page !== undefined ? patch.page : 1

  const query: Record<string, string> = {}
  if (nextKeyword) query.keyword = nextKeyword
  if (nextUserId) query.userId = String(nextUserId)
  if (nextVisibility) query.visibility = nextVisibility
  if (nextType) query.type = nextType
  if (nextSort !== 'NEWEST') query.sort = nextSort
  if (nextPage > 1) query.page = String(nextPage)
  void router.replace({ name: 'admin-media', query }).catch(() => undefined)
}

async function load(): Promise<void> {
  const requestSeq = ++seq
  loading.value = true
  error.value = ''
  const targetUserId = userId.value
  try {
    const result = await adminMedia({
      page: page.value,
      size: ADMIN_PAGE_SIZE,
      keyword: keyword.value || undefined,
      userId: targetUserId,
      visibility: visibility.value || undefined,
      type: mediaType.value || undefined,
      sort: sortBy.value,
    })
    if (requestSeq !== seq) return
    items.value = Array.isArray(result.items) ? result.items : []
    total.value = typeof result.total === 'number' && Number.isFinite(result.total) ? result.total : 0
    totalPages.value =
      typeof result.totalPages === 'number' && Number.isFinite(result.totalPages)
        ? result.totalPages
        : 0
    failedThumbs.clear()

    if (targetUserId) {
      const owner = items.value.find((item) => item.owner.id === targetUserId)?.owner
      ownerLabel.value = owner
        ? `${owner.nickname || owner.username} · @${owner.username}`
        : `用户 #${targetUserId}`
    } else {
      ownerLabel.value = ''
    }

    // 页码越界（筛选后数据减少 / 手输大页码）：回退到有效页并让 URL 保持合法
    const lastPage = Math.max(1, totalPages.value)
    if (page.value > lastPage) {
      updateQuery({ page: lastPage })
    }
  } catch (err) {
    if (requestSeq !== seq) return
    const apiError = toApiError(err)
    if (apiError.status === 401) return // 管理端拦截器统一清态跳登录
    error.value = apiError.message || '素材列表加载失败，请稍后重试'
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
  updateQuery({ keyword: next, page: 1 })
}

function clearSearch(): void {
  keywordInput.value = ''
  if (!keyword.value) return
  updateQuery({ keyword: '', page: 1 })
}

function clearUserFilter(): void {
  if (!userId.value) return
  updateQuery({ userId: null, page: 1 })
}

function clearAllFilters(): void {
  keywordInput.value = ''
  if (!hasFilters.value && page.value === 1) {
    void load()
    return
  }
  void router.replace({ name: 'admin-media', query: {} }).catch(() => undefined)
}

function onVisibilityChange(event: Event): void {
  const value = (event.target as HTMLSelectElement).value as Visibility | ''
  if (value === visibility.value) return
  updateQuery({ visibility: value })
}

function onTypeChange(event: Event): void {
  const value = (event.target as HTMLSelectElement).value as MediaType | ''
  if (value === mediaType.value) return
  updateQuery({ type: value })
}

function onSortChange(event: Event): void {
  const value = (event.target as HTMLSelectElement).value as AdminMediaSort
  if (value === sortBy.value || !isAdminMediaSort(value)) return
  updateQuery({ sort: value })
}

function onPageChange(target: number): void {
  if (target === page.value) return
  updateQuery({ page: target })
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

function retry(): void {
  void load()
}

function openPreview(item: AdminMediaVO): void {
  previewItem.value = item
}

watch(
  [keyword, page, userId, visibility, mediaType, sortBy],
  () => {
    void load()
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  seq += 1
  previewItem.value = null
})
</script>

<template>
  <div id="admin-media" class="admin-page media-admin-page">
    <header class="admin-page__head">
      <div class="admin-page__head-main">
        <p class="admin-eyebrow">MEDIA ARCHIVE · 全部素材</p>
        <h1 class="admin-title">全部素材</h1>
        <p class="admin-desc">
          全部用户的上传记录与素材审计视图，包含公开、仅好友与私密（PRIVATE）素材。支持按用户、可见性、类型、时间与关键词筛选；可预览图片 / 视频并下载原文件，只读且无编辑 / 删除 / 上传操作。
        </p>
      </div>
      <div class="admin-head-actions">
        <button type="button" class="admin-btn" :disabled="loading" @click="retry">
          <el-icon :class="{ 'is-spinning': loading }"><Refresh /></el-icon>
          {{ loading ? '加载中…' : '刷新' }}
        </button>
      </div>
    </header>

    <!-- 筛选条件 -->
    <section class="admin-filters media-filters" aria-label="素材筛选与搜索">
      <form class="admin-filters__row admin-filters__row--primary" role="search" @submit.prevent="applySearch">
        <div class="admin-search">
          <div class="admin-search__field">
            <el-icon><Search /></el-icon>
            <input
              v-model="keywordInput"
              class="admin-search__input"
              type="search"
              name="keyword"
              aria-label="搜索素材（标题、描述、原文件名或所属用户）"
              placeholder="搜索标题 / 描述 / 原文件名 / 所属用户…"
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
          <button v-if="hasFilters || page > 1" type="button" class="admin-btn" @click="clearAllFilters">
            <el-icon><Refresh /></el-icon>
            清空全部筛选
          </button>
        </div>
      </form>

      <div class="admin-filters__row media-filters__selects">
        <div class="admin-filter">
          <label class="admin-filter__label" for="media-visibility">可见性</label>
          <span class="admin-select-wrap">
            <select
              id="media-visibility"
              class="admin-select"
              name="visibility"
              :value="visibility"
              @change="onVisibilityChange"
            >
              <option value="">全部可见性</option>
              <option value="PUBLIC">公开 PUBLIC</option>
              <option value="FRIENDS">仅好友 FRIENDS</option>
              <option value="PRIVATE">私密 PRIVATE</option>
            </select>
            <el-icon><ArrowDown /></el-icon>
          </span>
        </div>

        <div class="admin-filter">
          <label class="admin-filter__label" for="media-type">类型</label>
          <span class="admin-select-wrap">
            <select id="media-type" class="admin-select" name="type" :value="mediaType" @change="onTypeChange">
              <option value="">全部类型</option>
              <option value="IMAGE">图片 IMAGE</option>
              <option value="VIDEO">视频 VIDEO</option>
            </select>
            <el-icon><ArrowDown /></el-icon>
          </span>
        </div>

        <div class="admin-filter">
          <label class="admin-filter__label" for="media-sort">排序</label>
          <span class="admin-select-wrap">
            <select id="media-sort" class="admin-select" name="sort" :value="sortBy" @change="onSortChange">
              <option value="NEWEST">最新上传</option>
              <option value="OLDEST">最早上传</option>
            </select>
            <el-icon><ArrowDown /></el-icon>
          </span>
        </div>
      </div>

      <div v-if="userId" class="media-filters__active">
        <span class="admin-filter-chip">
          <el-icon><User /></el-icon>
          所属用户：{{ ownerChipText }}
          <button
            type="button"
            class="admin-filter-chip__clear"
            aria-label="清除所属用户筛选"
            title="清除所属用户筛选"
            @click="clearUserFilter"
          >
            <el-icon><Close /></el-icon>
          </button>
        </span>
        <span class="media-filters__active-note">来自用户总览的「查看素材」筛选</span>
      </div>
    </section>

    <p class="sr-only" role="status" aria-live="polite">{{ liveText }}</p>

    <!-- 加载骨架 -->
    <div v-if="loading" class="media-grid-admin" aria-hidden="true">
      <div v-for="index in 6" :key="index" class="media-sk-card">
        <span class="admin-sk media-sk-card__thumb"></span>
        <span class="media-sk-card__body">
          <span class="admin-sk admin-sk--title" style="width: 68%"></span>
          <span class="admin-sk admin-sk--line" style="width: 46%"></span>
          <span class="admin-sk admin-sk--line" style="width: 86%"></span>
          <span class="media-sk-card__actions">
            <span class="admin-sk admin-sk--pill" style="width: 64px"></span>
            <span class="admin-sk admin-sk--pill" style="width: 86px"></span>
          </span>
        </span>
      </div>
    </div>

    <!-- 错误态 -->
    <div v-else-if="error" class="admin-panel">
      <AdminState variant="error" title="素材列表没有加载出来" :description="error">
        <button type="button" class="admin-btn admin-btn--primary" @click="retry">
          <el-icon><Refresh /></el-icon>
          重新加载
        </button>
      </AdminState>
    </div>

    <!-- 空态 -->
    <div v-else-if="items.length === 0" class="admin-panel">
      <AdminState
        :variant="hasFilters ? 'filter' : 'empty'"
        :title="hasFilters ? '没有符合条件的素材' : '还没有素材记录'"
        :description="
          hasFilters
            ? '当前关键词或筛选条件下没有素材，试试调整可见性、类型、所属用户或关键词。'
            : '当用户上传图片或视频后，会出现在这里（含公开、仅好友与私密素材）。'
        "
      >
        <button
          v-if="hasFilters || page > 1"
          type="button"
          class="admin-btn admin-btn--primary"
          @click="clearAllFilters"
        >
          <el-icon><Refresh /></el-icon>
          清空全部筛选
        </button>
      </AdminState>
    </div>

    <!-- 素材列表 -->
    <template v-else>
      <div class="admin-toolbar">
        <p class="admin-toolbar__meta">
          <el-icon><Picture /></el-icon>
          <span>共 <strong>{{ formatAdminNumber(total) }}</strong> 条素材</span>
          <span v-if="keyword">· 关键词「{{ keyword }}」</span>
          <span v-if="visibility" class="media-toolbar-chip">
            · 可见性：{{ adminVisibilityLabel(visibility) }}
          </span>
          <span v-if="mediaType" class="media-toolbar-chip">· 类型：{{ adminMediaTypeLabel(mediaType) }}</span>
          <span class="media-toolbar-readonly">· 含 PRIVATE · 只读</span>
        </p>
        <RouterLink v-if="userId" :to="{ name: 'admin-users' }" class="admin-link">
          返回用户总览
        </RouterLink>
      </div>

      <div class="media-grid-admin">
        <article v-for="item in items" :key="item.id" class="media-admin-card">
          <div class="media-admin-card__thumb" :class="{ 'is-video': item.mediaType === 'VIDEO' }">
            <img
              v-if="item.mediaType === 'IMAGE' && !failedThumbs.has(item.id)"
              :src="item.streamUrl"
              :alt="item.title || '素材缩略图'"
              decoding="async"
              @error="failedThumbs.add(item.id)"
            />
            <span v-else class="media-admin-card__placeholder">
              <el-icon><component :is="item.mediaType === 'VIDEO' ? VideoPlay : Picture" /></el-icon>
              <span>{{
                item.mediaType === 'VIDEO'
                  ? '视频素材 · 点击预览播放'
                  : '缩略图加载失败 · 可打开预览重试'
              }}</span>
            </span>

            <div class="media-admin-card__badges">
              <span class="admin-chip" :class="adminVisibilityClass(item.visibility)">
                {{ adminVisibilityLabel(item.visibility) }}
              </span>
              <span
                class="admin-chip admin-chip--type"
                :class="{ 'is-video': item.mediaType === 'VIDEO' }"
              >
                {{ adminMediaTypeLabel(item.mediaType) }}
              </span>
            </div>
            <span class="media-admin-card__id">#{{ item.id }}</span>
          </div>

          <div class="media-admin-card__body">
            <h2 class="media-admin-card__title" :title="item.title || ''">
              {{ item.title || '未命名拾光' }}
            </h2>

            <RouterLink
              :to="{ name: 'admin-media', query: { userId: String(item.owner.id) } }"
              class="media-admin-card__owner"
              :title="`查看 ${item.owner.nickname || item.owner.username} 的全部素材`"
            >
              <UserAvatar
                :src="item.owner.avatarUrl"
                :name="item.owner.nickname || item.owner.username"
                :size="22"
                decorative
              />
              <span class="media-admin-card__owner-name">{{ item.owner.nickname || item.owner.username }}</span>
              <span class="media-admin-card__owner-handle">@{{ item.owner.username }}</span>
            </RouterLink>

            <div class="media-admin-card__meta">
              <span class="media-admin-card__time">
                <el-icon><Calendar /></el-icon>
                {{ formatDateTimeCN(item.createdAt) }}
              </span>
              <span class="media-admin-card__size">{{ formatFileSize(item.fileSize) }}</span>
            </div>

            <div class="media-admin-card__actions">
              <button
                type="button"
                class="admin-btn admin-btn--sm media-preview-btn"
                :aria-label="`预览 ${item.title || '素材'}`"
                @click="openPreview(item)"
              >
                <el-icon><View /></el-icon>
                预览
              </button>
              <a
                :href="item.downloadUrl"
                class="admin-btn admin-btn--sm media-download-btn"
                download
                :aria-label="`下载 ${item.title || '原文件'} 原文件`"
              >
                <el-icon><Download /></el-icon>
                下载原文件
              </a>
            </div>
          </div>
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
    </template>

    <AdminMediaPreview :media="previewItem" @close="previewItem = null" />
  </div>
</template>

<style scoped>
.is-spinning {
  animation: admin-spin 0.8s linear infinite;
}

.media-filters__selects {
  align-items: flex-end;
}

.media-filters__active {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 10px;
  padding-top: 2px;
}

.media-filters__active-note {
  font-size: 10px;
  color: var(--adm-muted-light);
  letter-spacing: 0.02em;
}

.media-toolbar-chip {
  color: var(--adm-text-soft);
}

.media-toolbar-readonly {
  color: var(--adm-muted-light);
}

.media-grid-admin {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 282px), 1fr));
  gap: 14px;
}

/* ---------------- 素材卡 ---------------- */

.media-admin-card {
  display: flex;
  flex-direction: column;
  min-width: 0;
  border-radius: 20px;
  border: 1px solid var(--adm-border);
  background: linear-gradient(170deg, rgba(35, 29, 24, 0.94) 0%, rgba(21, 17, 14, 0.96) 100%);
  box-shadow: var(--adm-shadow-soft);
  overflow: hidden;
  transition:
    transform 0.3s var(--ease-out),
    border-color 0.3s ease,
    box-shadow 0.3s ease;
}

.media-admin-card:hover {
  transform: translateY(-3px);
  border-color: rgba(216, 173, 106, 0.34);
  box-shadow: 0 26px 52px -28px rgba(0, 0, 0, 0.9);
}

.media-admin-card__thumb {
  position: relative;
  width: 100%;
  aspect-ratio: 16 / 10;
  background:
    radial-gradient(circle at 30% 25%, rgba(216, 173, 106, 0.1), transparent 70%),
    #0b0908;
  overflow: hidden;
}

.media-admin-card__thumb img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: cover;
  transition: transform 0.5s var(--ease-out);
}

.media-admin-card:hover .media-admin-card__thumb img {
  transform: scale(1.035);
}

.media-admin-card__placeholder {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 7px;
  width: 100%;
  height: 100%;
  padding: 12px;
  text-align: center;
  color: var(--adm-muted);
  font-size: 10px;
  line-height: 1.6;
}

.media-admin-card__placeholder .el-icon {
  font-size: 34px;
  color: var(--adm-gold);
  opacity: 0.85;
}

.media-admin-card__thumb.is-video .media-admin-card__placeholder .el-icon {
  color: var(--adm-blue);
}

.media-admin-card__badges {
  position: absolute;
  top: 10px;
  left: 10px;
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  max-width: calc(100% - 64px);
}

.media-admin-card__badges .admin-chip {
  backdrop-filter: blur(8px);
  box-shadow: 0 4px 12px rgba(0, 0, 0, 0.3);
}

.media-admin-card__id {
  position: absolute;
  top: 10px;
  right: 10px;
  padding: 3px 7px;
  border-radius: 999px;
  background: rgba(8, 6, 5, 0.68);
  border: 1px solid rgba(255, 255, 255, 0.09);
  font-family: var(--font-mono);
  font-size: 9px;
  color: var(--adm-text-soft);
  backdrop-filter: blur(8px);
}

.media-admin-card__body {
  display: flex;
  flex-direction: column;
  gap: 8px;
  flex: 1;
  min-width: 0;
  padding: 13px 14px 12px;
}

.media-admin-card__title {
  font-family: var(--font-cn-display);
  font-size: 18px;
  font-weight: 700;
  line-height: 1.4;
  letter-spacing: 0.012em;
  color: var(--adm-text);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  overflow-wrap: anywhere;
  min-height: 2.8em;
}

.media-admin-card__owner {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  align-self: flex-start;
  max-width: 100%;
  padding: 2px 6px 2px 2px;
  margin-left: -2px;
  border-radius: 999px;
  border: 1px solid transparent;
  transition:
    background-color 0.2s ease,
    border-color 0.2s ease;
}

.media-admin-card__owner:hover {
  background: rgba(216, 173, 106, 0.08);
  border-color: var(--adm-border);
}

.media-admin-card__owner-name {
  font-size: 11px;
  font-weight: 600;
  color: var(--adm-text-soft);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.media-admin-card__owner-handle {
  font-family: var(--font-mono);
  font-size: 9.5px;
  color: var(--adm-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.media-admin-card__meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 4px 8px;
  padding-top: 8px;
  border-top: 1px dashed var(--adm-border);
  font-size: 10px;
  color: var(--adm-muted);
}

.media-admin-card__time {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-family: var(--font-mono);
  font-size: 9.5px;
  font-variant-numeric: tabular-nums;
}

.media-admin-card__time .el-icon {
  font-size: 11px;
  color: var(--adm-muted-light);
}

.media-admin-card__size {
  font-family: var(--font-mono);
  font-size: 9.5px;
  color: var(--adm-text-soft);
}

.media-admin-card__actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 3px;
}

.media-admin-card__actions .admin-btn {
  text-decoration: none;
}

.media-download-btn {
  color: var(--adm-gold-soft);
}

/* ---------------- 骨架 ---------------- */

.media-sk-card {
  display: flex;
  flex-direction: column;
  border-radius: 20px;
  border: 1px solid var(--adm-border);
  background: rgba(25, 21, 17, 0.7);
  overflow: hidden;
}

.media-sk-card__thumb {
  width: 100%;
  aspect-ratio: 16 / 10;
  border-radius: 0;
}

.media-sk-card__body {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 14px;
}

.media-sk-card__actions {
  display: flex;
  gap: 6px;
  margin-top: 4px;
}

@media (max-width: 760px) {
  .media-admin-page :deep(.admin-filters) {
    padding: 12px;
  }

  .media-filters__selects {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .media-filters__selects .admin-filter:last-child {
    grid-column: span 2;
  }

  .media-grid-admin {
    grid-template-columns: minmax(0, 1fr);
    gap: 11px;
  }

  .media-admin-card {
    border-radius: 18px;
  }

  .media-admin-card__thumb {
    aspect-ratio: 16 / 9;
  }

  .media-admin-card__title {
    font-size: 19px;
    min-height: 0;
    -webkit-line-clamp: 2;
  }

  .media-admin-card__actions .admin-btn {
    flex: 1 1 auto;
  }
}
</style>
