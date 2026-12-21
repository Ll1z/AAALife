<script setup lang="ts">
import BootSplash from '@/components/BootSplash.vue'
</script>

<template>
  <!-- 根路径由路由守卫重定向（已登录 → 自己主页；游客 → 登录页），此组件仅作为过渡 -->
  <BootSplash />
</template>
