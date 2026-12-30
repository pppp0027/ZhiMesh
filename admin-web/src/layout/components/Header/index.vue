<template>
  <div class="layout-header">
    <!--顶部菜单-->
    <div
      class="layout-header-left"
      v-if="navMode === 'horizontal' || (navMode === 'horizontal-mix' && mixMenu)"
    >
      <div class="logo" v-if="navMode === 'horizontal'">
        <img :src="websiteConfig.logo" alt="" />
        <h2 v-show="!collapsed" class="title">{{ websiteConfig.title }}</h2>
      </div>
      <AsideMenu
        :collapsed="collapsed"
        v-model:location="getMenuLocation"
        :inverted="getInverted"
        mode="horizontal"
      />
    </div>
    <!--左侧菜单-->
    <div class="layout-header-left" v-else>
      <!-- 菜单收起 -->
      <button
        type="button"
        aria-label="切换侧边导航"
        class="ml-1 layout-header-trigger layout-header-trigger-min"
        @click="handleMenuCollapsed"
      >
        <n-icon size="18" v-if="collapsed">
          <MenuUnfoldOutlined />
        </n-icon>
        <n-icon size="18" v-else>
          <MenuFoldOutlined />
        </n-icon>
      </button>
      <!-- 刷新 -->
      <button
        v-if="headerSetting.isReload"
        type="button"
        aria-label="刷新当前页面"
        class="mr-1 layout-header-trigger layout-header-trigger-min layout-header-reload"
        @click="reloadPage"
      >
        <n-icon size="18">
          <ReloadOutlined />
        </n-icon>
      </button>
      <div class="layout-header-mobile-context" aria-live="polite">
        {{ currentPageTitle }}
      </div>
      <!-- 面包屑 -->
      <n-breadcrumb v-if="crumbsSetting.show">
        <template
          v-for="routeItem in breadcrumbList"
          :key="routeItem.name === 'Redirect' ? void 0 : routeItem.name"
        >
          <n-breadcrumb-item v-if="routeItem.meta.title">
            <n-dropdown
              v-if="routeItem.children.length"
              :options="routeItem.children"
              @select="dropdownSelect"
            >
              <span class="link-text">
                <component
                  v-if="crumbsSetting.showIcon && routeItem.meta.icon"
                  :is="routeItem.meta.icon"
                />
                {{ t(routeItem.meta.title) }}
              </span>
            </n-dropdown>
            <span class="link-text" v-else>
              <component
                v-if="crumbsSetting.showIcon && routeItem.meta.icon"
                :is="routeItem.meta.icon"
              />
              {{ t(routeItem.meta.title) }}
            </span>
          </n-breadcrumb-item>
        </template>
      </n-breadcrumb>
    </div>
    <div class="layout-header-right">
      <!-- 页面搜索（按菜单标题跳转） -->
      <div class="layout-header-search">
        <n-auto-complete
          v-model:value="searchKeyword"
          :options="searchOptions"
          :placeholder="t('layout.searchPlaceholder')"
          clearable
          @select="handleSearchSelect"
        />
        <span class="layout-header-search-icon" aria-hidden="true">
          <n-icon size="15"><SearchOutlined /></n-icon>
        </span>
      </div>
      <!-- <div
        class="layout-header-trigger layout-header-trigger-min"
        v-for="item in iconList"
        :key="item.icon"
      >
        <n-tooltip placement="bottom">
          <template #trigger>
            <n-icon size="18">
              <component :is="item.icon" v-on="item.eventObject || {}" />
            </n-icon>
          </template>
          <span>{{ item.tips }}</span>
        </n-tooltip>
      </div> -->
      <!--切换语言-->
      <div class="layout-header-language mr-2">
        <n-dropdown trigger="click" :options="langOptions" @select="handleLangSelect">
          <button
            type="button"
            class="layout-header-trigger layout-header-trigger-min layout-header-text-btn"
            aria-label="切换界面语言"
          >
            <span class="language-label-long">{{ locale === 'zh-CN' ? '简体中文' : 'English' }}</span>
            <span class="language-label-short">{{ locale === 'zh-CN' ? '中' : 'EN' }}</span>
          </button>
        </n-dropdown>
      </div>
      <!--切换全屏-->
      <!-- <div class="layout-header-trigger layout-header-trigger-min">
        <n-tooltip placement="bottom">
          <template #trigger>
            <n-icon size="18">
              <component :is="fullscreenIcon" @click="toggleFullScreen" />
            </n-icon>
          </template>
          <span>{{ t('setting.fullscreen') }}</span>
        </n-tooltip>
      </div> -->
      <span class="layout-header-avatar" aria-hidden="true">{{ userInitial }}</span>
      <!-- 退出登录 -->
      <button
        type="button"
        class="layout-header-trigger layout-header-trigger-min layout-header-text-btn"
        @click="doLogout"
      >
        <span class="logout-button-content">
          <span class="logout-label">{{ t('login.logout') }}</span>
          <n-icon size="16"><LogoutOutlined /></n-icon>
        </span>
      </button>
      <!--设置-->
      <!-- <div class="layout-header-trigger layout-header-trigger-min" @click="openSetting">
        <n-tooltip placement="bottom-end">
          <template #trigger>
            <n-icon size="18" style="font-weight: bold">
              <SettingOutlined />
            </n-icon>
          </template>
          <span>{{ t('setting.projectConfig') }}</span>
        </n-tooltip>
      </div> -->
    </div>
  </div>
  <!--项目配置-->
  <ProjectSetting ref="drawerSetting" />
</template>

<script lang="ts">
  import { defineComponent, reactive, toRefs, ref, computed, unref, onMounted, onUnmounted } from 'vue'
  import { useRouter, useRoute } from 'vue-router'
  import components from './components'
  import { NDialogProvider, useDialog, useMessage } from 'naive-ui'
  import { TABS_ROUTES } from '@/store/mutation-types'
  import { useUserStore } from '@/store/modules/user'
  import ProjectSetting from './ProjectSetting.vue'
  import { AsideMenu } from '@/layout/components/Menu'
  import { useProjectSetting } from '@/hooks/setting/useProjectSetting'
  import { websiteConfig } from '@/config/website.config'
  import { t, type Locale } from '@/locales'
  import { useLocale } from '@/hooks/useLocale'
  import { useAsyncRouteStore } from '@/store/modules/asyncRoute'
  import { GlobalOutlined } from '@vicons/antd'

  export default defineComponent({
    name: 'PageHeader',
    components: { ...components, NDialogProvider, ProjectSetting, AsideMenu, GlobalOutlined },
    props: {
      collapsed: {
        type: Boolean,
      },
      inverted: {
        type: Boolean,
      },
    },
    emits: ['update:collapsed'],
    setup(props, { emit }) {
      const userStore = useUserStore()
      const message = useMessage()
      const dialog = useDialog()
      const { navMode, navTheme, headerSetting, menuSetting, crumbsSetting } = useProjectSetting()
      const { locale, changeLocale } = useLocale()

      const drawerSetting = ref()
      const asyncRouteStore = useAsyncRouteStore()
      const searchKeyword = ref('')

      // 搜索只覆盖已有菜单页面：拍平路由树，隐藏项不进结果
      const searchPages = computed(() => {
        const pages: Array<{ label: string; value: string }> = []
        const walk = (routes: any[], parentTitle?: string) => {
          for (const item of routes || []) {
            if (item.meta?.hidden) continue
            const title =
              item.name === 'dashboard_console'
                ? t('route.dashboard')
                : item.meta?.title
                ? t(item.meta.title)
                : parentTitle
            const visibleChildren = (item.children || []).filter((c: any) => !c.meta?.hidden)
            if (visibleChildren.length) {
              walk(visibleChildren, title)
            } else if (item.name && title) {
              pages.push({ label: title, value: item.name })
            }
          }
        }
        walk(asyncRouteStore.getMenus as any[])
        return pages
      })
      const searchOptions = computed(() => {
        const keyword = searchKeyword.value.trim().toLowerCase()
        if (!keyword) return []
        return searchPages.value.filter((page) => page.label.toLowerCase().includes(keyword))
      })
      function handleSearchSelect(name: string) {
        searchKeyword.value = ''
        router.push({ name })
      }
      const userInitial = computed(() => {
        const info: any = userStore.getUserInfo || {}
        const name = info.name || info.email || '管'
        return String(name).trim().charAt(0).toUpperCase() || '管'
      })

      const state = reactive({
        fullscreenIcon: 'FullscreenOutlined',
        navMode,
        navTheme,
        headerSetting,
        crumbsSetting,
      })

      const getInverted = computed(() => {
        return ['light', 'header-dark'].includes(unref(navTheme)) ? props.inverted : !props.inverted
      })

      const mixMenu = computed(() => {
        return unref(menuSetting).mixMenu
      })

      const getChangeStyle = computed(() => {
        const { collapsed } = props
        const { minMenuWidth, menuWidth } = unref(menuSetting)
        return {
          left: collapsed ? `${minMenuWidth}px` : `${menuWidth}px`,
          width: `calc(100% - ${collapsed ? `${minMenuWidth}px` : `${menuWidth}px`})`,
        }
      })

      const getMenuLocation = computed(() => {
        return 'header'
      })

      const router = useRouter()
      const route = useRoute()

      const generator: any = (routerMap) => {
        return routerMap.map((item) => {
          const currentMenu = {
            ...item,
            label: t(item.meta.title),
            key: item.name,
            disabled: item.path === '/',
          }
          // 是否有子菜单，并递归处理
          if (item.children && item.children.length > 0) {
            // Recursion
            currentMenu.children = generator(item.children, currentMenu)
          }
          return currentMenu
        })
      }

      const breadcrumbList = computed(() => {
        return generator(route.matched)
      })

      const currentPageTitle = computed(() => {
        const titledRoute = [...breadcrumbList.value]
          .reverse()
          .find((item: any) => item.meta?.title)
        return titledRoute ? t(titledRoute.meta.title) : websiteConfig.title
      })

      const dropdownSelect = (key) => {
        router.push({ name: key })
      }

      // 刷新页面
      const reloadPage = () => {
        router.push({
          path: '/redirect' + unref(route).fullPath,
        })
      }

      // 退出登录
      const doLogout = () => {
        dialog.info({
          title: t('common.tip'),
          content: t('login.logoutConfirmContent'),
          positiveText: t('common.positiveText'),
          negativeText: t('common.negativeText'),
          onPositiveClick: () => {
            userStore.logout().then(() => {
              message.success(t('login.logoutSuccess'))
              // 移除标签页
              localStorage.removeItem(TABS_ROUTES)
              router
                .replace({
                  name: 'Login',
                  query: {
                    redirect: route.fullPath,
                  },
                })
                .finally(() => location.reload())
            })
          },
          onNegativeClick: () => {},
        })
      }

      // 切换全屏图标
      const toggleFullscreenIcon = () =>
        (state.fullscreenIcon =
          document.fullscreenElement !== null ? 'FullscreenExitOutlined' : 'FullscreenOutlined')

      // 监听全屏切换事件，仅在组件存活期间注册，避免切换布局后重复监听。
      onMounted(() => {
        toggleFullscreenIcon()
        document.addEventListener('fullscreenchange', toggleFullscreenIcon)
      })
      onUnmounted(() => {
        document.removeEventListener('fullscreenchange', toggleFullscreenIcon)
      })

      // 全屏切换
      const toggleFullScreen = () => {
        if (!document.fullscreenElement) {
          document.documentElement.requestFullscreen()
        } else {
          if (document.exitFullscreen) {
            document.exitFullscreen()
          }
        }
      }

      // 图标列表
      // const iconList = [
      //   {
      //     icon: 'SearchOutlined',
      //     tips: '搜索',
      //   },
      // ];
      const avatarOptions = [
        {
          label: t('login.logout'),
          key: 2,
        },
      ]

      const langOptions = [
        { label: '简体中文', key: 'zh-CN' },
        { label: 'English', key: 'en-US' },
      ]

      const handleLangSelect = (key: string) => {
        changeLocale(key as Locale)
      }

      //头像下拉菜单
      const avatarSelect = (key) => {
        switch (key) {
          case 1:
            router.push({ name: 'Setting' })
            break
          case 2:
            doLogout()
            break
        }
      }

      function openSetting() {
        const { openDrawer } = drawerSetting.value
        openDrawer()
      }

      function handleMenuCollapsed() {
        emit('update:collapsed', !props.collapsed)
      }

      return {
        ...toRefs(state),
        // iconList,
        toggleFullScreen,
        doLogout,
        route,
        dropdownSelect,
        avatarOptions,
        getChangeStyle,
        avatarSelect,
        breadcrumbList,
        currentPageTitle,
        reloadPage,
        drawerSetting,
        openSetting,
        getInverted,
        getMenuLocation,
        mixMenu,
        websiteConfig,
        handleMenuCollapsed,
        langOptions,
        handleLangSelect,
        searchKeyword,
        searchOptions,
        handleSearchSelect,
        userInitial,
        t,
        locale,
      }
    },
  })
</script>

<style lang="less" scoped>
  .layout-header {
    display: flex;
    justify-content: space-between;
    align-items: center;
    box-sizing: border-box;
    width: auto;
    height: 52px;
    margin: 0;
    padding: 0 24px;
    gap: 14px;
    border: 0;
    border-bottom: 1px solid var(--zhimesh-border);
    border-radius: 0;
    background: var(--zhimesh-surface) !important;
    box-shadow: none;
    z-index: 11;

    &-left {
      display: flex;
      min-width: 0;
      align-items: center;

      .logo {
        display: flex;
        align-items: center;
        justify-content: center;
        height: 52px;
        line-height: 52px;
        overflow: hidden;
        white-space: nowrap;
        padding-left: 10px;

        img {
          width: auto;
          height: 32px;
          margin-right: 10px;
        }

        .title {
          margin-bottom: 0;
        }
      }

      ::v-deep(.ant-breadcrumb span:last-child .link-text) {
        color: var(--zhimesh-text-3);
      }

      .n-breadcrumb {
        display: inline-block;
        overflow: hidden;
        font-size: 13.5px;
        text-overflow: ellipsis;
        white-space: nowrap;

        :deep(.n-breadcrumb-item__link) {
          color: var(--zhimesh-text-3);
        }

        :deep(.n-breadcrumb-item:last-child .n-breadcrumb-item__link) {
          color: var(--zhimesh-text);
          font-weight: 600;
        }

        :deep(.n-breadcrumb-item__separator) {
          color: var(--zhimesh-placeholder);
        }
      }

      &-menu {
        color: var(--text-color);
      }
    }

    &-right {
      display: flex;
      flex: none;
      align-items: center;
      margin-right: 0;

      .avatar {
        display: flex;
        align-items: center;
        height: 52px;
      }

      > * {
        cursor: pointer;
      }
    }

    &-trigger {
      display: inline-flex;
      align-items: center;
      justify-content: center;
      width: 32px;
      height: 32px;
      border-radius: 8px;
      padding: 0;
      border: 0;
      color: var(--zhimesh-text);
      background: transparent;
      font: inherit;
      cursor: pointer;
      transition: color 0.16s ease, background-color 0.16s ease;

      .n-icon {
        display: flex;
        align-items: center;
        color: var(--zhimesh-text-3);
      }

      &:hover {
        color: var(--zhimesh-text);
        background: var(--zhimesh-hover);
      }

      .anticon {
        font-size: 16px;
        color: var(--zhimesh-text-3);
      }
    }

    &-trigger-min {
      width: auto;
      padding: 0 12px;
    }

    &-text-btn {
      width: auto;
      height: 32px;
      border: 0;
      border-radius: 8px;
      padding: 0 10px;
      font-size: 13px;
      color: var(--zhimesh-text-2);
      background: transparent;
      white-space: nowrap;

      &:hover {
        color: var(--zhimesh-text);
        background: var(--zhimesh-hover);
      }
    }

    &-search {
      position: relative;
      width: 240px;
      margin-right: 8px;

      &-icon {
        position: absolute;
        top: 50%;
        left: 11px;
        z-index: 1;
        display: flex;
        color: var(--zhimesh-text-3);
        pointer-events: none;
        transform: translateY(-50%);
      }

      :deep(.n-input__input-el),
      :deep(.n-input__placeholder) {
        padding-left: 24px;
      }

      :deep(.n-input) {
        height: 34px;
        border-radius: 8px;
        background: var(--zhimesh-surface-2);
        --n-border: 1px solid transparent;
        --n-border-hover: 1px solid var(--zhimesh-border-strong);
        --n-color-focus: var(--zhimesh-surface);
        font-size: 13px;
      }
    }

    &-avatar {
      display: flex;
      width: 32px;
      height: 32px;
      flex: none;
      align-items: center;
      justify-content: center;
      margin: 0 2px 0 6px;
      border-radius: 50%;
      color: #ffffff;
      background: linear-gradient(135deg, #3a6ea3, #2a4f75);
      font-size: 13px;
      font-weight: 600;
      cursor: default;
    }

    .language-label-short {
      display: none;
    }

    .logout-button-content {
      display: inline-flex;
      align-items: center;
      gap: 7px;
      line-height: 1;
    }

    &-mobile-context {
      display: none;
    }
  }

  .layout-header-light {
    color: var(--zhimesh-text);
    background: transparent;

    .n-icon {
      color: var(--zhimesh-text-3);
    }

    .layout-header-left {
      ::v-deep(.n-breadcrumb .n-breadcrumb-item:last-child .n-breadcrumb-item__link) {
        color: var(--zhimesh-text-3);
      }
    }

    .layout-header-trigger {
      &:hover {
        background: var(--zhimesh-hover);
      }
    }
  }

  @media (max-width: 800px) {
    .layout-header {
      height: calc(52px + env(safe-area-inset-top));
      margin: 0;
      padding: env(safe-area-inset-top) 8px 0;
      border-radius: 0;
      gap: 6px;

      &-left {
        min-width: 0;
        flex: 1;
      }

      .n-breadcrumb {
        display: none;
      }

      &-reload {
        display: none;
      }

      &-search {
        display: none;
      }

      &-mobile-context {
        display: block;
        min-width: 0;
        overflow: hidden;
        flex: 1;
        color: var(--zhimesh-text);
        font-size: 16px;
        font-weight: 600;
        line-height: 1.2;
        text-overflow: ellipsis;
        white-space: nowrap;
      }

      &-right {
        gap: 6px;
      }

      &-language {
        margin-right: 0 !important;
      }

      &-trigger-min,
      &-text-btn {
        width: 44px;
        height: 44px;
        padding: 0;
        border-radius: 8px;
      }

      .language-label-long {
        display: none;
      }

      .language-label-short {
        display: inline;
      }

      .logout-button-content {
        gap: 4px;
      }

      .logout-label {
        display: none;
      }
    }
  }

  .layout-header-fix {
    position: fixed;
    top: 0;
    right: 0;
    left: 220px;
    z-index: 11;
  }

  //::v-deep(.menu-router-link) {
  //  color: #515a6e;
  //
  //  &:hover {
  //    color: #1890ff;
  //  }
  //}
</style>
