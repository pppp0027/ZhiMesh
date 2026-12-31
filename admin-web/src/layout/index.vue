<template>
  <n-layout class="layout" :position="fixedMenu" has-sider>
    <n-layout-sider
      v-if="
        !isMobile && isMixMenuNoneSub && (navMode === 'vertical' || navMode === 'horizontal-mix')
      "
      show-trigger="bar"
      @collapse="collapsed = true"
      :position="fixedMenu"
      @expand="collapsed = false"
      :collapsed="collapsed"
      collapse-mode="width"
      :collapsed-width="64"
      :width="leftMenuWidth"
      :native-scrollbar="true"
      :inverted="false"
      class="layout-sider"
    >
      <Logo :collapsed="collapsed" />
      <AsideMenu v-model:collapsed="collapsed" v-model:location="getMenuLocation" />
      <SidebarFoot :collapsed="collapsed" />
    </n-layout-sider>

    <n-drawer
      v-model:show="showSideDrawer"
      :width="isMobile ? 284 : menuWidth"
      :placement="'left'"
      class="layout-side-drawer"
    >
      <n-layout-sider
        :position="fixedMenu"
        :collapsed="false"
        :width="isMobile ? 284 : menuWidth"
        :native-scrollbar="true"
        :inverted="false"
        class="layout-sider"
      >
        <Logo :collapsed="false" />
        <AsideMenu v-model:location="getMenuLocation" @click-menu-item="collapsed = false" />
        <SidebarFoot :collapsed="false" />
      </n-layout-sider>
    </n-drawer>

    <n-layout :inverted="false">
      <n-layout-header :inverted="false" :position="fixedHeader">
        <PageHeader v-model:collapsed="collapsed" :inverted="false" />
      </n-layout-header>

      <n-layout-content
        class="layout-content"
        :class="{ 'layout-default-background': getDarkTheme === false }"
      >
        <div
          class="layout-content-main"
          :class="{
            'layout-content-main-fix': fixedMulti,
            'fluid-header': fixedHeader === 'static',
          }"
        >
          <TabsView v-if="isMultiTabs" v-model:collapsed="collapsed" />
          <div
            class="main-view"
            :class="{
              'main-view-fix': fixedMulti,
              noMultiTabs: !isMultiTabs,
              'mt-3': !isMultiTabs,
            }"
          >
            <MainView />
          </div>
        </div>
      </n-layout-content>
      <n-back-top :right="isMobile ? 16 : 64" />
    </n-layout>
  </n-layout>
</template>

<script lang="ts" setup>
  import { ref, unref, computed, onBeforeUnmount, onMounted } from 'vue'
  import { Logo } from './components/Logo'
  import { TabsView } from './components/TagsView'
  import { MainView } from './components/Main'
  import { AsideMenu } from './components/Menu'
  import { PageHeader } from './components/Header'
  import { SidebarFoot } from './components/SidebarFoot'
  import { useProjectSetting } from '@/hooks/setting/useProjectSetting'
  import { useDesignSetting } from '@/hooks/setting/useDesignSetting'
  import { useRoute } from 'vue-router'
  import { useProjectSettingStore } from '@/store/modules/projectSetting'

  const { getDarkTheme } = useDesignSetting()
  const { navMode, headerSetting, menuSetting, multiTabsSetting } = useProjectSetting()
  const settingStore = useProjectSettingStore()

  const collapsed = ref<boolean>(false)
  const { mobileWidth, menuWidth } = unref(menuSetting)

  const isMobile = computed<boolean>({
    get: () => settingStore.getIsMobile,
    set: (val) => settingStore.setIsMobile(val),
  })

  const fixedHeader = computed(() => {
    const { fixed } = unref(headerSetting)
    return fixed ? 'absolute' : 'static'
  })

  const isMixMenuNoneSub = computed(() => {
    const mixMenu = unref(menuSetting).mixMenu
    const currentRoute = useRoute()
    if (unref(navMode) != 'horizontal-mix') return true
    if (unref(navMode) === 'horizontal-mix' && mixMenu && currentRoute.meta.isRoot) {
      return false
    }
    return true
  })

  const fixedMenu = computed(() => {
    const { fixed } = unref(headerSetting)
    return fixed ? 'absolute' : 'static'
  })

  const isMultiTabs = computed(() => unref(multiTabsSetting).show)
  const fixedMulti = computed(() => unref(multiTabsSetting).fixed)

  const leftMenuWidth = computed(() => {
    const { minMenuWidth, menuWidth } = unref(menuSetting)
    return collapsed.value ? minMenuWidth : menuWidth
  })

  const getMenuLocation = computed(() => 'left')

  // 控制显示或隐藏移动端侧边栏
  const showSideDrawer = computed({
    get: () => isMobile.value && collapsed.value,
    set: (val) => (collapsed.value = val),
  })

  const syncResponsiveLayout = () => {
    const width = document.body.clientWidth
    const wasMobile = isMobile.value
    const nextIsMobile = width <= mobileWidth

    isMobile.value = nextIsMobile
    if (nextIsMobile) {
      if (!wasMobile) collapsed.value = false
      return
    }

    collapsed.value = width <= 950
  }

  onMounted(() => {
    syncResponsiveLayout()
    window.addEventListener('resize', syncResponsiveLayout)
  })

  onBeforeUnmount(() => window.removeEventListener('resize', syncResponsiveLayout))
</script>

<style lang="less">
  .layout-side-drawer {
    background: var(--zhimesh-admin-side);

    .layout-sider {
      height: 100%;
      min-height: 100%;
      box-shadow: none;
      position: relative;
      z-index: 13;
      border-right: 0 !important;
    }
  }
</style>
<style lang="less" scoped>
  .layout {
    display: flex;
    flex-direction: row;
    flex: auto;

    &-default-background {
      background: transparent;
    }

    .layout-sider {
      height: 100vh;
      height: 100dvh;
      min-height: 100vh;
      margin: 0;
      overflow: hidden;
      border-radius: 0;
      background: var(--zhimesh-admin-side) !important;
      box-shadow: none;
      position: relative;
      z-index: 13;
    }

    .layout-content {
      flex: auto;
      min-height: 100vh;
      background: var(--zhimesh-page-bg);
    }

    .n-layout-header.n-layout-header--absolute-positioned {
      z-index: 11;
    }

    .n-layout-footer {
      background: none;
    }
  }

  .layout-content-main {
    max-width: 1320px;
    margin: 0 auto 40px;
    position: relative;
    padding: 76px 32px 0;
  }

  .layout-content-main-fix {
    padding-top: 76px;
  }

  .main-view.mt-3 {
    margin-top: 0 !important;
  }

  .fluid-header {
    padding-top: 0;
  }

  .main-view-fix {
    padding-top: 44px;
  }

  .noMultiTabs {
    padding-top: 0;
  }

  @media (max-width: 800px) {
    .layout-side-drawer {
      max-width: calc(100vw - 16px);
      border-radius: 0 16px 16px 0;
      overflow: hidden;
    }

    .layout-side-drawer .layout-sider {
      min-height: 100dvh;
      padding-top: env(safe-area-inset-top);
      padding-bottom: env(safe-area-inset-bottom);
    }

    .layout-content-main {
      margin: 0 0 12px;
      padding: calc(64px + env(safe-area-inset-top)) 14px env(safe-area-inset-bottom);
    }

    .layout-content-main-fix {
      padding-top: calc(64px + env(safe-area-inset-top));
    }

    .main-view.mt-3 {
      margin-top: 8px !important;
    }
  }
</style>
