<template>
  <div class="sidebar-foot" :class="{ 'is-collapsed': collapsed }">
    <span class="sidebar-foot-avatar" aria-hidden="true">{{ initial }}</span>
    <template v-if="!collapsed">
      <div class="sidebar-foot-copy">
        <div class="sidebar-foot-name">{{ displayName }}</div>
        <div class="sidebar-foot-role">管理员</div>
      </div>
      <span class="sidebar-foot-status">运行中</span>
    </template>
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
    align-items: center;
    gap: 10px;
    padding: 14px 16px;
    border-top: 1px solid rgba(255, 255, 255, 0.07);
  }

  .sidebar-foot.is-collapsed {
    justify-content: center;
    padding: 14px 0;
  }

  .sidebar-foot-avatar {
    display: flex;
    width: 30px;
    height: 30px;
    flex: none;
    align-items: center;
    justify-content: center;
    border-radius: 50%;
    color: #ffffff;
    background: linear-gradient(135deg, #3a6ea3, #234a7a);
    font-size: 12px;
    font-weight: 600;
  }

  .sidebar-foot-copy {
    min-width: 0;
    flex: 1;
  }

  .sidebar-foot-name {
    overflow: hidden;
    color: #dbe5ee;
    font-size: 13px;
    font-weight: 500;
    line-height: 1.35;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .sidebar-foot-role {
    color: #6d8093;
    font-size: 11.5px;
    line-height: 1.35;
  }

  .sidebar-foot-status {
    display: inline-flex;
    flex: none;
    align-items: center;
    gap: 5px;
    padding: 1px 9px;
    border-radius: 99px;
    color: #4cc38a;
    background: rgba(76, 195, 138, 0.15);
    font-size: 12px;
    font-weight: 500;
    line-height: 20px;
  }

  .sidebar-foot-status::before {
    width: 5px;
    height: 5px;
    border-radius: 50%;
    background: currentColor;
    content: '';
  }
</style>
