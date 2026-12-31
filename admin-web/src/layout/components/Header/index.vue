<template>
  <div class="layout-header">
    <!-- 顶部菜单 -->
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
        :inverted="false"
        mode="horizontal"
      />
    </div>
    <!-- 左侧菜单 -->
    <div class="layout-header-left" v-else>
      <button
        type="button"
        aria-label="切换侧边导航"
        class="layout-header-trigger"
        @click="handleMenuCollapsed"
      >
        <n-icon size="17" v-if="collapsed">
          <MenuUnfoldOutlined />
        </n-icon>
        <n-icon size="17" v-else>
          <MenuFoldOutlined />
        </n-icon>
      </button>
      <button
        v-if="headerSetting.isReload"
        type="button"
        aria-label="刷新当前页面"
        class="layout-header-trigger layout-header-reload"
        @click="reloadPage"
      >
        <n-icon size="16">
          <ReloadOutlined />
        </n-icon>
      </button>
      <div class="layout-header-mobile-context" aria-live="polite">
        {{ currentPageTitle }}
      </div>
      <span v-if="crumbsSetting.show" class="layout-header-sep" aria-hidden="true"></span>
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
      <!-- 页面快捷跳转搜索 -->
      <div ref="searchWrapRef" class="layout-header-search">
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
        <kbd v-show="!searchKeyword" class="layout-header-search-kbd" aria-hidden="true">/</kbd>
      </div>

      <!-- 切换亮色 / 深色主题 -->
      <n-tooltip placement="bottom">
        <template #trigger>
          <button
            type="button"
            class="layout-header-trigger"
            :aria-label="isDark ? '切换为浅色主题' : '切换为深色主题'"
            @click="toggleTheme"
          >
            <n-icon size="17">
              <SunnyOutline v-if="isDark" />
              <MoonOutline v-else />
            </n-icon>
          </button>
        </template>
        <span>{{ isDark ? '切换浅色模式' : '切换深色模式' }}</span>
      </n-tooltip>

      <!-- 切换语言 -->
      <div class="layout-header-language">
        <n-dropdown trigger="click" :options="langOptions" @select="handleLangSelect">
          <button
            type="button"
            class="layout-header-trigger layout-header-text-btn"
            aria-label="切换界面语言"
          >
            <span class="language-label-long">{{ locale === 'zh-CN' ? '简体中文' : 'English' }}</span>
            <span class="language-label-short">{{ locale === 'zh-CN' ? '中' : 'EN' }}</span>
          </button>
        </n-dropdown>
      </div>

      <!-- 退出登录 -->
      <button
        type="button"
        class="layout-header-trigger layout-header-text-btn"
        :aria-label="t('login.logout')"
        @click="doLogout"
      >
        <span class="logout-button-content">
          <n-icon size="15"><LogoutOutlined /></n-icon>
          <span class="logout-label">{{ t('login.logout') }}</span>
        </span>
      </button>
    </div>
  </div>
  <ProjectSetting ref="drawerSetting" />
</template>

<script lang="ts">
  import {
    defineComponent,
    reactive,
    toRefs,
    ref,
    computed,
    unref,
    onMounted,
    onBeforeUnmount,
  } from 'vue'
  import { useRouter, useRoute } from 'vue-router'
  import components from './components'
  import { NDialogProvider, useDialog, useMessage } from 'naive-ui'
  import { TABS_ROUTES } from '@/store/mutation-types'
  import { useUserStore } from '@/store/modules/user'
  import { useDesignSettingStore } from '@/store/modules/designSetting'
  import ProjectSetting from './ProjectSetting.vue'
  import { AsideMenu } from '@/layout/components/Menu'
  import { useProjectSetting } from '@/hooks/setting/useProjectSetting'
  import { websiteConfig } from '@/config/website.config'
  import { t, type Locale } from '@/locales'
  import { useLocale } from '@/hooks/useLocale'
  import { useAsyncRouteStore } from '@/store/modules/asyncRoute'
  import { MoonOutline, SunnyOutline } from '@vicons/ionicons5'

  export default defineComponent({
    name: 'PageHeader',
    components: {
      ...components,
      NDialogProvider,
      ProjectSetting,
      AsideMenu,
      MoonOutline,
      SunnyOutline,
    },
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
      const designStore = useDesignSettingStore()
      const message = useMessage()
      const dialog = useDialog()
      const { navMode, navTheme, headerSetting, menuSetting, crumbsSetting } = useProjectSetting()
      const { locale, changeLocale } = useLocale()

      const drawerSetting = ref()
      const asyncRouteStore = useAsyncRouteStore()
      const searchKeyword = ref('')
      const searchWrapRef = ref<HTMLElement | null>(null)

      function handleGlobalSearchShortcut(event: KeyboardEvent) {
        const target = event.target as HTMLElement | null
        const isEditable =
          target &&
          (target.tagName === 'INPUT' ||
            target.tagName === 'TEXTAREA' ||
            target.isContentEditable)
        const isCmdK = (event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'k'
        const isSlash =
          event.key === '/' && !event.metaKey && !event.ctrlKey && !event.altKey && !isEditable
        if (!isCmdK && !isSlash) return
        const inputEl = searchWrapRef.value?.querySelector('input')
        if (!inputEl) return
        event.preventDefault()
        inputEl.focus()
        inputEl.select()
      }

      onMounted(() => {
        window.addEventListener('keydown', handleGlobalSearchShortcut)
      })

      onBeforeUnmount(() => {
        window.removeEventListener('keydown', handleGlobalSearchShortcut)
      })

      const isDark = computed(() => designStore.darkTheme)
      function toggleTheme() {
        designStore.toggleDarkTheme()
      }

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

      const state = reactive({
        navMode,
        navTheme,
        headerSetting,
        crumbsSetting,
      })

      const mixMenu = computed(() => unref(menuSetting).mixMenu)
      const getMenuLocation = computed(() => 'header')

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
          if (item.children && item.children.length > 0) {
            currentMenu.children = generator(item.children, currentMenu)
          }
          return currentMenu
        })
      }

      const breadcrumbList = computed(() => {
        const list = generator(route.matched).filter((item: any) => item.meta?.title)
        const deduped = list.filter((item: any, index: number) => {
          if (index === 0) return true
          return t(item.meta.title) !== t(list[index - 1].meta.title)
        })
        return deduped.map((item: any) => {
          const itemTitle = t(item.meta.title)
          const distinctChildren = (item.children || []).filter(
            (child: any) =>
              !child.meta?.hidden && child.meta?.title && t(child.meta.title) !== itemTitle
          )
          return {
            ...item,
            children: distinctChildren,
          }
        })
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

      const reloadPage = () => {
        router.push({
          path: '/redirect' + unref(route).fullPath,
        })
      }

      const doLogout = () => {
        dialog.info({
          title: t('common.tip'),
          content: t('login.logoutConfirmContent'),
          positiveText: t('common.positiveText'),
          negativeText: t('common.negativeText'),
          onPositiveClick: () => {
            userStore.logout().then(() => {
              message.success(t('login.logoutSuccess'))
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

      const langOptions = [
        { label: '简体中文', key: 'zh-CN' },
        { label: 'English', key: 'en-US' },
      ]

      const handleLangSelect = (key: string) => {
        changeLocale(key as Locale)
      }

      function handleMenuCollapsed() {
        emit('update:collapsed', !props.collapsed)
      }

      return {
        ...toRefs(state),
        doLogout,
        route,
        dropdownSelect,
        breadcrumbList,
        currentPageTitle,
        reloadPage,
        drawerSetting,
        getMenuLocation,
        mixMenu,
        websiteConfig,
        handleMenuCollapsed,
        langOptions,
        handleLangSelect,
        searchKeyword,
        searchWrapRef,
        searchOptions,
        handleSearchSelect,
        isDark,
        toggleTheme,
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
    padding: 0 24px 0 16px;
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
      gap: 4px;

      .logo {
        display: flex;
        align-items: center;
        justify-content: center;
        height: 52px;
        line-height: 52px;
        overflow: hidden;
        white-space: nowrap;
        padding-left: 8px;

        img {
          width: 26px;
          height: 26px;
          margin-right: 10px;
        }

        .title {
          margin-bottom: 0;
        }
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
          color: var(--zhimesh-border-strong);
        }
      }
    }

    &-sep {
      width: 1px;
      height: 16px;
      margin: 0 8px 0 4px;
      background: var(--zhimesh-border);
    }

    &-right {
      display: flex;
      flex: none;
      align-items: center;
      gap: 4px;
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
      color: var(--zhimesh-text-2);
      background: transparent;
      font: inherit;
      cursor: pointer;
      transition: color 0.15s ease, background-color 0.15s ease;

      .n-icon {
        display: flex;
        align-items: center;
        color: inherit;
      }

      &:hover {
        color: var(--zhimesh-text);
        background: var(--zhimesh-hover);
      }
    }

    &-text-btn {
      width: auto;
      height: 32px;
      border: 0;
      border-radius: 8px;
      padding: 0 10px;
      font-size: 13px;
      font-weight: 500;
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
      width: 224px;
      margin-right: 4px;

      &-icon {
        position: absolute;
        top: 50%;
        left: 11px;
        z-index: 1;
        display: flex;
        color: var(--zhimesh-text-2);
        pointer-events: none;
        transform: translateY(-50%);
      }

      &-kbd {
        position: absolute;
        top: 50%;
        right: 9px;
        z-index: 1;
        display: inline-flex;
        min-width: 18px;
        height: 18px;
        padding: 0 5px;
        align-items: center;
        justify-content: center;
        border: 1px solid var(--zhimesh-border-strong);
        border-radius: 5px;
        color: var(--zhimesh-text-2);
        background: var(--zhimesh-surface);
        font-family: var(--zhimesh-mono);
        font-size: 11px;
        line-height: 1;
        pointer-events: none;
        transform: translateY(-50%);
      }

      :deep(.n-input__input-el),
      :deep(.n-input__placeholder) {
        padding-left: 24px;
        padding-right: 22px;
      }

      :deep(.n-input) {
        height: 32px;
        border-radius: 8px;
        background: var(--zhimesh-surface-2);
        --n-border: 1px solid transparent;
        --n-border-hover: 1px solid var(--zhimesh-border-strong);
        --n-color-focus: var(--zhimesh-surface);
        --n-placeholder-color: var(--zhimesh-text-2);
        font-size: 13px;
      }
    }

    .language-label-short {
      display: none;
    }

    .logout-button-content {
      display: inline-flex;
      align-items: center;
      gap: 6px;
      line-height: 1;
    }

    &-mobile-context {
      display: none;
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

      &-sep,
      .n-breadcrumb,
      &-reload,
      &-search {
        display: none;
      }

      &-mobile-context {
        display: block;
        min-width: 0;
        overflow: hidden;
        flex: 1;
        margin-left: 4px;
        color: var(--zhimesh-text);
        font-size: 15.5px;
        font-weight: 600;
        line-height: 1.25;
        text-overflow: ellipsis;
        white-space: nowrap;
      }

      &-right {
        gap: 2px;
      }

      &-trigger,
      &-text-btn {
        width: 40px;
        height: 40px;
        padding: 0;
        border-radius: 8px;
      }

      .language-label-long,
      .logout-label {
        display: none;
      }

      .language-label-short {
        display: inline;
      }
    }
  }
</style>
