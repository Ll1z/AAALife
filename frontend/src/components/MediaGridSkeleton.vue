<script setup lang="ts">
withDefaults(defineProps<{ count?: number }>(), { count: 8 })
</script>

<template>
  <div class="media-grid" aria-hidden="true">
    <div v-for="index in count" :key="index" class="skeleton-card">
      <div class="skeleton-card__media"></div>
      <div class="skeleton-card__body">
        <div class="skeleton-card__line skeleton-card__line--title"></div>
        <div class="skeleton-card__line skeleton-card__line--meta"></div>
        <div class="skeleton-card__actions">
          <span></span><span></span><span></span><span></span>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.skeleton-card {
  border-radius: 22px;
  background: rgba(255, 253, 249, 0.7);
  border: 1px solid rgba(255, 255, 255, 0.65);
  padding: 9px;
  box-shadow: var(--shadow-sm);
}

.skeleton-card__media {
  aspect-ratio: 4 / 5;
  border-radius: 16px;
}

.skeleton-card__media,
.skeleton-card__line {
  background: linear-gradient(
    100deg,
    rgba(232, 221, 207, 0.72) 20%,
    rgba(246, 239, 229, 0.95) 40%,
    rgba(232, 221, 207, 0.72) 60%
  );
  background-size: 220% 100%;
  animation: shimmer 1.5s linear infinite;
}

.skeleton-card__body {
  padding: 12px 6px 5px;
}

.skeleton-card__line {
  height: 12px;
  border-radius: 999px;
}

.skeleton-card__line--title {
  width: 68%;
  height: 14px;
  margin-bottom: 10px;
}

.skeleton-card__line--meta {
  width: 46%;
  height: 10px;
  opacity: 0.8;
}

.skeleton-card__actions {
  display: flex;
  gap: 8px;
  margin-top: 14px;
}

.skeleton-card__actions span {
  width: 28px;
  height: 28px;
  border-radius: 50%;
  background: rgba(232, 221, 207, 0.7);
}

@media (max-width: 760px) {
  .skeleton-card {
    border-radius: 17px;
    padding: 6px;
  }

  .skeleton-card__media {
    border-radius: 12px;
  }

  .skeleton-card__body {
    padding: 10px 4px 4px;
  }
}
</style>
