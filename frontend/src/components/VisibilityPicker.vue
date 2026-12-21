<script setup lang="ts">
import { nextTick, ref } from 'vue'
import type { ComponentPublicInstance } from 'vue'
import { Check } from '@element-plus/icons-vue'
import type { Visibility } from '@/types/api'
import { VISIBILITY_OPTIONS } from '@/utils/media'
import VisibilityIcon from './VisibilityIcon.vue'

const props = withDefaults(
  defineProps<{
    /** 空字符串表示尚未选择（上传时必须逐条选择） */
    modelValue: Visibility | ''
    disabled?: boolean
    /** 紧凑模式：用于上传列表，三栏只显示图标 + 标签 */
    compact?: boolean
    ariaLabel?: string
  }>(),
  { disabled: false, compact: false, ariaLabel: '选择可见范围' },
)

const emit = defineEmits<{
  (event: 'update:modelValue', value: Visibility): void
}>()

const optionRefs = ref<Array<HTMLButtonElement | null>>([])

function setOptionRef(el: Element | ComponentPublicInstance | null, index: number): void {
  optionRefs.value[index] = el instanceof HTMLButtonElement ? el : null
}

function select(value: Visibility): void {
  if (props.disabled) return
  if (props.modelValue !== value) emit('update:modelValue', value)
}

function onKeydown(event: KeyboardEvent, index: number): void {
  if (props.disabled) return
  const total = VISIBILITY_OPTIONS.length
  let nextIndex = -1
  if (event.key === 'ArrowRight' || event.key === 'ArrowDown') nextIndex = (index + 1) % total
  else if (event.key === 'ArrowLeft' || event.key === 'ArrowUp') nextIndex = (index - 1 + total) % total
  if (nextIndex < 0) return
  event.preventDefault()
  const next = VISIBILITY_OPTIONS[nextIndex]
  if (!next) return
  select(next.value)
  void nextTick(() => optionRefs.value[nextIndex]?.focus())
}

function tabIndexFor(value: Visibility, index: number): number {
  if (props.modelValue === value) return 0
  if (!props.modelValue && index === 0) return 0
  return -1
}
</script>

<template>
  <div
    class="visibility-picker"
    :class="{ 'is-compact': compact, 'is-disabled': disabled }"
    role="radiogroup"
    :aria-label="ariaLabel"
  >
    <button
      v-for="(option, index) in VISIBILITY_OPTIONS"
      :key="option.value"
      :ref="(el) => setOptionRef(el, index)"
      type="button"
      role="radio"
      :aria-checked="modelValue === option.value"
      :tabindex="tabIndexFor(option.value, index)"
      :disabled="disabled"
      class="visibility-option"
      :class="[`tone-${option.tone}`, { 'is-selected': modelValue === option.value }]"
      @click="select(option.value)"
      @keydown="onKeydown($event, index)"
    >
      <span class="visibility-option__icon">
        <VisibilityIcon :type="option.value" :size="compact ? 15 : 17" />
      </span>
      <span class="visibility-option__text">
        <span class="visibility-option__label">{{ option.label }}</span>
        <span v-if="!compact" class="visibility-option__hint">{{ option.hint }}</span>
      </span>
      <span
        v-if="!compact && modelValue === option.value"
        class="visibility-option__check"
        aria-hidden="true"
      >
        <el-icon :size="10"><Check /></el-icon>
      </span>
    </button>
  </div>
</template>

<style scoped>
.visibility-picker {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 9px;
  width: 100%;
}

.visibility-option {
  --tone: var(--sage);
  --tone-wash: var(--sage-wash);
  --tone-line: rgba(124, 144, 114, 0.5);
  position: relative;
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  padding: 11px 10px;
  border-radius: 14px;
  border: 1px solid var(--line);
  background: rgba(255, 253, 249, 0.66);
  color: var(--ink-soft);
  text-align: left;
  transition:
    border-color 0.2s ease,
    background-color 0.2s ease,
    box-shadow 0.2s ease,
    transform 0.2s var(--ease-out);
}

.visibility-option.tone-public {
  --tone: #5f7e5c;
  --tone-wash: var(--sage-wash);
  --tone-line: rgba(95, 126, 92, 0.55);
}

.visibility-option.tone-friends {
  --tone: #a47631;
  --tone-wash: var(--gold-wash);
  --tone-line: rgba(189, 146, 80, 0.62);
}

.visibility-option.tone-private {
  --tone: #775b6b;
  --tone-wash: var(--plum-wash);
  --tone-line: rgba(127, 102, 118, 0.55);
}

.visibility-option:hover:not(:disabled) {
  border-color: var(--tone-line);
  background: rgba(255, 253, 249, 0.95);
  transform: translateY(-1px);
}

.visibility-option:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

.visibility-option.is-selected {
  border-color: var(--tone-line);
  background: var(--tone-wash);
  color: var(--tone);
  box-shadow:
    inset 0 0 0 1px var(--tone-line),
    0 10px 18px -16px rgba(60, 44, 30, 0.55);
}

.visibility-option__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: none;
  color: var(--tone);
}

.visibility-option__text {
  display: flex;
  flex-direction: column;
  min-width: 0;
  gap: 1px;
}

.visibility-option__label {
  font-size: 13.5px;
  font-weight: 600;
  line-height: 1.35;
  white-space: nowrap;
}

.visibility-option__hint {
  font-size: 10.5px;
  line-height: 1.35;
  color: var(--muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.visibility-option.is-selected .visibility-option__hint {
  color: var(--tone);
  opacity: 0.8;
}

.visibility-option__check {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 16px;
  height: 16px;
  flex: none;
  border-radius: 50%;
  background: var(--tone);
  color: #fffaf3;
}

/* 紧凑模式（上传列表）：三栏，仅图标 + 标签 */
.visibility-picker.is-compact {
  gap: 6px;
}

.is-compact .visibility-option {
  justify-content: center;
  gap: 5px;
  padding: 8px 6px;
  border-radius: 11px;
}

.is-compact .visibility-option__text {
  flex-direction: row;
  align-items: center;
}

.is-compact .visibility-option__label {
  font-size: 12.5px;
}

.is-compact .visibility-option__icon {
  transform: scale(0.94);
}

.visibility-picker.is-disabled {
  opacity: 0.62;
}

.visibility-option:disabled {
  cursor: not-allowed;
}

@media (max-width: 560px) {
  .visibility-picker:not(.is-compact) {
    gap: 6px;
  }

  .visibility-picker:not(.is-compact) .visibility-option {
    padding: 9px 7px;
    gap: 5px;
    border-radius: 12px;
  }

  .visibility-picker:not(.is-compact) .visibility-option__hint {
    display: none;
  }

  .visibility-picker:not(.is-compact) .visibility-option__check {
    display: none;
  }

  .visibility-picker:not(.is-compact) .visibility-option__label {
    font-size: 12.5px;
  }
}
</style>
