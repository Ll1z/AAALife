<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, House } from '@element-plus/icons-vue'
import EmptyState from '@/components/EmptyState.vue'
import { useAuthStore } from '@/stores/auth'

const router = useRouter()
const route = useRoute()
const auth = useAuthStore()

const homeLabel = computed(() => {
  if (auth.isAuthenticated && auth.user) return '回到我的主页'
  return '去登录页'
})

const attemptedPath = computed(() => route.fullPath)
</script>

<template>
  <div class="not-found-page">
    <div class="container container--narrow">
      <section class="not-found-card">
        <span class="not-found-card__eyebrow">LOST IN THE ALBUM</span>
        <EmptyState
          variant="not-found"
          title="这一页，走丢在风里了"
          description="你访问的地址不存在，或者已经被轻轻移走。\n别担心，好故事还在你的拾光集里。"
        >
          <el-button type="primary" size="large" :icon="House" @click="router.push('/')">
            {{ homeLabel }}
          </el-button>
          <el-button class="btn-soft" size="large" :icon="ArrowLeft" @click="router.back()">
            返回上一页
          </el-button>
        </EmptyState>
        <p class="not-found-card__path">
          <span>请求的页面</span>
          <code>{{ attemptedPath }}</code>
        </p>
      </section>
    </div>
  </div>
</template>

<style scoped>
.not-found-page {
  padding: 34px 0 12px;
}

.not-found-card {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 26px 24px 26px;
  border-radius: 32px;
  background: rgba(255, 253, 249, 0.72);
  border: 1px solid rgba(255, 255, 255, 0.72);
  box-shadow: var(--shadow-md);
  backdrop-filter: blur(18px);
  -webkit-backdrop-filter: blur(18px);
  overflow: hidden;
}

.not-found-card::before {
  content: '';
  position: absolute;
  inset: 0;
  background:
    radial-gradient(340px 240px at 10% 0%, rgba(247, 208, 178, 0.45), transparent 68%),
    radial-gradient(320px 240px at 92% 100%, rgba(193, 211, 178, 0.42), transparent 68%);
  pointer-events: none;
}

.not-found-card > * {
  position: relative;
}

.not-found-card__eyebrow {
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.24em;
  color: var(--muted-light);
}

.not-found-card :deep(.empty-state) {
  padding-top: 4px;
  padding-bottom: 16px;
}

.not-found-card__path {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  justify-content: center;
  gap: 8px;
  padding: 8px 14px;
  border-radius: 999px;
  background: rgba(255, 253, 249, 0.7);
  border: 1px solid var(--line);
  font-size: 11.5px;
  color: var(--muted);
}

.not-found-card__path code {
  font-family: var(--font-mono);
  font-size: 11px;
  color: var(--ink-soft);
  word-break: break-all;
  max-width: min(100%, 440px);
}

@media (max-width: 600px) {
  .not-found-page {
    padding-top: 18px;
  }

  .not-found-card {
    border-radius: 24px;
    padding: 18px 12px 20px;
  }
}
</style>
