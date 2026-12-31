<template>
  <div ref="menuWrapRef" class="menu-motion-wrap">
    <div
      v-if="mode === 'vertical'"
      class="menu-active-indicator"
      :class="{ 'is-ready': indicatorReady }"
      :style="indicatorStyle"
    ></div>
    <NMenu
      :options="menus"
      :render-label="renderMenuLabel"
      :inverted="false"
      :mode="mode"
      :collapsed="collapsed"
      :collapsed-width="64"
      :collapsed-icon-size="20"
      :indent="24"
      :expanded-keys="openKeys"
      :value="getSelectedKeys"
      @update:value="clickMenuItem"
      @update:expanded-keys="menuExpanded"
    />
  </div>
</template>

<script lang="ts">
  import {
    defineComponent,
    ref,
    onMounted,
    onBeforeUnmount,
    reactive,
    computed,
    watch,
    toRefs,
    unref,
    nextTick,
  } from 'vue'
  import { useRoute, useRouter } from 'vue-router'
  import { useAsyncRouteStore } from '@/store/modules/asyncRoute'
  import { generatorMenu, generatorMenuMix } from '@/utils'
  import { useProjectSettingStore } from '@/store/modules/projectSetting'
  import { useProjectSetting } from '@/hooks/setting/useProjectSetting'
  import { t } from '@/locales'
  import { useLocale } from '@/hooks/useLocale'

  export default defineComponent({
    name: 'AppMenu',
    components: {},
    props: {
      mode: {
        // 菜单模式
        type: String,
        default: 'vertical',
      },
      collapsed: {
        // 侧边栏菜单是否收起
        type: Boolean,
      },
      //位置
      location: {
        type: String,
        default: 'left',
      },
    },
    emits: ['update:collapsed', 'clickMenuItem'],
    setup(props, { emit }) {
      // 当前路由
      const currentRoute = useRoute()
      const router = useRouter()
      const asyncRouteStore = useAsyncRouteStore()
      const settingStore = useProjectSettingStore()
      const menus = ref<any[]>([])
      const selectedKeys = ref<string>(currentRoute.name as string)
      const headerMenuSelectKey = ref<string>('')
      const menuWrapRef = ref<HTMLElement | null>(null)
      const indicatorReady = ref(false)
      const indicatorStyle = ref<Record<string, string>>({ opacity: '0' })
      let resizeObserver: ResizeObserver | undefined
      let animationFrame = 0

      const { navMode } = useProjectSetting()
      const { locale } = useLocale()

      // 获取当前打开的子菜单
      const matched = currentRoute.matched

      const getOpenKeys = matched && matched.length ? matched.map((item) => item.name) : []

      const state = reactive({
        openKeys: getOpenKeys,
      })

      const inverted = computed(() => {
        return ['dark', 'header-dark'].includes(settingStore.navTheme)
      })

      const getSelectedKeys = computed(() => {
        let location = props.location
        return location === 'left' || (location === 'header' && unref(navMode) === 'horizontal')
          ? unref(selectedKeys)
          : unref(headerMenuSelectKey)
      })

      // 监听分割菜单
      watch(
        () => settingStore.menuSetting.mixMenu,
        () => {
          updateMenu()
          if (props.collapsed) {
            emit('update:collapsed', !props.collapsed)
          }
        }
      )

      // 监听菜单收缩状态
      // watch(
      //   () => props.collapsed,
      //   (newVal) => {
      //   }
      // );

      // 跟随页面路由变化，切换菜单选中状态
      watch(
        () => currentRoute.fullPath,
        () => {
          updateMenu()
          updateIndicator()
        }
      )

      watch(
        () => props.collapsed,
        () => {
          indicatorReady.value = false
          window.setTimeout(() => updateIndicator(true), 230)
        }
      )

      // 跟随语言切换更新菜单
      watch(locale, () => {
        updateMenu()
      })

      function updateSelectedKeys() {
        const matched = currentRoute.matched
        state.openKeys = matched.map((item) => item.name)
        const activeMenu: string = (currentRoute.meta?.activeMenu as string) || ''
        selectedKeys.value = activeMenu ? (activeMenu as string) : (currentRoute.name as string)
      }

      // 原型分组：总览 / AI 资源 / 系统。只重排菜单呈现，
      // 叶子 key 与路由不变；单子项已由 generatorMenu 扁平化，
      // 多子项（模型/角色/工作流/系统设置）保留子菜单，不丢入口。
      function groupMenus(list: any[]) {
        const groups: Array<{ labelKey: string; keys: string[] }> = [
          { labelKey: 'layout.menuOverview', keys: ['dashboard', 'dashboard_console'] },
          {
            labelKey: 'layout.menuAiResources',
            keys: ['AiModel', 'KnowledgeBase', 'KnowledgeBaseList', 'Workflow', 'Mcp', 'McpServers'],
          },
          {
            labelKey: 'layout.menuSystem',
            keys: ['User', 'UserList', 'Character', 'System'],
          },
        ]
        const byKey = new Map(list.map((item) => [item.key, item]))
        const used = new Set<string>()
        const grouped: any[] = []
        for (const group of groups) {
          const children = group.keys
            .filter((key) => byKey.has(key) && !used.has(key))
            .map((key) => {
              used.add(key)
              const item = byKey.get(key)
              // Dashboard 叶子标题与原型一致（原为「主控台」）
              return key === 'dashboard_console' ? { ...item, title: 'route.dashboard' } : item
            })
          if (children.length) {
            grouped.push({
              type: 'group',
              key: `group-${group.labelKey}`,
              label: t(group.labelKey),
              title: t(group.labelKey),
              children,
            })
          }
        }
        // 未归入三组的顶级项原样保留在末尾，避免新增路由被吞掉
        grouped.push(...list.filter((item) => !used.has(item.key)))
        return grouped
      }

      function updateMenu() {
        if (!settingStore.menuSetting.mixMenu) {
          const generated = generatorMenu(asyncRouteStore.getMenus)
          menus.value =
            props.mode === 'vertical' && props.location === 'left'
              ? groupMenus(generated)
              : generated
        } else {
          //混合菜单
          const firstRouteName: string = (currentRoute.matched[0].name as string) || ''
          menus.value = generatorMenuMix(asyncRouteStore.getMenus, firstRouteName, props.location)
          const activeMenu: string = currentRoute?.matched[0].meta?.activeMenu as string
          headerMenuSelectKey.value = (activeMenu ? activeMenu : firstRouteName) || ''
        }
        updateSelectedKeys()
      }

      // 点击菜单
      function clickMenuItem(key: string) {
        if (/http(s)?:/.test(key)) {
          window.open(key)
        } else {
          router.push({ name: key })
        }
        emit('clickMenuItem' as any, key)
      }

      //展开菜单
      function menuExpanded(openKeys: string[]) {
        if (!openKeys) return
        const latestOpenKey = openKeys.find((key) => state.openKeys.indexOf(key) === -1)
        const isExistChildren = findChildrenLen(latestOpenKey as string)
        state.openKeys = isExistChildren ? (latestOpenKey ? [latestOpenKey] : []) : openKeys
        window.setTimeout(() => updateIndicator(), 260)
      }

      function updateIndicator(initial = false) {
        if (props.mode !== 'vertical') return
        nextTick(() => {
          cancelAnimationFrame(animationFrame)
          animationFrame = requestAnimationFrame(() => {
            const wrap = menuWrapRef.value
            const selected = wrap?.querySelector<HTMLElement>('.n-menu-item-content--selected')
            if (!wrap || !selected) {
              indicatorStyle.value = { opacity: '0' }
              return
            }
            const wrapRect = wrap.getBoundingClientRect()
            const selectedRect = selected.getBoundingClientRect()
            indicatorStyle.value = {
              opacity: '1',
              width: `${selectedRect.width}px`,
              height: `${selectedRect.height}px`,
              transform: `translate3d(${selectedRect.left - wrapRect.left}px, ${
                selectedRect.top - wrapRect.top
              }px, 0)`,
            }
            if (initial) {
              requestAnimationFrame(() => {
                indicatorReady.value = true
              })
            } else {
              indicatorReady.value = true
            }
          })
        })
      }

      //查找是否存在子路由
      function findChildrenLen(key: string) {
        if (!key) return false
        const subRouteChildren: string[] = []
        for (const { children, key } of unref(menus)) {
          if (children && children.length) {
            subRouteChildren.push(key as string)
          }
        }
        return subRouteChildren.includes(key)
      }

      onMounted(() => {
        updateMenu()
        updateIndicator(true)
        if (menuWrapRef.value && 'ResizeObserver' in window) {
          resizeObserver = new ResizeObserver(() => updateIndicator())
          resizeObserver.observe(menuWrapRef.value)
        }
      })

      onBeforeUnmount(() => {
        cancelAnimationFrame(animationFrame)
        resizeObserver?.disconnect()
      })

      function renderMenuLabel(option: any) {
        return option.type === 'group' ? option.label : t(option.title)
      }

      return {
        ...toRefs(state),
        inverted,
        menus,
        selectedKeys,
        headerMenuSelectKey,
        getSelectedKeys,
        clickMenuItem,
        menuExpanded,
        renderMenuLabel,
        menuWrapRef,
        indicatorReady,
        indicatorStyle,
      }
    },
  })
</script>
