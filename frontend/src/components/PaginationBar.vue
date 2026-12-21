<script setup lang="ts">
import { computed } from 'vue'
import { ArrowLeft, ArrowRight } from '@element-plus/icons-vue'

const props = withDefaults(
  defineProps<{
    page: number
    totalPages: number
    disabled?: boolean
  }>(),
  { disabled: false },
)

const emit = defineEmits<{
  (event: 'change', page: number): void
}>()

const safeTotal = computed(() => Math.max(1, Math.floor(props.totalPages || 1)))
const safePage = computed(() => Math.min(Math.max(1, props.page || 1), safeTotal.value))

/** 页码：总页数少时全展示；多时保留首尾与当前页附近，中间用省略号 */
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
  <nav v-if="safeTotal > 1" class="pagination" aria-label="素材分页">
    <button
      type="button"
      class="pagination__arrow"
      :disabled="!canPrev"
      aria-label="上一页"
      @click="go(safePage - 1)"
    >
      <el-icon><ArrowLeft /></el-icon>
      <span class="pagination__arrow-text">上一页</span>
    </button>

    <div class="pagination__pages">
      <template v-for="(item, index) in pageItems" :key="item === 'gap' ? `gap-${index}` : item">
        <span v-if="item === 'gap'" class="pagination__gap" aria-hidden="true">···</span>
        <button
          v-else
          type="button"
          class="pagination__page"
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

    <p class="pagination__compact" aria-live="polite">
      第 <strong>{{ safePage }}</strong> / {{ safeTotal }} 页
    </p>

    <button
      type="button"
      class="pagination__arrow"
      :disabled="!canNext"
      aria-label="下一页"
      @click="go(safePage + 1)"
    >
      <span class="pagination__arrow-text">下一页</span>
      <el-icon><ArrowRight /></el-icon>
    </button>
  </nav>
</template>

<style scoped>
.pagination {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  margin-top: 40px;
}

.pagination__pages {
  display: flex;
  align-items: center;
  gap: 3px;
  padding: 5px;
  border-radius: 999px;
  background: rgba(255, 253, 249, 0.68);
  border: 1px solid var(--line);
  box-shadow: var(--shadow-sm);
  backdrop-filter: blur(12px);
}

.pagination__page {
  width: 36px;
  height: 36px;
  border-radius: 50%;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 13px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: var(--ink-soft);
  transition:
    background-color 0.2s ease,
    color 0.2s ease,
    transform 0.2s var(--ease-out);
}

.pagination__page:hover:not(:disabled):not(.is-active) {
  background: var(--accent-wash);
  color: var(--accent-strong);
}

.pagination__page.is-active {
  background: var(--ink);
  color: #fff9f0;
  box-shadow: 0 8px 16px -10px rgba(45, 37, 31, 0.7);
}

.pagination__page:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.pagination__gap {
  width: 24px;
  text-align: center;
  color: var(--muted-light);
  font-size: 12px;
  letter-spacing: 0.08em;
  user-select: none;
}

.pagination__arrow {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 42px;
  padding: 0 14px;
  border-radius: 999px;
  border: 1px solid var(--line);
  background: rgba(255, 253, 249, 0.68);
  color: var(--ink-soft);
  font-size: 13px;
  font-weight: 600;
  backdrop-filter: blur(10px);
  transition:
    background-color 0.2s ease,
    border-color 0.2s ease,
    color 0.2s ease,
    transform 0.2s var(--ease-out);
}

.pagination__arrow:hover:not(:disabled) {
  background: #fffdf9;
  border-color: rgba(198, 95, 62, 0.42);
  color: var(--accent-strong);
  transform: translateY(-1px);
}

.pagination__arrow:disabled {
  opacity: 0.42;
  cursor: not-allowed;
}

.pagination__arrow .el-icon {
  font-size: 13px;
}

.pagination__compact {
  display: none;
  color: var(--muted);
  font-size: 13px;
  font-variant-numeric: tabular-nums;
  padding: 0 4px;
}

.pagination__compact strong {
  color: var(--ink);
  font-weight: 700;
}

@media (max-width: 620px) {
  .pagination {
    margin-top: 28px;
    gap: 6px;
  }

  .pagination__pages {
    display: none;
  }

  .pagination__compact {
    display: block;
  }

  .pagination__arrow {
    height: 40px;
    padding: 0 12px;
  }

  .pagination__arrow-text {
    display: none;
  }
}
</style>
