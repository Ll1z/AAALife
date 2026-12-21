<script setup lang="ts">
import { computed } from 'vue'
import { ArrowLeft, ArrowRight } from '@element-plus/icons-vue'

/** 管理台专用深墨 / 暖金分页条：桌面页码，手机「第 x / y 页」 */
const props = withDefaults(
  defineProps<{
    page: number
    totalPages: number
    total: number
    size?: number
    disabled?: boolean
  }>(),
  { size: 20, disabled: false },
)

const emit = defineEmits<{
  (event: 'change', page: number): void
}>()

const safeTotal = computed(() => Math.max(1, Math.floor(props.totalPages || 1)))
const safePage = computed(() => Math.min(Math.max(1, props.page || 1), safeTotal.value))
const hasPagination = computed(() => props.total > 0)

const pageItems = computed<Array<number | 'gap'>>(() => {
  const total = safeTotal.value
  const current = safePage.value
  if (total <= 7) return Array.from({ length: total }, (_, index) => index + 1)

  const wanted = new Set<number>([1, total, current - 1, current, current + 1])
  if (current <= 3) {
    wanted.add(2)
    wanted.add(3)
    wanted.add(4)
  }
  if (current >= total - 2) {
    wanted.add(total - 1)
    wanted.add(total - 2)
    wanted.add(total - 3)
  }

  const sorted = [...wanted].filter((n) => n >= 1 && n <= total).sort((a, b) => a - b)
  const result: Array<number | 'gap'> = []
  sorted.forEach((value, index) => {
    const previous = sorted[index - 1]
    if (previous !== undefined && value - previous > 1) result.push('gap')
    result.push(value)
  })
  return result
})

const canPrev = computed(() => safePage.value > 1 && !props.disabled)
const canNext = computed(() => safePage.value < safeTotal.value && !props.disabled)

function go(target: number): void {
  if (props.disabled) return
  const next = Math.min(Math.max(1, target), safeTotal.value)
  if (next === safePage.value) return
  emit('change', next)
}
</script>

<template>
  <nav v-if="hasPagination" class="admp" aria-label="列表分页">
    <p class="admp__summary">
      共 <strong>{{ total }}</strong> 条
      <span class="admp__summary-sep" aria-hidden="true">·</span>
      每页 {{ size }} 条
      <span class="admp__summary-sep" aria-hidden="true">·</span>
      第 <strong>{{ safePage }}</strong> / {{ safeTotal }} 页
    </p>

    <div class="admp__controls">
      <button
        type="button"
        class="admp__arrow"
        :disabled="!canPrev"
        aria-label="上一页"
        @click="go(safePage - 1)"
      >
        <el-icon><ArrowLeft /></el-icon>
        <span class="admp__arrow-text">上一页</span>
      </button>

      <div v-if="safeTotal > 1" class="admp__pages">
        <template v-for="(item, index) in pageItems" :key="item === 'gap' ? `gap-${index}` : item">
          <span v-if="item === 'gap'" class="admp__gap" aria-hidden="true">···</span>
          <button
            v-else
            type="button"
            class="admp__page"
            :class="{ 'is-active': item === safePage }"
            :aria-current="item === safePage ? 'page' : undefined"
            :aria-label="`第 ${item} 页`"
            :disabled="disabled"
            @click="go(item)"
          >
            {{ item }}
          </button>
        </template>
      </div>

      <span v-if="safeTotal > 1" class="admp__compact" aria-live="polite">
        第 <strong>{{ safePage }}</strong> / {{ safeTotal }} 页
      </span>

      <button
        type="button"
        class="admp__arrow"
        :disabled="!canNext"
        aria-label="下一页"
        @click="go(safePage + 1)"
      >
        <span class="admp__arrow-text">下一页</span>
        <el-icon><ArrowRight /></el-icon>
      </button>
    </div>
  </nav>
</template>

<style scoped>
.admp {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px 16px;
  margin-top: 18px;
}

.admp__summary {
  font-size: 11.5px;
  letter-spacing: 0.015em;
  color: var(--adm-muted);
  font-variant-numeric: tabular-nums;
}

.admp__summary strong {
  color: var(--adm-text);
  font-weight: 700;
}

.admp__summary-sep {
  margin: 0 4px;
  color: var(--adm-muted-light);
}

.admp__controls {
  display: flex;
  align-items: center;
  gap: 7px;
  margin-left: auto;
}

.admp__arrow {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 34px;
  padding: 0 11px;
  border-radius: 9px;
  border: 1px solid var(--adm-border-strong);
  background: rgba(255, 255, 255, 0.025);
  color: var(--adm-text-soft);
  font-size: 11.5px;
  font-weight: 600;
  transition:
    background-color 0.2s ease,
    border-color 0.2s ease,
    color 0.2s ease;
}

.admp__arrow:hover:not(:disabled) {
  background: var(--adm-gold-wash);
  border-color: rgba(216, 173, 106, 0.55);
  color: var(--adm-gold-soft);
}

.admp__arrow:disabled {
  opacity: 0.38;
  cursor: not-allowed;
}

.admp__arrow .el-icon {
  font-size: 11px;
}

.admp__pages {
  display: flex;
  align-items: center;
  gap: 2px;
  padding: 3px;
  border-radius: 11px;
  border: 1px solid var(--adm-border);
  background: rgba(11, 9, 7, 0.5);
}

.admp__page {
  min-width: 30px;
  height: 28px;
  padding: 0 6px;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--adm-text-soft);
  font-size: 11.5px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  transition:
    background-color 0.2s ease,
    color 0.2s ease;
}

.admp__page:hover:not(:disabled):not(.is-active) {
  background: rgba(216, 173, 106, 0.12);
  color: var(--adm-gold-soft);
}

.admp__page.is-active {
  background: linear-gradient(135deg, #f0d29c, #d3a763);
  color: #1c1611;
  box-shadow: 0 8px 18px -12px rgba(216, 173, 106, 0.8);
}

.admp__page:disabled {
  opacity: 0.45;
}

.admp__gap {
  width: 20px;
  text-align: center;
  font-size: 10px;
  color: var(--adm-muted-light);
  user-select: none;
}

.admp__compact {
  display: none;
  padding: 0 2px;
  font-size: 11.5px;
  color: var(--adm-muted);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.admp__compact strong {
  color: var(--adm-text);
}

@media (max-width: 760px) {
  .admp {
    margin-top: 14px;
    gap: 8px;
  }

  .admp__summary {
    flex-basis: 100%;
    font-size: 11px;
  }

  .admp__controls {
    width: 100%;
    justify-content: space-between;
    margin-left: 0;
  }

  .admp__pages {
    display: none;
  }

  .admp__compact {
    display: inline-block;
  }

  .admp__arrow {
    height: 36px;
    padding: 0 12px;
  }
}

@media (max-width: 380px) {
  .admp__arrow-text {
    display: none;
  }

  .admp__arrow {
    width: 36px;
    padding: 0;
    justify-content: center;
  }
}
</style>
