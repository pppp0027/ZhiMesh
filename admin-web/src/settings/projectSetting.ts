const setting = {
  // 导航模式 vertical 左侧菜单模式 horizontal 顶部菜单模式
  navMode: 'vertical',
  // 导航风格 light 浅灰极简侧边栏（随深色主题自动切换至纯石墨黑曜石）
  navTheme: 'light',
  // 是否处于移动端模式
  isMobile: false,
  // 顶部
  headerSetting: {
    // 背景色
    bgColor: 'var(--zhimesh-surface)',
    // 固定顶部
    fixed: true,
    // 显示重载按钮
    isReload: true,
  },
  // 页脚
  showFooter: false,
  // 多标签
  multiTabsSetting: {
    // 背景色
    bgColor: 'var(--zhimesh-surface-2)',
    // 是否显示
    show: false,
    // 固定多标签
    fixed: false,
  },
  // 菜单
  menuSetting: {
    // 最小宽度
    minMenuWidth: 64,
    // 菜单宽度
    menuWidth: 228,
    // 固定菜单
    fixed: true,
    // 分割菜单
    mixMenu: false,
    // 触发移动端侧边栏的宽度
    mobileWidth: 800,
    // 折叠菜单
    collapsed: false,
  },
  // 面包屑
  crumbsSetting: {
    // 是否显示
    show: true,
    // 显示图标
    showIcon: false,
  },
  // 菜单权限模式 FIXED 前端固定路由 BACK 动态获取
  permissionMode: 'FIXED',
  // 是否开启路由动画
  isPageAnimate: true,
  // 路由动画类型
  pageAnimateType: 'fade',
}
export default setting
