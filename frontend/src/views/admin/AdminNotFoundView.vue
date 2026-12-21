<script setup lang="ts">
import { Back, DataBoard } from '@element-plus/icons-vue'
import AdminState from '@/components/admin/AdminState.vue'

/**
 * 管理台 404：仅管理员登录后可进入（/admin/** 受独立守卫保护）。
 * 不使用用户前台 404 的暖纸页面，避免混入用户版导航与入口。
 */
</script>

<template>
  <div id="admin-not-found" class="admin-page admin-not-found">
    <div class="admin-panel">
      <AdminState
        variant="filter"
        title="管理台没有这个页面"
        description="这个地址可能已经调整，或不在管理台的路由内。请从下方返回管理台总览。"
      >
        <RouterLink :to="{ name: 'admin-overview' }" class="admin-btn admin-btn--primary">
          <el-icon><DataBoard /></el-icon>
          返回管理台总览
        </RouterLink>
        <RouterLink :to="{ name: 'root' }" class="admin-btn">
          <el-icon><Back /></el-icon>
          返回用户版
        </RouterLink>
      </AdminState>
    </div>
  </div>
</template>

<style scoped>
.admin-not-found :deep(.admin-panel) {
  margin-top: 6px;
}
</style>
