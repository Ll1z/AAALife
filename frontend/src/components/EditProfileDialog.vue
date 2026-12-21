<script setup lang="ts">
import { computed, nextTick, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { Camera, WarningFilled } from '@element-plus/icons-vue'
import type { UserPrivateVO, UserPublicVO } from '@/types/api'
import { updateMyProfile, uploadMyAvatar } from '@/api/users'
import { toApiError } from '@/api/http'
import { validateAvatarFile } from '@/utils/avatar'
import { applyServerFieldErrors, clearFieldErrors } from '@/utils/forms'
import {
  BIO_MAX_LENGTH,
  NICKNAME_MAX_LENGTH,
  validateBio,
  validateNickname,
} from '@/utils/validators'
import UserAvatar from './UserAvatar.vue'

const props = defineProps<{
  modelValue: boolean
  profile: UserPublicVO | null
}>()

const emit = defineEmits<{
  (event: 'update:modelValue', value: boolean): void
  /** 后端返回的最新 UserPrivateVO（资料更新 / 头像更新） */
  (event: 'saved', user: UserPrivateVO): void
}>()

const formRef = ref<FormInstance>()
const form = reactive({ nickname: '', bio: '' })
const serverErrors = reactive<Record<string, string>>({})
const formError = ref('')
const avatarError = ref('')
const saving = ref(false)
const avatarUploading = ref(false)
const avatarProgress = ref(0)
const avatarUrl = ref<string | null>(null)
const avatarInput = ref<HTMLInputElement | null>(null)

function fieldValidator(check: (value: string) => string) {
  return (_rule: unknown, value: unknown, callback: (error?: Error) => void): void => {
    const message = check(String(value ?? ''))
    if (message) callback(new Error(message))
    else callback()
  }
}

const rules: FormRules = {
  nickname: [
    {
      required: true,
      validator: fieldValidator(validateNickname),
      trigger: ['blur', 'change'],
    },
  ],
  bio: [{ validator: fieldValidator(validateBio), trigger: ['blur', 'change'] }],
}

const displayName = computed(() => form.nickname.trim() || props.profile?.nickname || props.profile?.username || '')
const isDirty = computed(() => {
  const profile = props.profile
  if (!profile) return false
  return form.nickname.trim() !== (profile.nickname || '') || form.bio !== (profile.bio || '')
})
const busy = computed(() => saving.value || avatarUploading.value)

function syncFromProfile(): void {
  const profile = props.profile
  if (!profile) return
  form.nickname = profile.nickname || ''
  form.bio = profile.bio || ''
  avatarUrl.value = profile.avatarUrl
  avatarError.value = ''
  formError.value = ''
  clearFieldErrors(serverErrors)
  void nextTick(() => formRef.value?.clearValidate())
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) syncFromProfile()
  },
)

function clearServerError(field: string): void {
  if (field in serverErrors) delete serverErrors[field]
  if (formError.value) formError.value = ''
}

function close(): void {
  if (busy.value) return
  emit('update:modelValue', false)
}

function handleBeforeClose(done: () => void): void {
  if (busy.value) {
    ElMessage.info(avatarUploading.value ? '头像正在上传，请稍候…' : '正在保存，请稍候…')
    return
  }
  done()
}

/* ------------------------------ 头像上传 ------------------------------ */

function pickAvatar(): void {
  if (busy.value) return
  avatarInput.value?.click()
}

async function onAvatarChange(event: Event): Promise<void> {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || avatarUploading.value) return

  avatarError.value = ''
  formError.value = ''
  const validation = validateAvatarFile(file)
  if (validation) {
    avatarError.value = validation
    ElMessage.error(validation)
    return
  }

  avatarUploading.value = true
  avatarProgress.value = 0
  try {
    const user = await uploadMyAvatar(file, (percent) => {
      avatarProgress.value = percent
    })
    avatarUrl.value = user.avatarUrl
    emit('saved', user)
    ElMessage.success('头像已更新')
  } catch (error) {
    const apiError = toApiError(error)
    if (apiError.status === 413) avatarError.value = apiError.message || '头像文件超过 50 MB 限制'
    else if (apiError.status === 415) avatarError.value = apiError.message || '头像格式不支持，仅支持 JPG / PNG / GIF / WebP'
    else avatarError.value = apiError.message || '头像上传失败，请稍后重试'
    ElMessage.error(avatarError.value)
  } finally {
    avatarUploading.value = false
    avatarProgress.value = 0
  }
}

/* ------------------------------ 保存资料 ------------------------------ */

async function handleSave(): Promise<void> {
  if (busy.value) return
  clearFieldErrors(serverErrors)
  formError.value = ''

  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  saving.value = true
  try {
    const user = await updateMyProfile({
      nickname: form.nickname.trim(),
      bio: form.bio.trim(),
    })
    emit('saved', user)
    ElMessage.success('个人资料已更新')
    emit('update:modelValue', false)
  } catch (error) {
    const apiError = toApiError(error)
    const { mapped } = applyServerFieldErrors(error, serverErrors, ['nickname', 'bio'])
    if (!mapped) formError.value = apiError.message || '保存失败，请稍后重试'
    ElMessage.error(apiError.message || '保存失败，请稍后重试')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    class="app-dialog profile-edit-dialog"
    width="min(560px, 94vw)"
    append-to-body
    destroy-on-close
    :close-on-click-modal="false"
    :close-on-press-escape="!busy"
    :before-close="handleBeforeClose"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <template #header>
      <div class="dialog-heading">
        <p class="dialog-eyebrow">MY PROFILE</p>
        <h2 class="dialog-title">编辑个人资料</h2>
        <p class="dialog-sub">换一张喜欢的头像，写下此刻的自己；用户名与邮箱不可修改。</p>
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
      <!-- 头像 -->
      <div class="avatar-editor">
        <div class="avatar-editor__preview">
          <UserAvatar :src="avatarUrl" :name="displayName" :size="78" decorative />
          <span v-if="avatarUploading" class="avatar-editor__progress">{{ avatarProgress }}%</span>
        </div>
        <div class="avatar-editor__info">
          <div class="avatar-editor__row">
            <el-button
              class="btn-soft"
              size="small"
              :icon="Camera"
              :loading="avatarUploading"
              :disabled="saving"
              @click="pickAvatar"
            >
              {{ avatarUploading ? `上传中 ${avatarProgress}%` : '更换头像' }}
            </el-button>
            <span class="avatar-editor__handle">@{{ profile?.username }}</span>
          </div>
          <p class="avatar-editor__hint">支持 JPG / PNG / GIF / WebP，单张不超过 50 MB；更换后立即生效。</p>
          <p v-if="avatarError" class="avatar-editor__error" role="alert">{{ avatarError }}</p>
          <input
            ref="avatarInput"
            class="sr-only"
            type="file"
            accept="image/jpeg,image/png,image/gif,image/webp"
            tabindex="-1"
            aria-hidden="true"
            @change="onAvatarChange"
          />
        </div>
      </div>

      <el-form-item label="昵称" prop="nickname" :error="serverErrors.nickname || ''">
        <el-input
          v-model="form.nickname"
          name="nickname"
          placeholder="大家怎么称呼你"
          :maxlength="NICKNAME_MAX_LENGTH"
          show-word-limit
          @input="clearServerError('nickname')"
        />
      </el-form-item>

      <el-form-item label="个人简介" prop="bio" :error="serverErrors.bio || ''">
        <el-input
          v-model="form.bio"
          name="bio"
          type="textarea"
          :rows="4"
          placeholder="写一句介绍，让来客认识你（选填）"
          :maxlength="BIO_MAX_LENGTH"
          show-word-limit
          @input="clearServerError('bio')"
        />
      </el-form-item>

      <div v-if="formError" class="form-alert" role="alert">
        <el-icon><WarningFilled /></el-icon>
        <span>{{ formError }}</span>
      </div>

      <div class="dialog-actions">
        <el-button class="btn-soft" :disabled="busy" @click="close">取消</el-button>
        <el-button
          type="primary"
          native-type="submit"
          :loading="saving"
          :disabled="busy || !isDirty"
        >
          {{ saving ? '保存中…' : isDirty ? '保存修改' : '暂无修改' }}
        </el-button>
      </div>
      <p class="dialog-footnote">想换密码？关闭本窗口后，可在右上角头像菜单中「修改密码」。</p>
    </el-form>
  </el-dialog>
</template>

<style scoped>
.avatar-editor {
  display: flex;
  align-items: center;
  gap: 16px;
  margin: 2px 0 18px;
  padding: 13px 15px;
  border-radius: 18px;
  background: rgba(247, 241, 232, 0.72);
  border: 1px solid var(--line);
}

.avatar-editor__preview {
  position: relative;
  flex: none;
  border-radius: 50%;
  box-shadow:
    0 0 0 3px rgba(255, 253, 249, 0.95),
    0 10px 20px -14px rgba(60, 40, 24, 0.55);
}

.avatar-editor__progress {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  background: rgba(36, 28, 21, 0.62);
  color: #fff9f0;
  font-size: 12px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.avatar-editor__info {
  min-width: 0;
  flex: 1;
}

.avatar-editor__row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.avatar-editor__handle {
  font-family: var(--font-mono);
  font-size: 11px;
  color: var(--muted);
}

.avatar-editor__hint {
  margin-top: 7px;
  color: var(--muted);
  font-size: 11.5px;
  line-height: 1.6;
}

.avatar-editor__error {
  margin-top: 6px;
  color: var(--danger);
  font-size: 12px;
  line-height: 1.5;
}

.profile-edit-dialog :deep(.el-form-item) {
  margin-bottom: 17px;
}

@media (max-width: 480px) {
  .avatar-editor {
    align-items: flex-start;
    gap: 12px;
    padding: 12px;
    border-radius: 16px;
  }

  .avatar-editor__row {
    gap: 7px;
  }
}
</style>
