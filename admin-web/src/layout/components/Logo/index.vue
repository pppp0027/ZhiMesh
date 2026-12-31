<template>
  <div class="logo" :class="{ 'is-collapsed': collapsed }">
    <img :src="websiteConfig.logo" alt="ZhiMesh logo" />
    <div v-show="!collapsed" class="brand-copy">
      <div class="brand-title-row">
        <strong class="title">知脉</strong>
        <span class="title-en">{{ websiteConfig.title }}</span>
      </div>
      <span class="subtitle">管理控制台</span>
    </div>
  </div>
</template>

<script lang="ts">
  import { websiteConfig } from '@/config/website.config'
  export default {
    name: 'Logo',
    props: {
      collapsed: {
        type: Boolean,
      },
    },
    data() {
      return {
        websiteConfig,
      }
    },
  }
</script>

<style lang="less" scoped>
  .logo {
    display: flex;
    flex: none;
    align-items: center;
    justify-content: flex-start;
    gap: 10px;
    height: 52px;
    padding: 0 16px;
    overflow: hidden;
    white-space: nowrap;
    border-bottom: 1px solid var(--zhimesh-border);

    &.is-collapsed {
      justify-content: center;
      padding: 0;
    }

    img {
      width: 26px;
      height: 26px;
      flex: none;
      display: block;
    }

    .brand-copy {
      display: flex;
      min-width: 0;
      flex-direction: column;
      line-height: 1.15;
    }

    .brand-title-row {
      display: flex;
      align-items: baseline;
      gap: 6px;
    }

    .title {
      color: var(--zhimesh-text);
      font-size: 14.5px;
      font-weight: 600;
      letter-spacing: -0.015em;
    }

    .title-en {
      color: var(--zhimesh-text-3);
      font-size: 12px;
      font-weight: 500;
    }

    .subtitle {
      margin-top: 1px;
      color: var(--zhimesh-text-3);
      font-size: 11px;
      line-height: 1.3;
    }
  }
</style>
