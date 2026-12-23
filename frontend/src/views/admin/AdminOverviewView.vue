<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import {
  ArrowRight,
  Clock,
  Connection,
  Picture,
  Refresh,
  User,
  VideoPlay,
  View,
  WarningFilled,
} from '@element-plus/icons-vue'
import { adminMedia, adminOverview } from '@/api/admin'
import type { AdminMediaVO, AdminOverviewVO } from '@/types/admin'
import { toApiError } from '@/api/http'
import { formatDateTimeCN, formatFileSize } from '@/utils/format'
import {
  adminMediaTypeLabel,
  adminVisibilityClass,
  adminVisibilityLabel,
  formatAdminNumber,
} from '@/utils/admin'
import { normalizeProcessStatus } from '@/utils/media'
import AdminState from '@/components/admin/AdminState.vue'
import AdminMediaPreview from '@/components/admin/AdminMediaPreview.vue'
import UserAvatar from '@/components/UserAvatar.vue'

/**
 * 第 3 期 · 管理台总览。
 * 数据源：GET /api/admin/overview + GET /api/admin/media?page=1&size=5&sort=NEWEST。
 * 全部只读；不渲染任何编辑/删除入口。
 */
const overview = ref<AdminOverviewVO | null>(null)
const overviewLoading = ref(true)
const overviewError = ref('')
let overviewSeq = 0

const recent = ref<AdminMediaVO[]>([])
const recentLoading = ref(true)
const recentError = ref('')
let recentSeq = 0

const refreshing = ref(false)
const previewItem = ref<AdminMediaVO | null>(null)
const failedThumbs = reactive(new Set<number>())

const visibilityRows = computed(() => {
  const data = overview.value
  if (!data) return []
  const sum = data.publicTotal + data.friendsTotal + data.privateTotal
  const total = Math.max(1, sum)
  return [
    {
      key: 'public',
      label: '公开',
      hint: 'PUBLIC',
      count: data.publicTotal,
      pct: sum > 0 ? Math.round((data.publicTotal / total) * 100) : 0,
      chipClass: 'is-public',
    },
    {
      key: 'friends',
      label: '仅好友',
      hint: 'FRIENDS',
      count: data.friendsTotal,
      pct: sum > 0 ? Math.round((data.friendsTotal / total) * 100) : 0,
      chipClass: 'is-friends',
    },
    {
      key: 'private',
      label: '私密',
      hint: 'PRIVATE',
      count: data.privateTotal,
      pct: sum > 0 ? Math.round((data.privateTotal / total) * 100) : 0,
      chipClass: 'is-private',
    },
  ]
})

async function loadOverview(showSkeleton = true): Promise<void> {
  const seq = ++overviewSeq
  if (showSkeleton) overviewLoading.value = true
  overviewError.value = ''
  try {
    const data = await adminOverview()
    if (seq !== overviewSeq) return
    overview.value = data
  } catch (error) {
    if (seq !== overviewSeq) return
    const apiError = toApiError(error)
    if (apiError.status === 401) return // 由管理端拦截器统一清态并跳登录
    overviewError.value = apiError.message || '总览数据加载失败，请稍后重试'
  } finally {
    if (seq === overviewSeq) overviewLoading.value = false
  }
}

async function loadRecent(showSkeleton = true): Promise<void> {
  const seq = ++recentSeq
  if (showSkeleton) recentLoading.value = true
  recentError.value = ''
  try {
    const result = await adminMedia({ page: 1, size: 5, sort: 'NEWEST' })
    if (seq !== recentSeq) return
    recent.value = Array.isArray(result.items) ? result.items : []
  } catch (error) {
    if (seq !== recentSeq) return
    const apiError = toApiError(error)
    if (apiError.status === 401) return
    recentError.value = apiError.message || '最近上传加载失败，请稍后重试'
  } finally {
    if (seq === recentSeq) recentLoading.value = false
  }
}

function retryAll(): void {
  void loadOverview(true)
  void loadRecent(true)
}

function retryRecent(): void {
  void loadRecent(true)
}

async function refreshAll(): Promise<void> {
  if (refreshing.value) return
  refreshing.value = true
  try {
    await Promise.all([loadOverview(false), loadRecent(false)])
  } finally {
    refreshing.value = false
  }
}

/**
 * 第 4b 期 · 「最近上传」缩略图（与 AdminMediaView 同规则）：
 *  - READY 且有 coverUrl（图片 / 视频）：用 admin cover（/api/admin/media/{id}/cover），不请求 stream；
 *  - READY 旧图片无 cover：回退 admin streamUrl（原行为）；
 *  - READY 旧视频无 cover / 非 READY（PENDING/PROCESSING/FAILED）：图标占位，不请求 cover / stream；
 *  - 封面或旧图缩略图加载失败：failedThumbs 记录后直接显示图标 fallback（不回退 stream，避免二次请求）。
 */
function recentThumbKind(
  item: AdminMediaVO,
): 'cover' | 'stream' | 'placeholder' | 'processing' | 'failed' {
  // 封面 / 旧图缩略图加载失败：保持图标 fallback（不回退 stream，避免二次请求）
  if (failedThumbs.has(item.id)) return 'failed'
  const status = normalizeProcessStatus(item.processStatus)
  if (status !== 'READY') return status === 'FAILED' ? 'failed' : 'processing'
  if (item.coverUrl) return 'cover'
  return item.mediaType === 'IMAGE' ? 'stream' : 'placeholder'
}

function recentThumbSrc(item: AdminMediaVO): string | null {
  if (normalizeProcessStatus(item.processStatus) !== 'READY') return null
  if (item.coverUrl) return item.coverUrl
  return item.mediaType === 'IMAGE' ? item.streamUrl : null
}

function openPreview(item: AdminMediaVO): void {
  previewItem.value = item
}

onMounted(() => {
  void loadOverview()
  void loadRecent()
})

onBeforeUnmount(() => {
  overviewSeq += 1
  recentSeq += 1
  previewItem.value = null
})
</script>

<template>
  <div id="admin-overview" class="admin-page ov-page">
    <header class="admin-page__head">
      <div class="admin-page__head-main">
        <p class="admin-eyebrow">OVERVIEW · 运营总览</p>
        <h1 class="admin-title">数据总览</h1>
        <p class="admin-desc">
          只读运营快照：用户与角色、全部素材（含私密）、三档可见性分布、好友关系与申请。所有数据直接来自管理员只读接口，不提供修改或删除。
        </p>
      </div>
      <div class="admin-head-actions">
        <span v-if="overview" class="ov-snapshot">
          <el-icon><Clock /></el-icon>
          快照 {{ formatDateTimeCN(overview.serverTime) }}
        </span>
        <button
          type="button"
          class="admin-btn"
          :disabled="refreshing || overviewLoading"
          @click="refreshAll"
        >
          <el-icon :class="{ 'is-spinning': refreshing }"><Refresh /></el-icon>
          {{ refreshing ? '刷新中…' : '刷新数据' }}
        </button>
      </div>
    </header>

    <!-- 刷新失败但已有旧数据：保留旧快照 + 行内错误 -->
    <div
      v-if="overviewError && overview"
      class="admin-alert is-error"
      role="alert"
      style="align-items: center; justify-content: space-between"
    >
      <span><el-icon><WarningFilled /></el-icon> 刷新失败：{{ overviewError }}</span>
      <button type="button" class="admin-btn admin-btn--sm" @click="retryAll">重试</button>
    </div>

    <!-- 首屏加载骨架 -->
    <template v-if="overviewLoading && !overview">
      <div class="ov-stats" aria-hidden="true">
        <div v-for="index in 4" :key="index" class="ov-card ov-card--sk">
          <div class="ov-sk-top">
            <span class="admin-sk admin-sk--block" style="width: 34px; height: 34px"></span>
            <span class="admin-sk admin-sk--line" style="width: 62px"></span>
          </div>
          <span class="admin-sk admin-sk--title" style="width: 46%; height: 40px; margin-top: 18px"></span>
          <span class="admin-sk admin-sk--line" style="width: 100%; margin-top: 20px"></span>
          <span class="admin-sk admin-sk--line" style="width: 86%; margin-top: 10px"></span>
        </div>
      </div>
      <div class="ov-quick" aria-hidden="true">
        <div v-for="index in 3" :key="index" class="ov-quick__item ov-quick__item--sk">
          <span class="admin-sk admin-sk--block" style="width: 38px; height: 38px"></span>
          <span class="ov-sk-quick-lines">
            <span class="admin-sk admin-sk--title" style="width: 80px"></span>
            <span class="admin-sk admin-sk--line" style="width: 190px"></span>
          </span>
        </div>
      </div>
      <div class="admin-panel" aria-hidden="true">
        <div class="admin-panel__head">
          <span class="admin-sk admin-sk--title" style="width: 96px"></span>
        </div>
        <div class="admin-panel__body ov-sk-recent">
          <div v-for="index in 4" :key="index" class="ov-sk-recent-row">
            <span class="admin-sk admin-sk--block" style="width: 72px; height: 54px"></span>
            <span class="ov-sk-recent-lines">
              <span class="admin-sk admin-sk--title" style="width: 36%"></span>
              <span class="admin-sk admin-sk--line" style="width: 58%"></span>
            </span>
            <span class="admin-sk admin-sk--line" style="width: 92px"></span>
          </div>
        </div>
      </div>
    </template>

    <!-- 首屏失败 -->
    <div v-else-if="overviewError && !overview" class="admin-panel">
      <AdminState
        variant="error"
        title="总览数据没有加载出来"
        :description="overviewError"
      >
        <button type="button" class="admin-btn admin-btn--primary" @click="retryAll">
          <el-icon><Refresh /></el-icon>
          重新加载
        </button>
      </AdminState>
    </div>

    <!-- 正常数据 -->
    <template v-else-if="overview">
      <section class="ov-stats" aria-label="核心运营数据">
        <!-- 用户 -->
        <article class="ov-card ov-card--users">
          <div class="ov-card__top">
            <span class="ov-card__icon"><el-icon><User /></el-icon></span>
            <span class="ov-card__label">用户总数</span>
            <span class="ov-card__en">USERS</span>
          </div>
          <p class="ov-card__value">
            {{ formatAdminNumber(overview.userTotal) }}<span>人</span>
          </p>
          <dl class="ov-card__breakdown">
            <div>
              <dt>普通用户</dt>
              <dd>{{ formatAdminNumber(overview.userRegular) }}</dd>
            </div>
            <div>
              <dt>管理员</dt>
              <dd>{{ formatAdminNumber(overview.adminTotal) }}</dd>
            </div>
            <div>
              <dt>7 日新增</dt>
              <dd class="is-accent">{{ formatAdminNumber(overview.newUsers7d) }}</dd>
            </div>
          </dl>
          <RouterLink :to="{ name: 'admin-users' }" class="ov-card__link">
            查看用户总览
            <el-icon><ArrowRight /></el-icon>
          </RouterLink>
        </article>

        <!-- 素材 -->
        <article class="ov-card ov-card--media">
          <div class="ov-card__top">
            <span class="ov-card__icon"><el-icon><Picture /></el-icon></span>
            <span class="ov-card__label">素材总数</span>
            <span class="ov-card__en">MEDIA</span>
          </div>
          <p class="ov-card__value">
            {{ formatAdminNumber(overview.mediaTotal) }}<span>件</span>
          </p>
          <dl class="ov-card__breakdown">
            <div>
              <dt>图片</dt>
              <dd>{{ formatAdminNumber(overview.imageTotal) }}</dd>
            </div>
            <div>
              <dt>视频</dt>
              <dd>{{ formatAdminNumber(overview.videoTotal) }}</dd>
            </div>
            <div>
              <dt>占用空间</dt>
              <dd :title="`${overview.mediaBytes} bytes`">{{ formatFileSize(overview.mediaBytes) }}</dd>
            </div>
          </dl>
          <RouterLink :to="{ name: 'admin-media' }" class="ov-card__link">
            查看全部素材
            <el-icon><ArrowRight /></el-icon>
          </RouterLink>
        </article>

        <!-- 三档可见性 -->
        <article class="ov-card ov-card--visibility">
          <div class="ov-card__top">
            <span class="ov-card__icon"><el-icon><View /></el-icon></span>
            <span class="ov-card__label">三档可见性分布</span>
            <span class="ov-card__en">VISIBILITY</span>
          </div>
          <div class="ov-visibility">
            <div v-for="row in visibilityRows" :key="row.key" class="ov-visibility__row">
              <span class="admin-chip" :class="row.chipClass">{{ row.label }}</span>
              <span class="ov-visibility__hint">{{ row.hint }}</span>
              <strong>{{ formatAdminNumber(row.count) }}</strong>
              <span class="ov-visibility__pct">{{ row.pct }}%</span>
            </div>
          </div>
          <div class="ov-visibility__bar" aria-hidden="true">
            <span
              v-for="row in visibilityRows"
              v-show="row.count > 0"
              :key="`bar-${row.key}`"
              :class="`is-${row.key}`"
              :style="{ width: `${row.pct}%` }"
            ></span>
          </div>
          <p class="ov-card__footnote">管理员可见全部三档素材（含私密）；用户前台仍按既有可见性规则过滤。</p>
        </article>

        <!-- 好友与申请 -->
        <article class="ov-card ov-card--friends">
          <div class="ov-card__top">
            <span class="ov-card__icon"><el-icon><Connection /></el-icon></span>
            <span class="ov-card__label">好友与申请</span>
            <span class="ov-card__en">FRIENDS</span>
          </div>
          <p class="ov-card__value">
            {{ formatAdminNumber(overview.friendPairTotal) }}<span>对好友</span>
          </p>
          <dl class="ov-card__breakdown">
            <div>
              <dt>好友对数</dt>
              <dd>{{ formatAdminNumber(overview.friendPairTotal) }}</dd>
            </div>
            <div>
              <dt>待处理申请</dt>
              <dd class="is-accent">{{ formatAdminNumber(overview.friendApplyPending) }}</dd>
            </div>
            <div>
              <dt>申请总数</dt>
              <dd>{{ formatAdminNumber(overview.friendApplyTotal) }}</dd>
            </div>
          </dl>
          <RouterLink :to="{ name: 'admin-friends' }" class="ov-card__link">
            查看好友管理
            <el-icon><ArrowRight /></el-icon>
          </RouterLink>
        </article>
      </section>

      <!-- 服务器时间 / 只读提示 -->
      <section class="ov-server" aria-label="服务器时间与只读提示">
        <span class="ov-server__item">
          <el-icon><Clock /></el-icon>
          <span>服务器时间</span>
          <strong>{{ formatDateTimeCN(overview.serverTime) }}</strong>
          <span class="ov-server__raw">{{ overview.serverTime }}</span>
        </span>
        <span class="ov-server__divider" aria-hidden="true"></span>
        <span class="ov-server__item ov-server__item--note">
          只读审计台 · 仅查询，无编辑 / 删除 / 上传操作
        </span>
      </section>

      <!-- 快捷入口 -->
      <section class="ov-quick" aria-label="快捷入口">
        <RouterLink :to="{ name: 'admin-users' }" class="ov-quick__item">
          <span class="ov-quick__icon"><el-icon><User /></el-icon></span>
          <span class="ov-quick__text">
            <strong>用户总览</strong>
            <small>搜索用户与角色、素材数、好友数、注册时间</small>
          </span>
          <el-icon class="ov-quick__arrow"><ArrowRight /></el-icon>
        </RouterLink>
        <RouterLink :to="{ name: 'admin-media' }" class="ov-quick__item">
          <span class="ov-quick__icon"><el-icon><Picture /></el-icon></span>
          <span class="ov-quick__text">
            <strong>全部素材</strong>
            <small>按关键词、所属用户、可见性筛选；预览 / 下载原文件</small>
          </span>
          <el-icon class="ov-quick__arrow"><ArrowRight /></el-icon>
        </RouterLink>
        <RouterLink :to="{ name: 'admin-friends' }" class="ov-quick__item">
          <span class="ov-quick__icon"><el-icon><Connection /></el-icon></span>
          <span class="ov-quick__text">
            <strong>好友关系</strong>
            <small>好友关系与全部申请记录（状态筛选 / 搜索）</small>
          </span>
          <el-icon class="ov-quick__arrow"><ArrowRight /></el-icon>
        </RouterLink>
      </section>

      <!-- 最近上传 5 条 -->
      <section class="admin-panel ov-recent" aria-labelledby="ov-recent-title">
        <div class="admin-panel__head">
          <div>
            <h2 id="ov-recent-title" class="admin-panel__title">
              <el-icon><Clock /></el-icon>
              最近上传
            </h2>
            <p class="admin-panel__sub">
              最近 5 条素材 · 包含全部可见性（私密内容仅管理员可见）
            </p>
          </div>
          <RouterLink :to="{ name: 'admin-media' }" class="admin-link">
            查看全部素材
            <el-icon><ArrowRight /></el-icon>
          </RouterLink>
        </div>

        <div class="admin-panel__body">
          <div v-if="recentLoading" class="ov-recent-skeleton" aria-hidden="true">
            <div v-for="index in 5" :key="index" class="ov-sk-recent-row">
              <span class="admin-sk admin-sk--block" style="width: 76px; height: 56px"></span>
              <span class="ov-sk-recent-lines">
                <span class="admin-sk admin-sk--title" style="width: 40%"></span>
                <span class="admin-sk admin-sk--line" style="width: 62%"></span>
              </span>
              <span class="admin-sk admin-sk--line" style="width: 96px"></span>
            </div>
          </div>

          <AdminState
            v-else-if="recentError && recent.length === 0"
            variant="error"
            compact
            title="最近上传没有加载出来"
            :description="recentError"
          >
            <button type="button" class="admin-btn admin-btn--sm" @click="retryRecent">
              <el-icon><Refresh /></el-icon>
              重试
            </button>
          </AdminState>

          <AdminState
            v-else-if="recent.length === 0"
            variant="empty"
            compact
            title="还没有上传记录"
            description="当用户上传第一份素材后，最近上传会出现在这里。"
          >
            <RouterLink :to="{ name: 'admin-media' }" class="admin-btn admin-btn--sm">
              去全部素材
              <el-icon><ArrowRight /></el-icon>
            </RouterLink>
          </AdminState>

          <div v-else class="recent-list">
            <div v-if="recentError" class="admin-alert is-error" role="alert">
              <el-icon><WarningFilled /></el-icon>
              <span>最近上传刷新失败：{{ recentError }}</span>
              <button type="button" class="admin-btn admin-btn--sm" @click="retryRecent">重试</button>
            </div>
            <article
              v-for="item in recent"
              :key="item.id"
              class="recent-row"
              :data-media-id="item.id"
              :data-process-status="normalizeProcessStatus(item.processStatus)"
            >
              <div
                class="recent-row__thumb"
                :class="{ 'is-video': item.mediaType === 'VIDEO' }"
                :data-thumb="recentThumbKind(item)"
              >
                <!-- 第 4b 期：cover 优先（图片 + 视频）；旧图无 cover 回退 stream；旧视频/非 READY 图标占位 -->
                <img
                  v-if="recentThumbSrc(item) && !failedThumbs.has(item.id)"
                  :src="recentThumbSrc(item) || ''"
                  :alt="
                    item.mediaType === 'VIDEO'
                      ? item.title
                        ? `${item.title} 封面`
                        : '视频封面'
                      : item.title || '素材缩略图'
                  "
                  decoding="async"
                  loading="lazy"
                  @error="failedThumbs.add(item.id)"
                />
                <span v-else class="recent-row__thumb-fallback">
                  <el-icon><component :is="item.mediaType === 'VIDEO' ? VideoPlay : Picture" /></el-icon>
                </span>
              </div>

              <div class="recent-row__main">
                <div class="recent-row__title-line">
                  <h3 class="recent-row__title">{{ item.title || '未命名拾光' }}</h3>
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
                <div class="recent-row__owner">
                  <UserAvatar
                    :src="item.owner.avatarUrl"
                    :name="item.owner.nickname || item.owner.username"
                    :size="20"
                    decorative
                  />
                  <span class="recent-row__owner-name">{{ item.owner.nickname || item.owner.username }}</span>
                  <span class="recent-row__owner-handle">@{{ item.owner.username }}</span>
                  <span class="recent-row__dot" aria-hidden="true">·</span>
                  <span>{{ formatFileSize(item.fileSize) }}</span>
                </div>
              </div>

              <time class="recent-row__time" :datetime="item.createdAt">
                {{ formatDateTimeCN(item.createdAt) }}
              </time>

              <div class="recent-row__actions">
                <button
                  type="button"
                  class="admin-btn admin-btn--sm"
                  :aria-label="`预览 ${item.title || '素材'}`"
                  @click="openPreview(item)"
                >
                  <el-icon><View /></el-icon>
                  预览
                </button>
                <RouterLink
                  :to="{ name: 'admin-media', query: { userId: String(item.owner.id) } }"
                  class="admin-btn admin-btn--sm admin-btn--quiet"
                  :aria-label="`查看 ${item.owner.nickname || item.owner.username} 的全部素材`"
                >
                  该用户素材
                </RouterLink>
              </div>
            </article>
          </div>
        </div>
      </section>
    </template>

    <AdminMediaPreview :media="previewItem" @close="previewItem = null" />
  </div>
</template>

<style scoped>
.ov-snapshot {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 11px;
  color: var(--adm-muted);
  letter-spacing: 0.01em;
  white-space: nowrap;
}

.ov-snapshot .el-icon {
  font-size: 12px;
  color: var(--adm-gold);
}

.is-spinning {
  animation: admin-spin 0.8s linear infinite;
}

/* ---------------- 核心指标卡 ---------------- */

.ov-stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}

.ov-card {
  position: relative;
  display: flex;
  flex-direction: column;
  min-width: 0;
  padding: 18px 18px 14px;
  border-radius: 22px;
  border: 1px solid var(--adm-border);
  background:
    radial-gradient(220px 160px at 100% 0%, rgba(216, 173, 106, 0.1), transparent 72%),
    linear-gradient(165deg, rgba(40, 33, 27, 0.94) 0%, rgba(22, 18, 15, 0.95) 100%);
  box-shadow: var(--adm-shadow-soft);
  overflow: hidden;
  transition:
    transform 0.3s var(--ease-out),
    border-color 0.3s ease,
    box-shadow 0.3s ease;
}

.ov-card::before {
  content: '';
  position: absolute;
  top: 0;
  left: 20px;
  right: 20px;
  height: 2px;
  background: linear-gradient(90deg, transparent, var(--adm-gold), transparent);
  opacity: 0.55;
}

.ov-card:hover {
  transform: translateY(-3px);
  border-color: rgba(216, 173, 106, 0.32);
  box-shadow: 0 28px 54px -30px rgba(0, 0, 0, 0.85);
}

.ov-card--sk {
  gap: 10px;
  min-height: 226px;
  pointer-events: none;
}

.ov-card--sk::before {
  display: none;
}

.ov-sk-top {
  display: flex;
  align-items: center;
  gap: 9px;
}

.ov-card__top {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.ov-card__icon {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: 10px;
  border: 1px solid rgba(216, 173, 106, 0.3);
  background: rgba(216, 173, 106, 0.1);
  color: var(--adm-gold-strong);
  font-size: 16px;
}

.ov-card--friends .ov-card__icon {
  border-color: rgba(143, 182, 194, 0.28);
  background: var(--adm-blue-wash);
  color: #b7d4dc;
}

.ov-card--media .ov-card__icon {
  border-color: rgba(221, 151, 139, 0.3);
  background: var(--adm-rose-wash);
  color: #efb2a6;
}

.ov-card--visibility .ov-card__icon {
  border-color: rgba(147, 185, 142, 0.28);
  background: var(--adm-green-wash);
  color: #b8d4b2;
}

.ov-card__label {
  font-size: 11.5px;
  font-weight: 600;
  letter-spacing: 0.03em;
  color: var(--adm-text-soft);
  white-space: nowrap;
}

.ov-card__en {
  margin-left: auto;
  font-family: var(--font-mono);
  font-size: 8px;
  font-weight: 600;
  letter-spacing: 0.14em;
  color: var(--adm-muted-light);
}

.ov-card__value {
  display: flex;
  align-items: baseline;
  gap: 6px;
  margin-top: 12px;
  font-family: var(--font-display);
  font-size: clamp(34px, 3.2vw, 42px);
  font-weight: 700;
  line-height: 1.05;
  letter-spacing: -0.01em;
  color: var(--adm-text);
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}

.ov-card__value span {
  font-family: var(--font-sans);
  font-size: 10.5px;
  font-weight: 500;
  letter-spacing: 0.02em;
  color: var(--adm-muted);
}

.ov-card__breakdown {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  margin: 16px 0 0;
  padding-top: 11px;
  border-top: 1px dashed var(--adm-border);
}

.ov-card__breakdown > div {
  min-width: 0;
}

.ov-card__breakdown dt {
  font-size: 9.5px;
  line-height: 1.5;
  letter-spacing: 0.015em;
  color: var(--adm-muted);
  white-space: nowrap;
}

.ov-card__breakdown dd {
  margin: 3px 0 0;
  font-size: 13.5px;
  font-weight: 700;
  line-height: 1.35;
  color: var(--adm-text);
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}

.ov-card__breakdown dd.is-accent {
  color: var(--adm-gold-strong);
}

.ov-card__link {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  align-self: flex-start;
  margin-top: 14px;
  padding: 3px 0;
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.015em;
  color: var(--adm-muted);
  transition: color 0.2s ease;
}

.ov-card__link .el-icon {
  font-size: 10px;
  transition: transform 0.22s var(--ease-out);
}

.ov-card__link:hover {
  color: var(--adm-gold-strong);
}

.ov-card__link:hover .el-icon {
  transform: translateX(2px);
}

/* 可见性卡片 */

.ov-visibility {
  display: flex;
  flex-direction: column;
  gap: 7px;
  margin-top: 13px;
}

.ov-visibility__row {
  display: flex;
  align-items: center;
  gap: 7px;
  min-width: 0;
}

.ov-visibility__row strong {
  margin-left: auto;
  font-family: var(--font-display);
  font-size: 17px;
  font-weight: 700;
  line-height: 1;
  color: var(--adm-text);
  font-variant-numeric: tabular-nums;
}

.ov-visibility__hint {
  font-family: var(--font-mono);
  font-size: 8px;
  letter-spacing: 0.08em;
  color: var(--adm-muted-light);
}

.ov-visibility__pct {
  width: 36px;
  text-align: right;
  font-family: var(--font-mono);
  font-size: 9.5px;
  color: var(--adm-muted);
  font-variant-numeric: tabular-nums;
}

.ov-visibility__bar {
  display: flex;
  gap: 3px;
  height: 6px;
  margin-top: 12px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.05);
  overflow: hidden;
}

.ov-visibility__bar span {
  display: block;
  height: 100%;
  border-radius: 999px;
  min-width: 3px;
  transition: width 0.5s var(--ease-out);
}

.ov-visibility__bar .is-public {
  background: #9bbd94;
}

.ov-visibility__bar .is-friends {
  background: var(--adm-gold);
}

.ov-visibility__bar .is-private {
  background: #d48897;
}

.ov-card__footnote {
  margin-top: 10px;
  font-size: 9.5px;
  line-height: 1.65;
  color: var(--adm-muted-light);
}

/* ---------------- 服务器时间条 ---------------- */

.ov-server {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 14px;
  padding: 11px 16px;
  border-radius: 14px;
  border: 1px solid var(--adm-border);
  background: rgba(24, 20, 16, 0.62);
}

.ov-server__item {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 11px;
  line-height: 1.5;
  color: var(--adm-muted);
}

.ov-server__item > .el-icon {
  font-size: 12px;
  color: var(--adm-gold);
}

.ov-server__item strong {
  color: var(--adm-text);
  font-weight: 600;
}

.ov-server__raw {
  font-family: var(--font-mono);
  font-size: 9px;
  color: var(--adm-muted-light);
  letter-spacing: 0.015em;
}

.ov-server__divider {
  width: 1px;
  height: 12px;
  background: var(--adm-border);
}

.ov-server__item--note {
  margin-left: auto;
  font-size: 10px;
  color: var(--adm-muted-light);
  letter-spacing: 0.02em;
}

/* ---------------- 快捷入口 ---------------- */

.ov-quick {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.ov-quick__item {
  display: flex;
  align-items: center;
  gap: 11px;
  min-width: 0;
  padding: 14px 15px;
  border-radius: 16px;
  border: 1px solid var(--adm-border);
  background: rgba(25, 21, 17, 0.68);
  transition:
    border-color 0.22s ease,
    background-color 0.22s ease,
    transform 0.24s var(--ease-out);
}

.ov-quick__item:hover:not(.ov-quick__item--sk) {
  border-color: rgba(216, 173, 106, 0.38);
  background: rgba(216, 173, 106, 0.06);
  transform: translateY(-2px);
}

.ov-quick__item--sk {
  pointer-events: none;
  gap: 11px;
}

.ov-quick__icon {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  border-radius: 11px;
  border: 1px solid var(--adm-border-strong);
  background: rgba(216, 173, 106, 0.08);
  color: var(--adm-gold-strong);
  font-size: 17px;
}

.ov-quick__text {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  flex: 1;
}

.ov-quick__text strong {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--adm-text);
}

.ov-quick__text small {
  font-size: 10px;
  line-height: 1.55;
  color: var(--adm-muted);
  overflow: hidden;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}

.ov-quick__arrow {
  flex: none;
  font-size: 13px;
  color: var(--adm-muted-light);
  transition:
    transform 0.22s var(--ease-out),
    color 0.22s ease;
}

.ov-quick__item:hover .ov-quick__arrow {
  color: var(--adm-gold);
  transform: translateX(3px);
}

.ov-sk-quick-lines {
  display: flex;
  flex-direction: column;
  gap: 7px;
  flex: 1;
}

/* ---------------- 最近上传 ---------------- */

.ov-recent-skeleton,
.recent-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ov-sk-recent-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 10px;
}

.ov-sk-recent-lines {
  display: flex;
  flex-direction: column;
  gap: 7px;
  flex: 1;
  min-width: 0;
}

.recent-row {
  display: grid;
  grid-template-columns: 78px minmax(0, 1fr) auto auto;
  align-items: center;
  gap: 12px;
  padding: 9px 10px;
  border-radius: 14px;
  border: 1px solid transparent;
  transition:
    background-color 0.2s ease,
    border-color 0.2s ease;
}

.recent-row:hover {
  background: rgba(255, 255, 255, 0.025);
  border-color: var(--adm-border-soft);
}

.recent-row__thumb {
  position: relative;
  width: 78px;
  aspect-ratio: 4 / 3;
  border-radius: 10px;
  overflow: hidden;
  background: #0d0b09;
  border: 1px solid var(--adm-border);
  display: flex;
  align-items: center;
  justify-content: center;
}

.recent-row__thumb img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.recent-row__thumb-fallback {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 100%;
  font-size: 22px;
  color: var(--adm-gold);
  background:
    radial-gradient(circle at 30% 25%, rgba(216, 173, 106, 0.16), transparent 70%),
    #17130f;
}

.recent-row__thumb.is-video .recent-row__thumb-fallback {
  color: var(--adm-blue);
}

.recent-row__main {
  min-width: 0;
}

.recent-row__title-line {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px 7px;
  min-width: 0;
}

.recent-row__title {
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.5;
  color: var(--adm-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 100%;
}

.recent-row__owner {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 6px;
  margin-top: 4px;
  font-size: 10px;
  line-height: 1.5;
  color: var(--adm-muted);
}

.recent-row__owner-name {
  color: var(--adm-text-soft);
  font-size: 10.5px;
  font-weight: 600;
}

.recent-row__owner-handle {
  font-family: var(--font-mono);
  font-size: 9px;
  color: var(--adm-muted);
}

.recent-row__dot {
  color: var(--adm-muted-light);
}

.recent-row__time {
  font-family: var(--font-mono);
  font-size: 9.5px;
  line-height: 1.5;
  color: var(--adm-muted);
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}

.recent-row__actions {
  display: flex;
  align-items: center;
  gap: 4px;
}

/* ---------------- 响应式 ---------------- */

@media (max-width: 1280px) {
  .ov-stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .ov-quick {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@media (max-width: 1060px) {
  .ov-quick {
    grid-template-columns: minmax(0, 1fr);
  }

  .ov-server__item--note {
    margin-left: 0;
    flex-basis: 100%;
  }

  .ov-server__divider {
    display: none;
  }
}

@media (max-width: 760px) {
  .ov-snapshot {
    font-size: 10px;
  }

  .ov-stats {
    grid-template-columns: minmax(0, 1fr);
    gap: 10px;
  }

  .ov-card {
    padding: 15px 15px 12px;
    border-radius: 18px;
  }

  .ov-card__value {
    font-size: 34px;
    margin-top: 10px;
  }

  .ov-card__breakdown {
    margin-top: 12px;
  }

  .ov-card__breakdown dt {
    font-size: 9px;
  }

  .ov-server {
    padding: 10px 12px;
    gap: 6px 10px;
  }

  .ov-server__raw {
    display: none;
  }

  .ov-quick {
    gap: 8px;
  }

  .ov-quick__item {
    padding: 11px 12px;
    border-radius: 14px;
  }

  .recent-row {
    grid-template-columns: 64px minmax(0, 1fr);
    gap: 8px 10px;
    padding: 8px 4px 10px;
    border-bottom: 1px dashed var(--adm-border-soft);
    border-radius: 0;
  }

  .recent-row:last-child {
    border-bottom: 0;
  }

  .recent-row__thumb {
    width: 64px;
    grid-row: span 3;
    align-self: start;
  }

  .recent-row__time {
    grid-column: 2;
    font-size: 9px;
  }

  .recent-row__actions {
    grid-column: 2;
    gap: 4px;
  }

  .recent-row__title {
    white-space: normal;
  }

  .admin-panel__body {
    padding-left: 12px;
    padding-right: 12px;
  }
}

@media (max-width: 360px) {
  .ov-card__breakdown {
    gap: 4px;
  }

  .ov-card__breakdown dd {
    font-size: 12.5px;
  }
}
</style>
