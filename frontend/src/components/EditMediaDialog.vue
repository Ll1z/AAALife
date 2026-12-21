<script setup lang="ts">
import { nextTick, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { WarningFilled } from '@element-plus/icons-vue'
import type { MediaVO, Visibility } from '@/types/api'
import { updateMedia } from '@/api/media'
import { toApiError } from '@/api/http'
import { applyServerFieldErrors, clearFieldErrors } from '@/utils/forms'
import { isVisibility } from '@/utils/media'
import {
  validateMediaDescription,
  validateMediaTitle,
} from '@/utils/validators'
import VisibilityPicker from './VisibilityPicker.vue'

const props = defineProps<{
  modelValue: boolean
  media: MediaVO | null
}>()

const emit = defineEmits<{
  (event: 'update:modelValue', value: boolean): void
  (event: 'saved', media: MediaVO): void
}>()

const formRef = ref<FormInstance>()
const form = reactive<{ title: string; description: string; visibility: Visibility | '' }>({
  title: '',
  description: '',
  visibility: '',
})
const serverErrors = reactive<Record<string, string>>({})
const formError = ref('')
const saving = ref(false)

function fieldValidator(check: (value: string) => string) {
  return (_rule: unknown, value: unknown, callback: (error?: Error) => void): void => {
    const message = check(String(value ?? ''))
    if (message) callback(new Error(message))
    else callback()
  }
}

const rules: FormRules = {
  title: [
    {
      required: true,
      validator: fieldValidator(validateMediaTitle),
      trigger: ['blur', 'change'],
    },
  ],
  description: [
    { validator: fieldValidator(validateMediaDescription), trigger: ['blur', 'change'] },
  ],
  visibility: [
    {
      validator: (_rule: unknown, value: unknown, callback: (error?: Error) => void) => {
        if (!isVisibility(value)) callback(new Error('请选择可见范围'))
        else callback()
      },
      trigger: 'change',
    },
  ],
}

function syncFromMedia(): void {
  const media = props.media
  if (!media) return
  form.title = media.title
  form.description = media.description || ''
  form.visibility = media.visibility
  clearFieldErrors(serverErrors)
  formError.value = ''
  void nextTick(() => {
    formRef.value?.clearValidate()
  })
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) syncFromMedia()
  },
)

watch(
  () => props.media?.id,
  () => {
    if (props.modelValue) syncFromMedia()
  },
)

function clearServerError(field: string): void {
  if (field in serverErrors) delete serverErrors[field]
  if (formError.value) formError.value = ''
}

function onVisibilityChange(value: Visibility): void {
  form.visibility = value
  clearServerError('visibility')
  if (formRef.value) {
    const result = formRef.value.validateField('visibility')
    if (result) void result.catch(() => undefined)
  }
}

function close(): void {
  if (saving.value) return
  emit('update:modelValue', false)
}

function handleBeforeClose(done: () => void): void {
  if (saving.value) {
    ElMessage.info('正在保存，请稍候…')
    return
  }
  done()
}

async function handleSave(): Promise<void> {
  if (saving.value) return
  const media = props.media
  if (!media) return

  clearFieldErrors(serverErrors)
  formError.value = ''

  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return
  if (!isVisibility(form.visibility)) {
    formError.value = '请选择可见范围'
    return
  }

  saving.value = true
  try {
    const updated = await updateMedia(media.id, {
      title: form.title.trim(),
      description: form.description.trim(),
      visibility: form.visibility,
    })
    emit('saved', updated)
    ElMessage.success('已保存修改')
    emit('update:modelValue', false)
  } catch (error) {
    const apiError = toApiError(error)
    if (apiError.code === 40402) {
      formError.value = '这份素材已不存在，可能已被删除'
    } else if (apiError.code === 40302) {
      formError.value = apiError.message || '只能编辑自己的素材'
    } else {
      const { mapped } = applyServerFieldErrors(error, serverErrors, [
        'title',
        'description',
        'visibility',
      ])
      if (!mapped) formError.value = apiError.message || '保存失败，请稍后重试'
    }
    ElMessage.error(apiError.message || '保存失败，请稍后重试')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    class="app-dialog edit-media-dialog"
    width="min(548px, 94vw)"
    append-to-body
    destroy-on-close
    :close-on-click-modal="false"
    :close-on-press-escape="!saving"
    :before-close="handleBeforeClose"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <template #header>
      <div class="dialog-heading">
        <p class="dialog-eyebrow">EDIT MEMORY</p>
        <h2 class="dialog-title">编辑这份拾光</h2>
        <p class="dialog-sub">修改标题、描述与可见范围，保存后立即生效。</p>
      </div>
    </template>

    <el-form
      ref="formRef"
      :model="form"
      :rules="rules"
      label-position="top"
      novalidate
      @submit.prevent="handleSave"
    >
      <el-form-item label="标题" prop="title" :error="serverErrors.title || ''">
        <el-input
          v-model="form.title"
          name="mediaTitle"
          placeholder="给这份拾光起个名字"
          :maxlength="100"
          show-word-limit
          @input="clearServerError('title')"
        />
      </el-form-item>

      <el-form-item label="描述" prop="description" :error="serverErrors.description || ''">
        <el-input
          v-model="form.description"
          name="mediaDescription"
          type="textarea"
          :rows="3"
          placeholder="写下这一刻的故事（选填）"
          :maxlength="500"
          show-word-limit
          @input="clearServerError('description')"
        />
      </el-form-item>

      <el-form-item label="可见范围" prop="visibility" :error="serverErrors.visibility || ''">
        <VisibilityPicker
          :model-value="form.visibility"
          aria-label="编辑素材的可见范围"
          @update:model-value="onVisibilityChange"
        />
      </el-form-item>

      <div v-if="formError" class="form-alert" role="alert">
        <el-icon><WarningFilled /></el-icon>
        <span>{{ formError }}</span>
      </div>

      <div class="dialog-actions">
        <el-button class="btn-soft" :disabled="saving" @click="close">取消</el-button>
        <el-button type="primary" native-type="submit" :loading="saving" :disabled="saving">
          {{ saving ? '保存中…' : '保存修改' }}
        </el-button>
      </div>
    </el-form>
  </el-dialog>
</template>

<style scoped>
.edit-media-dialog :deep(.el-form-item) {
  margin-bottom: 18px;
}
</style>
