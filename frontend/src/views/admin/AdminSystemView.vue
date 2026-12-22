<script setup lang="ts">
import { computed } from 'vue'
import {
  Bell,
  CircleCheck,
  Cpu,
  Histogram,
  Monitor,
  Odometer,
  Refresh,
  Timer,
  TrendCharts,
  WarningFilled,
} from '@element-plus/icons-vue'
import type { AdminSystemAlertVO } from '@/types/admin'
import { ADMIN_SYSTEM_POLL_MS, useAdminSystem } from '@/composables/useAdminSystem'
import { formatFileSize } from '@/utils/format'
import {
  alertLevelClass,
  alertLevelLabel,
  clampPercent,
  formatLoadAverage,
  formatPercent,
  formatSystemTime,
  formatUptime,
  isFiniteNumber,
  meterTone,
  thresholdValue,
} from '@/utils/adminSystem'
import AdminState from '@/components/admin/AdminState.vue'

/**
 * 第 4 期 · 服务器资源（/admin/system）。
 * GET /api/admin/system：服务器数量、基础信息、内存、磁盘、流量、阈值、告警。
 * 与 AdminLayout 的全局告警条共享同一份数据与 30s 轮询（页面不可见时暂停）；
 * 手动刷新按钮；首次加载失败展示错误重试，已有数据时刷新失败保留旧数据并给出内联重试。
 * 流量文件缺失时 traffic.available=false：该卡片降级为「流量统计暂不可用」，不展示误导性的 0。
 */
const { data, loading, error, lastSuccessAt, refresh } = useAdminSystem()

const autoRefreshLabel = `自动刷新 · 每 ${Math.round(ADMIN_SYSTEM_POLL_MS / 1000)} 秒`

const server = computed(() => data.value?.server ?? null)
const memory = computed(() => data.value?.memory ?? null)
const storage = computed(() => data.value?.storage ?? null)
const traffic = computed(() => data.value?.traffic ?? null)
const thresholds = computed(() => data.value?.thresholds ?? null)
const alerts = computed<AdminSystemAlertVO[]>(() => {
  const list = data.value?.alerts
  return Array.isArray(list) ? list : []
})
const generatedAt = computed(() => data.value?.generatedAt ?? null)
const serverCount = computed(() => {
  const count = data.value?.serverCount
  return isFiniteNumber(count) ? count : 1
})

const storageTone = computed(() =>
  meterTone(
    storage.value?.usedPercent,
    thresholdValue(thresholds.value, 'storageWarnPercent'),
    thresholdValue(thresholds.value, 'storageCriticalPercent'),
  ),
)
const trafficTone = computed(() =>
  meterTone(
    traffic.value?.usedPercent,
    thresholdValue(thresholds.value, 'trafficWarnPercent'),
    thresholdValue(thresholds.value, 'trafficCriticalPercent'),
  ),
)

const thresholdItems = computed(() => [
  {
    key: 'storage-warn',
    label: '存储 · 警告',
    value: thresholdValue(thresholds.value, 'storageWarnPercent'),
    tone: 'warning',
  },
  {
    key: 'storage-critical',
    label: '存储 · 严重',
    value: thresholdValue(thresholds.value, 'storageCriticalPercent'),
    tone: 'critical',
  },
  {
    key: 'traffic-warn',
    label: '流量 · 警告',
    value: thresholdValue(thresholds.value, 'trafficWarnPercent'),
    tone: 'warning',
  },
  {
    key: 'traffic-critical',
    label: '流量 · 严重',
    value: thresholdValue(thresholds.value, 'trafficCriticalPercent'),
    tone: 'critical',
  },
])

const lastSuccessClock = computed(() => {
  const timestamp = lastSuccessAt.value
  if (!timestamp) return '—'
  const date = new Date(timestamp)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
})

const liveText = computed(() => {
  if (loading.value) return '正在刷新服务器资源…'
  if (error.value) return '服务器资源刷新失败，当前展示上一次成功数据'
  return `服务器资源已更新，共 ${alerts.value.length} 条告警`
})

function alertMeta(alert: AdminSystemAlertVO): string {
  const parts: string[] = []
  if (isFiniteNumber(alert.percent)) parts.push(`当前 ${formatPercent(alert.percent)}`)
  if (isFiniteNumber(alert.thresholdPercent)) parts.push(`阈值 ${alert.thresholdPercent}%`)
  if (isFiniteNumber(alert.remainingBytes)) parts.push(`剩余 ${formatFileSize(alert.remainingBytes)}`)
  return parts.join(' · ')
}

function retry(): void {
  void refresh()
}
</script>

<template>
  <div id="admin-system" class="admin-page sys-page">
    <header class="admin-page__head">
      <div class="admin-page__head-main">
        <p class="admin-eyebrow">SERVER RESOURCES · 服务器资源</p>
        <h1 class="admin-title">服务器资源</h1>
        <p class="admin-desc">
          当前单机服务器的运行概览：主机与负载、内存、磁盘、流量估算，以及存储 / 流量告警阈值与实时告警。每 30 秒自动刷新，数据仅供运维参考。
        </p>
      </div>
      <div class="admin-head-actions sys-head-actions">
        <p class="sys-auto">
          <span class="sys-auto__dot" aria-hidden="true"></span>
          <span>{{ autoRefreshLabel }}</span>
        </p>
        <button
          type="button"
          class="admin-btn sys-refresh-btn"
          :disabled="loading"
          :aria-busy="loading"
          @click="retry"
        >
          <el-icon :class="{ 'is-spinning': loading }"><Refresh /></el-icon>
          {{ loading ? '刷新中…' : '刷新' }}
        </button>
      </div>
    </header>

    <!-- 首次加载：骨架 -->
    <div v-if="!data && loading" class="sys-skeleton" aria-hidden="true">
      <div class="sys-skeleton__card sys-skeleton__card--tall">
        <span class="admin-sk admin-sk--pill" style="width: 92px"></span>
        <span class="admin-sk admin-sk--block sys-skeleton__hero"></span>
        <span class="admin-sk admin-sk--line" style="width: 62%"></span>
      </div>
      <div class="sys-skeleton__card sys-skeleton__card--tall">
        <span class="admin-sk admin-sk--pill" style="width: 110px"></span>
        <span class="sys-skeleton__rows">
          <span v-for="n in 6" :key="n" class="sys-skeleton__row">
            <span class="admin-sk admin-sk--line" style="width: 28%"></span>
            <span class="admin-sk admin-sk--line" style="width: 44%"></span>
          </span>
        </span>
      </div>
      <div v-for="n in 3" :key="`res-${n}`" class="sys-skeleton__card">
        <span class="admin-sk admin-sk--pill" style="width: 84px"></span>
        <span class="admin-sk admin-sk--block sys-skeleton__meter"></span>
        <span class="admin-sk admin-sk--line" style="width: 70%"></span>
        <span class="admin-sk admin-sk--line" style="width: 52%"></span>
      </div>
      <div class="sys-skeleton__card sys-skeleton__card--wide">
        <span class="admin-sk admin-sk--pill" style="width: 100px"></span>
        <span class="admin-sk admin-sk--line" style="width: 58%"></span>
        <span class="admin-sk admin-sk--line" style="width: 42%"></span>
      </div>
    </div>

    <!-- 首次加载失败：错误重试 -->
    <div v-else-if="!data && error" class="admin-panel">
      <AdminState variant="error" title="服务器资源没有加载出来" :description="error">
        <button type="button" class="admin-btn admin-btn--primary" :disabled="loading" @click="retry">
          <el-icon :class="{ 'is-spinning': loading }"><Refresh /></el-icon>
          {{ loading ? '重新加载中…' : '重新加载' }}
        </button>
      </AdminState>
    </div>

    <template v-else-if="data">
      <div v-if="error" class="sys-refresh-error" role="alert">
        <el-icon><WarningFilled /></el-icon>
        <span class="sys-refresh-error__text">
          本次刷新失败（{{ error }}），以下为上一次成功获取的数据，可能不是最新状态。
        </span>
        <button type="button" class="sys-inline-retry" :disabled="loading" @click="retry">重试</button>
      </div>

      <p class="sr-only" role="status" aria-live="polite">{{ liveText }}</p>

      <!-- 概况：服务器数量 + 基础信息 -->
      <section class="sys-grid sys-grid--top" aria-label="服务器概况">
        <article class="sys-card sys-card--count">
          <div class="sys-card__head">
            <h2 class="sys-card__title">
              <span class="sys-card__icon"><el-icon><Monitor /></el-icon></span>
              服务器数量
            </h2>
            <span class="sys-card__en">FLEET</span>
          </div>
          <p class="sys-count">
            <strong class="sys-count__num">{{ serverCount }}</strong>
            <span class="sys-count__unit">台</span>
          </p>
          <p class="sys-count__note">单机部署 · 当前仅此一台服务器，所有服务运行在同一主机。</p>
          <dl class="sys-mini">
            <div>
              <dt>数据生成</dt>
              <dd class="sys-mono">{{ formatSystemTime(generatedAt) }}</dd>
            </div>
            <div>
              <dt>最近刷新</dt>
              <dd class="sys-mono">{{ lastSuccessClock }}</dd>
            </div>
          </dl>
        </article>

        <article class="sys-card sys-card--server">
          <div class="sys-card__head">
            <h2 class="sys-card__title">
              <span class="sys-card__icon"><el-icon><Cpu /></el-icon></span>
              基础信息
            </h2>
            <span class="sys-card__en">HOST</span>
          </div>
          <dl class="sys-kv sys-kv--server">
            <div>
              <dt>主机名</dt>
              <dd class="sys-mono">{{ server?.hostname || '—' }}</dd>
            </div>
            <div>
              <dt>操作系统</dt>
              <dd>{{ server?.os || '—' }}</dd>
            </div>
            <div>
              <dt>内核版本</dt>
              <dd class="sys-mono">{{ server?.kernel || '—' }}</dd>
            </div>
            <div>
              <dt>CPU 架构</dt>
              <dd class="sys-mono">{{ server?.architecture || '—' }}</dd>
            </div>
            <div class="sys-kv__wide">
              <dt>CPU 型号</dt>
              <dd>{{ server?.cpuModel || '—' }}</dd>
            </div>
            <div>
              <dt>CPU 核心数</dt>
              <dd>{{ server?.cpuCores ?? '—' }} 核</dd>
            </div>
            <div>
              <dt>系统负载（1 / 5 / 15 分钟）</dt>
              <dd class="sys-mono">{{ formatLoadAverage(server?.loadAverage) }}</dd>
            </div>
            <div>
              <dt>运行时长</dt>
              <dd>{{ formatUptime(server?.uptimeSeconds) }}</dd>
            </div>
            <div>
              <dt>Java 版本</dt>
              <dd class="sys-mono">{{ server?.javaVersion || '—' }}</dd>
            </div>
            <div>
              <dt>应用版本</dt>
              <dd class="sys-mono">{{ server?.appVersion || '—' }}</dd>
            </div>
          </dl>
        </article>
      </section>

      <!-- 资源：内存 / 磁盘 / 流量 -->
      <section class="sys-grid sys-grid--resources" aria-label="资源使用情况">
        <article class="sys-card sys-card--memory">
          <div class="sys-card__head">
            <h2 class="sys-card__title">
              <span class="sys-card__icon"><el-icon><Odometer /></el-icon></span>
              内存
            </h2>
            <span class="sys-badge">{{ formatPercent(memory?.usedPercent) }}</span>
          </div>
          <div
            class="sys-meter"
            role="progressbar"
            aria-label="内存使用率"
            aria-valuemin="0"
            aria-valuemax="100"
            :aria-valuenow="Math.round(clampPercent(memory?.usedPercent))"
          >
            <span
              class="sys-meter__fill tone-ok"
              :style="{ width: `${clampPercent(memory?.usedPercent)}%` }"
            ></span>
          </div>
          <p class="sys-meter__caption">
            <span>已用 {{ formatPercent(memory?.usedPercent) }}</span>
            <span class="sys-mono">
              {{ formatFileSize(memory?.usedBytes) }} / {{ formatFileSize(memory?.totalBytes) }}
            </span>
          </p>
          <dl class="sys-kv sys-kv--triple">
            <div>
              <dt>总内存</dt>
              <dd>{{ formatFileSize(memory?.totalBytes) }}</dd>
            </div>
            <div>
              <dt>已用</dt>
              <dd>{{ formatFileSize(memory?.usedBytes) }}</dd>
            </div>
            <div>
              <dt>可用</dt>
              <dd>{{ formatFileSize(memory?.availableBytes) }}</dd>
            </div>
          </dl>
          <div class="sys-subblock">
            <p class="sys-subblock__title">Swap 交换分区</p>
            <dl class="sys-kv sys-kv--triple">
              <div>
                <dt>总量</dt>
                <dd>{{ formatFileSize(memory?.swapTotalBytes) }}</dd>
              </div>
              <div>
                <dt>已用</dt>
                <dd>{{ formatFileSize(memory?.swapUsedBytes) }}</dd>
              </div>
              <div>
                <dt>使用率</dt>
                <dd>{{ formatPercent(memory?.swapUsedPercent) }}</dd>
              </div>
            </dl>
          </div>
        </article>

        <article class="sys-card sys-card--storage" :class="`is-${storageTone}`">
          <div class="sys-card__head">
            <h2 class="sys-card__title">
              <span class="sys-card__icon"><el-icon><Histogram /></el-icon></span>
              磁盘存储
            </h2>
            <span class="sys-badge" :class="`tone-${storageTone}`">
              {{ formatPercent(storage?.usedPercent) }}
            </span>
          </div>
          <div
            class="sys-meter"
            role="progressbar"
            aria-label="磁盘使用率"
            aria-valuemin="0"
            aria-valuemax="100"
            :aria-valuenow="Math.round(clampPercent(storage?.usedPercent))"
          >
            <span
              class="sys-meter__fill"
              :class="`tone-${storageTone}`"
              :style="{ width: `${clampPercent(storage?.usedPercent)}%` }"
            ></span>
          </div>
          <p class="sys-meter__caption">
            <span>已用 {{ formatPercent(storage?.usedPercent) }}</span>
            <span class="sys-mono">
              {{ formatFileSize(storage?.usedBytes) }} / {{ formatFileSize(storage?.totalBytes) }}
            </span>
          </p>
          <dl class="sys-kv sys-kv--triple">
            <div>
              <dt>总容量</dt>
              <dd>{{ formatFileSize(storage?.totalBytes) }}</dd>
            </div>
            <div>
              <dt>已用</dt>
              <dd>{{ formatFileSize(storage?.usedBytes) }}</dd>
            </div>
            <div>
              <dt>剩余可用</dt>
              <dd>{{ formatFileSize(storage?.freeBytes) }}</dd>
            </div>
            <div>
              <dt>上传目录占用</dt>
              <dd>{{ formatFileSize(storage?.uploadsBytes) }}</dd>
            </div>
            <div>
              <dt>上传文件数</dt>
              <dd>{{ storage?.uploadsFiles ?? '—' }} 个</dd>
            </div>
          </dl>
          <p class="sys-threshold-hint">
            告警阈值：警告 ≥ {{ thresholds?.storageWarnPercent ?? '—' }}% · 严重 ≥
            {{ thresholds?.storageCriticalPercent ?? '—' }}%
          </p>
        </article>

        <article
          class="sys-card sys-card--traffic"
          :class="[`is-${trafficTone}`, { 'is-unavailable': traffic?.available === false }]"
          :data-traffic-available="traffic?.available ? 'true' : 'false'"
        >
          <div class="sys-card__head">
            <h2 class="sys-card__title">
              <span class="sys-card__icon"><el-icon><TrendCharts /></el-icon></span>
              流量（本地估算）
            </h2>
            <span v-if="traffic?.available" class="sys-badge" :class="`tone-${trafficTone}`">
              {{ formatPercent(traffic?.usedPercent) }}
            </span>
            <span v-else class="sys-badge tone-muted">暂不可用</span>
          </div>

          <template v-if="traffic?.available">
            <div
              class="sys-meter"
              role="progressbar"
              aria-label="流量使用率"
              aria-valuemin="0"
              aria-valuemax="100"
              :aria-valuenow="Math.round(clampPercent(traffic?.usedPercent))"
            >
              <span
                class="sys-meter__fill"
                :class="`tone-${trafficTone}`"
                :style="{ width: `${clampPercent(traffic?.usedPercent)}%` }"
              ></span>
            </div>
            <p class="sys-meter__caption">
              <span>已用 {{ formatPercent(traffic?.usedPercent) }}</span>
              <span class="sys-mono">
                {{ formatFileSize(traffic?.usedBytes) }} / {{ formatFileSize(traffic?.quotaBytes) }}
              </span>
            </p>
            <dl class="sys-kv sys-kv--triple">
              <div>
                <dt>已用流量</dt>
                <dd>{{ formatFileSize(traffic?.usedBytes) }}</dd>
              </div>
              <div>
                <dt>剩余流量</dt>
                <dd>{{ formatFileSize(traffic?.remainingBytes) }}</dd>
              </div>
              <div>
                <dt>周期配额</dt>
                <dd>{{ formatFileSize(traffic?.quotaBytes) }}</dd>
              </div>
              <div class="sys-kv__span">
                <dt>统计周期</dt>
                <dd class="sys-mono">
                  {{ formatSystemTime(traffic?.cycleStart) }} → {{ formatSystemTime(traffic?.cycleEnd) }}
                </dd>
              </div>
              <div>
                <dt>统计时间</dt>
                <dd class="sys-mono">{{ formatSystemTime(traffic?.measuredAt) }}</dd>
              </div>
              <div>
                <dt>数据来源</dt>
                <dd class="sys-mono">{{ traffic?.source || '—' }}</dd>
              </div>
            </dl>
            <p class="sys-traffic-note">
              <span class="sys-traffic-note__label">近似说明</span>
              {{ traffic?.note || '本地网卡计数统计，仅供参考；实际用量以云服务商控制台为准。' }}
            </p>
          </template>

          <div v-else class="sys-traffic-off" role="status">
            <span class="sys-traffic-off__icon" aria-hidden="true">
              <el-icon><TrendCharts /></el-icon>
            </span>
            <p class="sys-traffic-off__title">流量统计暂不可用</p>
            <p class="sys-traffic-off__desc">
              尚未读取到本地流量计量数据（计量文件可能尚未生成或尚未到首个统计周期）。内存、磁盘等其它指标不受影响；实际流量请以云服务商控制台为准。
            </p>
            <p class="sys-traffic-off__hint">
              告警阈值：警告 ≥ {{ thresholds?.trafficWarnPercent ?? '—' }}% · 严重 ≥
              {{ thresholds?.trafficCriticalPercent ?? '—' }}%
            </p>
          </div>
        </article>
      </section>

      <!-- 阈值 + 告警 -->
      <section class="sys-grid sys-grid--bottom" aria-label="告警阈值与资源告警">
        <article class="sys-card sys-card--thresholds">
          <div class="sys-card__head">
            <h2 class="sys-card__title">
              <span class="sys-card__icon"><el-icon><Timer /></el-icon></span>
              告警阈值
            </h2>
            <span class="sys-card__en">THRESHOLDS</span>
          </div>
          <dl class="sys-thresholds">
            <div
              v-for="item in thresholdItems"
              :key="item.key"
              class="sys-threshold"
              :class="`is-${item.tone}`"
            >
              <dt>
                <span class="sys-threshold__dot" aria-hidden="true"></span>
                {{ item.label }}
              </dt>
              <dd>{{ item.value ?? '—' }}<span>%</span></dd>
            </div>
          </dl>
          <p class="sys-thresholds__note">
            存储与流量使用率达到「警告」阈值时产生 WARNING 告警，达到「严重」阈值时升级为
            CRITICAL 告警；告警还会按冷却时间发送邮件通知管理员。
          </p>
        </article>

        <article id="system-alerts" class="sys-card sys-card--alerts">
          <div class="sys-card__head">
            <h2 class="sys-card__title">
              <span class="sys-card__icon"><el-icon><Bell /></el-icon></span>
              资源告警
            </h2>
            <span class="sys-badge" :class="alerts.length ? 'tone-warning' : 'tone-ok'">
              {{ alerts.length ? `${alerts.length} 条` : '无告警' }}
            </span>
          </div>

          <ul v-if="alerts.length" class="sys-alerts">
            <li
              v-for="alert in alerts"
              :key="`${alert.key}-${alert.level}`"
              class="sys-alert"
              :class="alertLevelClass(alert.level)"
              :data-alert-key="alert.key"
              :data-alert-level="alert.level"
            >
              <span class="sys-alert__icon" aria-hidden="true">
                <el-icon><WarningFilled /></el-icon>
              </span>
              <div class="sys-alert__body">
                <p class="sys-alert__headline">
                  <span class="sys-alert__level">{{ alertLevelLabel(alert.level) }}</span>
                  <strong class="sys-alert__title">{{ alert.title }}</strong>
                </p>
                <p class="sys-alert__message">{{ alert.message }}</p>
                <p v-if="alertMeta(alert)" class="sys-alert__meta">{{ alertMeta(alert) }}</p>
              </div>
            </li>
          </ul>

          <div v-else class="sys-alert-empty">
            <span class="sys-alert-empty__icon" aria-hidden="true">
              <el-icon><CircleCheck /></el-icon>
            </span>
            <p class="sys-alert-empty__title">当前资源状态良好</p>
            <p class="sys-alert-empty__desc">
              存储与流量使用率均低于告警阈值，暂无告警。达到阈值后会自动出现在这里，并显示在管理台顶部告警条。
            </p>
          </div>
        </article>
      </section>

      <p class="sys-footnote">
        <span>数据生成于 {{ formatSystemTime(generatedAt) }}</span>
        <span aria-hidden="true">·</span>
        <span>最近一次刷新 {{ lastSuccessClock }}</span>
        <span aria-hidden="true">·</span>
        <span>{{ autoRefreshLabel }}</span>
        <span aria-hidden="true">·</span>
        <span>流量为本地网卡计数估算，仅供参考，实际以云服务商控制台为准。</span>
      </p>
    </template>
  </div>
</template>

<style scoped>
.sys-head-actions {
  align-items: center;
}

.sys-auto {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 32px;
  padding: 0 10px;
  border-radius: 999px;
  border: 1px dashed var(--adm-border);
  color: var(--adm-muted);
  font-size: 10.5px;
  letter-spacing: 0.02em;
  white-space: nowrap;
}

.sys-auto__dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--adm-green);
  box-shadow: 0 0 0 3px rgba(147, 185, 142, 0.12);
  animation: sys-pulse 2.4s ease-in-out infinite;
}

.is-spinning {
  animation: admin-spin 0.8s linear infinite;
}

/* ---------------- 刷新失败（保留旧数据） ---------------- */

.sys-refresh-error {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 9px;
  padding: 10px 12px;
  border-radius: 12px;
  border: 1px solid rgba(227, 146, 132, 0.32);
  background: rgba(227, 146, 132, 0.08);
  color: #f0c2b9;
  font-size: 11.5px;
  line-height: 1.7;
}

.sys-refresh-error > .el-icon {
  flex: none;
  color: var(--adm-danger);
  font-size: 14px;
}

.sys-refresh-error__text {
  flex: 1;
  min-width: 180px;
  overflow-wrap: anywhere;
}

.sys-inline-retry {
  flex: none;
  height: 28px;
  padding: 0 10px;
  border-radius: 8px;
  border: 1px solid rgba(227, 146, 132, 0.36);
  background: rgba(227, 146, 132, 0.1);
  color: #f6d3cc;
  font-size: 11px;
  font-weight: 600;
}

.sys-inline-retry:hover:not(:disabled) {
  background: rgba(227, 146, 132, 0.18);
}

.sys-inline-retry:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

/* ---------------- 栅格与卡片 ---------------- */

.sys-grid {
  display: grid;
  gap: 14px;
  min-width: 0;
}

.sys-grid--top {
  grid-template-columns: minmax(230px, 0.72fr) minmax(0, 2.28fr);
}

.sys-grid--resources {
  grid-template-columns: repeat(3, minmax(0, 1fr));
}

.sys-grid--bottom {
  grid-template-columns: minmax(0, 0.92fr) minmax(0, 1.58fr);
}

.sys-card {
  position: relative;
  display: flex;
  flex-direction: column;
  min-width: 0;
  padding: 16px 18px 18px;
  border-radius: 22px;
  border: 1px solid var(--adm-border);
  background:
    radial-gradient(360px 200px at 100% 0%, rgba(216, 173, 106, 0.06), transparent 70%),
    linear-gradient(170deg, rgba(35, 29, 24, 0.94) 0%, rgba(21, 17, 14, 0.96) 100%);
  box-shadow: var(--adm-shadow-soft);
  overflow: hidden;
}

.sys-card--count {
  border-color: rgba(216, 173, 106, 0.28);
  background:
    radial-gradient(340px 240px at 88% 0%, rgba(216, 173, 106, 0.22), transparent 72%),
    linear-gradient(160deg, rgba(44, 35, 25, 0.96) 0%, rgba(23, 19, 15, 0.97) 100%);
}

.sys-card--alerts {
  padding-bottom: 16px;
}

.sys-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 6px 10px;
  margin-bottom: 12px;
}

.sys-card__title {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-family: var(--font-display);
  font-size: 15.5px;
  font-weight: 700;
  letter-spacing: 0.015em;
  color: var(--adm-text);
  line-height: 1.35;
}

.sys-card__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 27px;
  height: 27px;
  border-radius: 9px;
  border: 1px solid rgba(216, 173, 106, 0.26);
  background: rgba(216, 173, 106, 0.09);
  color: var(--adm-gold);
  font-size: 14px;
}

.sys-card__en {
  font-family: var(--font-mono);
  font-size: 8.5px;
  font-weight: 600;
  letter-spacing: 0.16em;
  color: var(--adm-muted-light);
}

.sys-badge {
  display: inline-flex;
  align-items: center;
  height: 24px;
  padding: 0 9px;
  border-radius: 999px;
  border: 1px solid var(--adm-border);
  background: rgba(255, 255, 255, 0.035);
  color: var(--adm-text-soft);
  font-family: var(--font-mono);
  font-size: 10.5px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.sys-badge.tone-ok {
  border-color: rgba(147, 185, 142, 0.28);
  background: var(--adm-green-wash);
  color: #b8d4b2;
}

.sys-badge.tone-warn,
.sys-badge.tone-warning {
  border-color: rgba(216, 173, 106, 0.36);
  background: var(--adm-gold-wash);
  color: var(--adm-gold-strong);
}

.sys-badge.tone-critical {
  border-color: rgba(227, 146, 132, 0.38);
  background: var(--adm-rose-wash);
  color: #efb2a6;
}

.sys-badge.tone-muted {
  color: var(--adm-muted);
}

/* ---------------- 服务器数量 ---------------- */

.sys-count {
  display: flex;
  align-items: baseline;
  gap: 6px;
  margin-top: 2px;
}

.sys-count__num {
  font-family: var(--font-display);
  font-size: 56px;
  font-weight: 700;
  line-height: 1;
  letter-spacing: -0.01em;
  color: var(--adm-gold-soft);
  text-shadow: 0 12px 32px rgba(216, 173, 106, 0.22);
  font-variant-numeric: tabular-nums;
}

.sys-count__unit {
  font-size: 14px;
  font-weight: 600;
  color: var(--adm-gold);
}

.sys-count__note {
  margin-top: 9px;
  font-size: 11px;
  line-height: 1.75;
  color: var(--adm-muted);
}

.sys-mini {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin: auto 0 0;
  padding-top: 12px;
  border-top: 1px dashed var(--adm-border);
}

.sys-mini > div {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
}

.sys-mini dt {
  font-size: 10px;
  color: var(--adm-muted);
  white-space: nowrap;
}

.sys-mini dd {
  margin: 0;
  font-size: 10.5px;
  color: var(--adm-text-soft);
  text-align: right;
  overflow-wrap: anywhere;
}

.sys-mono {
  font-family: var(--font-mono);
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.005em;
}

/* ---------------- 键值列表 ---------------- */

.sys-kv {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 16px;
  margin: 0;
  min-width: 0;
}

.sys-kv--server {
  grid-template-columns: repeat(3, minmax(0, 1fr));
}

.sys-kv--triple {
  grid-template-columns: repeat(3, minmax(0, 1fr));
}

.sys-kv > div {
  min-width: 0;
}

.sys-kv__wide {
  grid-column: span 2;
}

.sys-kv__span {
  grid-column: span 2;
}

.sys-kv dt {
  font-size: 9.5px;
  line-height: 1.5;
  letter-spacing: 0.04em;
  color: var(--adm-muted);
}

.sys-kv dd {
  margin: 3px 0 0;
  font-size: 12px;
  font-weight: 500;
  line-height: 1.55;
  color: var(--adm-text);
  overflow-wrap: anywhere;
}

.sys-kv dd.sys-mono {
  font-size: 10.5px;
  font-weight: 500;
}

/* ---------------- 进度条 ---------------- */

.sys-meter {
  position: relative;
  width: 100%;
  height: 9px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.055);
  border: 1px solid rgba(255, 255, 255, 0.045);
  overflow: hidden;
}

.sys-meter__fill {
  display: block;
  height: 100%;
  min-width: 3px;
  border-radius: inherit;
  transition: width 0.5s var(--ease-out);
}

.sys-meter__fill.tone-ok {
  background: linear-gradient(90deg, rgba(147, 185, 142, 0.55), var(--adm-green));
}

.sys-meter__fill.tone-warn {
  background: linear-gradient(90deg, rgba(216, 173, 106, 0.6), var(--adm-gold));
}

.sys-meter__fill.tone-critical {
  background: linear-gradient(90deg, rgba(221, 151, 139, 0.6), var(--adm-danger));
}

.sys-meter__caption {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 4px 10px;
  margin-top: 7px;
  font-size: 10.5px;
  color: var(--adm-muted);
}

.sys-meter__caption .sys-mono {
  font-size: 10px;
  color: var(--adm-text-soft);
}

.sys-card--memory .sys-kv,
.sys-card--storage .sys-kv,
.sys-card--traffic .sys-kv {
  margin-top: 13px;
  padding-top: 12px;
  border-top: 1px dashed var(--adm-border);
}

.sys-card--storage.is-warn,
.sys-card--traffic.is-warn {
  border-color: rgba(216, 173, 106, 0.32);
}

.sys-card--storage.is-critical,
.sys-card--traffic.is-critical {
  border-color: rgba(227, 146, 132, 0.42);
  box-shadow:
    0 0 0 1px rgba(227, 146, 132, 0.08),
    var(--adm-shadow-soft);
}

.sys-subblock {
  margin-top: 13px;
  padding-top: 12px;
  border-top: 1px dashed var(--adm-border);
}

.sys-subblock__title {
  font-size: 9.5px;
  font-weight: 600;
  letter-spacing: 0.08em;
  color: var(--adm-muted);
  margin-bottom: 7px;
}

.sys-threshold-hint {
  margin-top: 12px;
  font-size: 10px;
  line-height: 1.65;
  color: var(--adm-muted-light);
}

/* ---------------- 流量降级 ---------------- */

.sys-traffic-off {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 5px;
  flex: 1;
  padding: 6px 2px 2px;
}

.sys-traffic-off__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 38px;
  height: 38px;
  margin-bottom: 2px;
  border-radius: 12px;
  border: 1px dashed var(--adm-border-strong);
  background: rgba(216, 173, 106, 0.05);
  color: var(--adm-muted);
  font-size: 19px;
}

.sys-traffic-off__title {
  font-family: var(--font-display);
  font-size: 14px;
  font-weight: 700;
  color: var(--adm-text-soft);
}

.sys-traffic-off__desc {
  font-size: 10.5px;
  line-height: 1.8;
  color: var(--adm-muted);
  overflow-wrap: anywhere;
}

.sys-traffic-off__hint {
  margin-top: 2px;
  font-size: 10px;
  line-height: 1.65;
  color: var(--adm-muted-light);
}

.sys-traffic-note {
  margin-top: 12px;
  padding: 8px 10px;
  border-radius: 10px;
  border: 1px dashed var(--adm-border);
  background: rgba(216, 173, 106, 0.035);
  font-size: 10px;
  line-height: 1.75;
  color: var(--adm-muted);
  overflow-wrap: anywhere;
}

.sys-traffic-note__label {
  display: inline-block;
  margin-right: 5px;
  padding: 0 5px;
  border-radius: 5px;
  background: rgba(216, 173, 106, 0.1);
  color: var(--adm-gold);
  font-size: 9px;
  font-weight: 600;
  letter-spacing: 0.04em;
}

/* ---------------- 阈值 ---------------- */

.sys-thresholds {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 9px;
  margin: 0;
}

.sys-threshold {
  min-width: 0;
  padding: 10px 11px;
  border-radius: 13px;
  border: 1px solid var(--adm-border);
  background: rgba(12, 10, 8, 0.32);
}

.sys-threshold dt {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 10px;
  line-height: 1.5;
  color: var(--adm-muted);
}

.sys-threshold__dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--adm-gold);
  flex: none;
}

.sys-threshold.is-critical .sys-threshold__dot {
  background: var(--adm-danger);
}

.sys-threshold dd {
  margin: 4px 0 0;
  font-family: var(--font-display);
  font-size: 24px;
  font-weight: 700;
  line-height: 1.15;
  color: var(--adm-gold-soft);
  font-variant-numeric: tabular-nums;
}

.sys-threshold.is-critical dd {
  color: #f0b6ab;
}

.sys-threshold dd span {
  margin-left: 2px;
  font-family: var(--font-sans);
  font-size: 11px;
  font-weight: 600;
  color: var(--adm-muted);
}

.sys-thresholds__note {
  margin-top: 11px;
  font-size: 10px;
  line-height: 1.75;
  color: var(--adm-muted-light);
}

/* ---------------- 告警列表 / 空态 ---------------- */

.sys-alerts {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.sys-alert {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 11px 12px;
  border-radius: 14px;
  border: 1px solid rgba(216, 173, 106, 0.3);
  background:
    linear-gradient(120deg, rgba(54, 40, 24, 0.62) 0%, rgba(26, 21, 16, 0.5) 100%);
  min-width: 0;
}

.sys-alert.is-critical {
  border-color: rgba(227, 146, 132, 0.42);
  background:
    linear-gradient(120deg, rgba(64, 34, 27, 0.66) 0%, rgba(28, 21, 17, 0.55) 100%);
}

.sys-alert__icon {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border-radius: 9px;
  background: var(--adm-gold-wash);
  border: 1px solid rgba(216, 173, 106, 0.3);
  color: var(--adm-gold-strong);
  font-size: 14px;
}

.sys-alert.is-critical .sys-alert__icon {
  background: rgba(227, 146, 132, 0.12);
  border-color: rgba(227, 146, 132, 0.36);
  color: #f0b6ab;
}

.sys-alert__body {
  flex: 1;
  min-width: 0;
}

.sys-alert__headline {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px 7px;
  margin: 0;
}

.sys-alert__level {
  flex: none;
  padding: 1px 6px;
  border-radius: 6px;
  background: var(--adm-gold-wash);
  border: 1px solid rgba(216, 173, 106, 0.3);
  color: var(--adm-gold-strong);
  font-size: 9px;
  font-weight: 700;
  letter-spacing: 0.04em;
}

.sys-alert.is-critical .sys-alert__level {
  background: rgba(227, 146, 132, 0.13);
  border-color: rgba(227, 146, 132, 0.36);
  color: #f2b9ae;
}

.sys-alert__title {
  font-size: 12.5px;
  font-weight: 700;
  line-height: 1.55;
  color: var(--adm-text);
  overflow-wrap: anywhere;
}

.sys-alert__message {
  margin: 4px 0 0;
  font-size: 11px;
  line-height: 1.75;
  color: var(--adm-text-soft);
  overflow-wrap: anywhere;
}

.sys-alert__meta {
  margin: 5px 0 0;
  font-family: var(--font-mono);
  font-size: 9.5px;
  line-height: 1.6;
  color: var(--adm-muted);
  overflow-wrap: anywhere;
}

.sys-alert-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
  flex: 1;
  min-height: 176px;
  padding: 14px 12px 12px;
  text-align: center;
  border-radius: 16px;
  border: 1px dashed rgba(147, 185, 142, 0.24);
  background: radial-gradient(300px 140px at 50% 0%, rgba(122, 164, 118, 0.08), transparent 74%);
}

.sys-alert-empty__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 42px;
  height: 42px;
  margin-bottom: 5px;
  border-radius: 50%;
  border: 1px solid rgba(147, 185, 142, 0.32);
  background: var(--adm-green-wash);
  color: var(--adm-green);
  font-size: 21px;
}

.sys-alert-empty__title {
  font-family: var(--font-display);
  font-size: 15.5px;
  font-weight: 700;
  color: var(--adm-text);
}

.sys-alert-empty__desc {
  max-width: 360px;
  font-size: 10.5px;
  line-height: 1.8;
  color: var(--adm-muted);
}

.sys-footnote {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 8px;
  font-size: 9.5px;
  line-height: 1.7;
  color: var(--adm-muted-light);
  letter-spacing: 0.015em;
}

/* ---------------- 骨架 ---------------- */

.sys-skeleton {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px;
}

.sys-skeleton__card {
  display: flex;
  flex-direction: column;
  gap: 11px;
  min-height: 190px;
  padding: 18px;
  border-radius: 22px;
  border: 1px solid var(--adm-border);
  background: rgba(25, 21, 17, 0.7);
}

.sys-skeleton__card--tall {
  min-height: 250px;
}

.sys-skeleton__card--tall:first-child {
  grid-column: span 1;
}

.sys-skeleton__card--tall:nth-child(2) {
  grid-column: span 2;
}

.sys-skeleton__card--wide {
  grid-column: span 3;
  min-height: 150px;
}

.sys-skeleton__hero {
  height: 62px;
  width: 58%;
}

.sys-skeleton__meter {
  height: 12px;
  width: 100%;
}

.sys-skeleton__rows {
  display: flex;
  flex-direction: column;
  gap: 13px;
}

.sys-skeleton__row {
  display: flex;
  justify-content: space-between;
  gap: 20px;
}

.sys-skeleton__row .admin-sk {
  height: 11px;
}

@keyframes sys-pulse {
  0%,
  100% {
    opacity: 0.55;
    transform: scale(0.92);
  }
  50% {
    opacity: 1;
    transform: scale(1.08);
  }
}

/* ---------------- 响应式 ---------------- */

@media (max-width: 1180px) {
  .sys-kv--server {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .sys-grid--resources {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .sys-card--traffic {
    grid-column: span 2;
  }
}

@media (max-width: 900px) {
  .sys-grid--top,
  .sys-grid--bottom {
    grid-template-columns: minmax(0, 1fr);
  }

  .sys-skeleton {
    grid-template-columns: minmax(0, 1fr);
  }

  .sys-skeleton__card--tall,
  .sys-skeleton__card--tall:nth-child(2),
  .sys-skeleton__card--wide {
    grid-column: span 1;
  }
}

@media (max-width: 760px) {
  .sys-head-actions {
    width: 100%;
    justify-content: space-between;
  }

  .sys-grid {
    gap: 11px;
  }

  .sys-grid--resources {
    grid-template-columns: minmax(0, 1fr);
  }

  .sys-card--traffic {
    grid-column: span 1;
  }

  .sys-card {
    padding: 14px 14px 16px;
    border-radius: 18px;
  }

  .sys-kv--server,
  .sys-kv {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .sys-kv--triple {
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 9px 10px;
  }

  .sys-count__num {
    font-size: 46px;
  }

  .sys-thresholds {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .sys-footnote {
    font-size: 9px;
  }
}

@media (max-width: 420px) {
  .sys-kv--server {
    grid-template-columns: minmax(0, 1fr);
  }

  .sys-kv__wide {
    grid-column: span 1;
  }

  .sys-kv--triple {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .sys-auto {
    padding: 0 8px;
    font-size: 9.5px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .sys-auto__dot,
  .is-spinning {
    animation: none;
  }

  .sys-meter__fill {
    transition: none;
  }
}
</style>
