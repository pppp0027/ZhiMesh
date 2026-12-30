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
      :native-scrollbar="false"
      :inverted="inverted"
      class="layout-sider"
    >
      <Logo :collapsed="collapsed" />
      <AsideMenu v-model:collapsed="collapsed" v-model:location="getMenuLocation" />
      <SidebarFoot :collapsed="collapsed" />
    </n-layout-sider>

    <n-drawer
      v-model:show="showSideDrawer"
      :width="isMobile ? 304 : menuWidth"
      :placement="'left'"
      class="layout-side-drawer"
    >
      <n-layout-sider
        :position="fixedMenu"
        :collapsed="false"
        :width="isMobile ? 304 : menuWidth"
        :native-scrollbar="false"
        :inverted="inverted"
        class="layout-sider"
      >
        <Logo :collapsed="collapsed" />
        <AsideMenu v-model:location="getMenuLocation" />
        <SidebarFoot :collapsed="false" />
      </n-layout-sider>
    </n-drawer>

    <n-layout :inverted="inverted">
      <n-layout-header :inverted="getHeaderInverted" :position="fixedHeader">
        <PageHeader v-model:collapsed="collapsed" :inverted="inverted" />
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
        <!--1.15废弃，没啥用，占用操作空间-->
        <!--        <NLayoutFooter v-if="getShowFooter">-->
        <!--          <PageFooter />-->
        <!--        </NLayoutFooter>-->
      </n-layout-content>
      <n-back-top :right="isMobile ? 16 : 100" />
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
  const {
    // showFooter,
    navMode,
    navTheme,
    headerSetting,
    menuSetting,
    multiTabsSetting,
  } = useProjectSetting()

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

  const isMultiTabs = computed(() => {
    return unref(multiTabsSetting).show
  })

  const fixedMulti = computed(() => {
    return unref(multiTabsSetting).fixed
  })

  const inverted = computed(() => {
    return ['dark', 'header-dark'].includes(unref(navTheme))
  })

  const getHeaderInverted = computed(() => {
    return ['light', 'header-dark'].includes(unref(navTheme)) ? unref(inverted) : !unref(inverted)
  })

  const leftMenuWidth = computed(() => {
    const { minMenuWidth, menuWidth } = unref(menuSetting)
    return collapsed.value ? minMenuWidth : menuWidth
  })

  const getMenuLocation = computed(() => {
    return 'left'
  })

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
      min-height: 100vh;
      box-shadow: none;
      position: relative;
      z-index: 13;
      transition: all 0.2s ease-in-out;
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
      min-height: 100vh;
      margin: 0;
      overflow: hidden;
      border: 0;
      border-right: 0;
      border-radius: 0;
      background: var(--zhimesh-admin-side) !important;
      box-shadow: none;
      position: relative;
      z-index: 13;
      transition: none;
    }

    .layout-sider-fix {
      position: fixed;
      top: 0;
      left: 0;
    }

    .ant-layout {
      overflow: hidden;
    }

    .layout-right-fix {
      overflow-x: hidden;
      padding-left: 224px;
      min-height: 100vh;
      transition: all 0.2s ease-in-out;
    }

    .layout-content {
      flex: auto;
      min-height: 100vh;
      background: var(--zhimesh-bg-admin);
    }

    .n-layout-header.n-layout-header--absolute-positioned {
      z-index: 11;
    }

    .n-layout-footer {
      background: none;
    }
  }

  .layout-content-main {
    max-width: 1296px;
    margin: 0 auto 40px;
    position: relative;
    padding: 78px 28px 0;
  }

  .layout-content-main-fix {
    padding-top: 78px;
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
      border-radius: 0 18px 18px 0;
      overflow: hidden;
    }

    .layout-side-drawer .layout-sider {
      min-height: 100dvh;
      padding-top: env(safe-area-inset-top);
      padding-bottom: env(safe-area-inset-bottom);
    }
  }

  @media (max-width: 800px) {
    .layout-content-main {
      margin: 0 0 12px;
      padding: calc(64px + env(safe-area-inset-top)) 12px env(safe-area-inset-bottom);
    }

    .layout-content-main-fix {
      padding-top: calc(64px + env(safe-area-inset-top));
    }

    .main-view.mt-3 {
      margin-top: 8px !important;
    }
  }
</style>
