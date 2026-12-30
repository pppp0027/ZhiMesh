<template>
  <div class="logo">
    <img :src="websiteConfig.logo" alt="ZhiMesh logo" :class="{ 'mr-2': !collapsed }" />
    <div v-show="!collapsed" class="brand-copy">
      <h2 class="title">{{ websiteConfig.title }}</h2>
      <span class="subtitle">管理控制台</span>
    </div>
  </div>
</template>

<script lang="ts">
  import { websiteConfig } from '@/config/website.config'
  export default {
    name: 'Index',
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
    align-items: center;
    justify-content: flex-start;
    height: 52px;
    padding: 0 18px;
    overflow: hidden;
    white-space: nowrap;
    border-bottom: 1px solid rgba(255, 255, 255, 0.07);

    img {
      width: auto;
      height: 28px;
    }

    .brand-copy {
      display: flex;
      flex-direction: column;
      line-height: 1.1;
    }

    .title {
      margin: 0;
      color: #e8eef4;
      font-size: 15px;
      font-weight: 600;
      line-height: 1.3;
    }

    .subtitle {
      margin-top: 1px;
      color: #6d8093;
      font-size: 11.5px;
      line-height: 1.3;
    }
  }
</style>
