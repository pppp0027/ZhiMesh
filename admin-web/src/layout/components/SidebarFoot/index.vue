<template>
  <div class="sidebar-foot" :class="{ 'is-collapsed': collapsed }">
    <span class="sidebar-foot-avatar" aria-hidden="true">{{ initial }}</span>
    <div v-if="!collapsed" class="sidebar-foot-copy">
      <div class="sidebar-foot-name">{{ displayName }}</div>
      <div class="sidebar-foot-role">管理员</div>
    </div>
  </div>
</template>

<script lang="ts" setup>
  import { computed } from 'vue'
  import { useUserStore } from '@/store/modules/user'

  defineProps<{ collapsed?: boolean }>()

  const userStore = useUserStore()
  const displayName = computed(() => {
    const info: any = userStore.getUserInfo || {}
    return info.name || info.email || '管理员'
  })
  const initial = computed(() => displayName.value.trim().charAt(0).toUpperCase() || '管')
</script>

<style lang="less" scoped>
  .sidebar-foot {
    display: flex;
    flex: none;
    margin-top: auto;
    align-items: center;
    gap: 10px;
    padding: 12px 14px;
    border-top: 1px solid var(--zhimesh-border);
  }

  .sidebar-foot.is-collapsed {
    justify-content: center;
    padding: 12px 0;
  }

  .sidebar-foot-avatar {
    display: flex;
    width: 30px;
    height: 30px;
    flex: none;
    align-items: center;
    justify-content: center;
    border: 1px solid var(--zhimesh-border-strong);
    border-radius: 8px;
    color: var(--zhimesh-text);
    background: var(--zhimesh-surface);
    font-size: 12.5px;
    font-weight: 600;
  }

  .sidebar-foot-copy {
    min-width: 0;
    flex: 1;
  }

  .sidebar-foot-name {
    overflow: hidden;
    color: var(--zhimesh-text);
    font-size: 13px;
    font-weight: 500;
    line-height: 1.35;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .sidebar-foot-role {
    color: var(--zhimesh-text-2);
    font-size: 11.5px;
    line-height: 1.35;
  }
</style>
