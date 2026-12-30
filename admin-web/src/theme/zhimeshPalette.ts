export const zhimeshWhite = '#ffffff'

/**
 * ZhiMesh 设计令牌（与 frontend-prototype.html 定稿一致）。
 * 亮色主色 #2f5d8a / hover #274e74 / pressed #1e4061；
 * 暗色主色 #7aa8cf / hover #93bcdc / pressed #a9cbe6（主色底上用深字）。
 * appTheme 仍可由主题设置驱动：选回默认蓝时用原型精确值，
 * 选其他预设色时按该色派生 hover/pressed 并保证白字对比度。
 */
export const zhimeshDefaultPrimary = '#2f5d8a'

function normalizeHex(color: string) {
  const value = color.replace('#', '')
  return /^[\da-f]{6}$/i.test(value) ? `#${value.toLowerCase()}` : zhimeshDefaultPrimary
}

function shadeHex(color: string, factor: number) {
  const normalized = normalizeHex(color)
  const channels = [1, 3, 5].map((index) =>
    Math.max(
      0,
      Math.min(255, Math.round(parseInt(normalized.slice(index, index + 2), 16) * factor))
    )
  )
  return `#${channels.map((channel) => channel.toString(16).padStart(2, '0')).join('')}`
}

function luminance(color: string) {
  const normalized = normalizeHex(color)
  const channels = [1, 3, 5].map((index) => {
    const value = parseInt(normalized.slice(index, index + 2), 16) / 255
    return value <= 0.03928 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4
  })
  return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2]
}

function withWhiteAaContrast(color: string) {
  let candidate = normalizeHex(color)
  for (let index = 0; index < 8 && 1.05 / (luminance(candidate) + 0.05) < 4.5; index += 1) {
    candidate = shadeHex(candidate, 0.92)
  }
  return candidate
}

export function createZhiMeshPalette(appTheme: string, isDark: boolean) {
  const normalizedTheme = normalizeHex(appTheme)
  const isDefaultPrimary = normalizedTheme === zhimeshDefaultPrimary
  const lightPrimary = isDefaultPrimary
    ? zhimeshDefaultPrimary
    : withWhiteAaContrast(normalizedTheme)
  const lightPrimaryHover = isDefaultPrimary ? '#274e74' : shadeHex(lightPrimary, 0.86)
  const lightPrimaryPressed = isDefaultPrimary ? '#1e4061' : shadeHex(lightPrimary, 0.74)

  const primary = isDark ? '#7aa8cf' : lightPrimary
  const primaryHover = isDark ? '#93bcdc' : lightPrimaryHover
  const primaryPressed = isDark ? '#a9cbe6' : lightPrimaryPressed

  return {
    // 主色（component* 为文字/图标用，control* 为实底控件用，现统一为原型主色）
    primary,
    primaryHover,
    primaryPressed,
    primarySoft: isDark ? '#1d2f42' : '#eaf1f8',
    primarySoftHover: isDark ? '#24394f' : '#dfeaf4',
    onPrimary: isDark ? '#0e1a26' : zhimeshWhite,
    componentPrimary: primary,
    componentPrimaryHover: primaryHover,
    componentPrimaryPressed: primaryPressed,
    controlPrimary: primary,
    controlPrimaryHover: primaryHover,
    controlPrimaryPressed: primaryPressed,

    // 表面与背景（管理端）
    pageBg: isDark ? '#0e141b' : '#f5f6f8',
    surface: isDark ? '#171f28' : '#ffffff',
    surface2: isDark ? '#1a242f' : '#f0f2f5',
    surface3: isDark ? '#212d3a' : '#e8ecf0',
    hover: isDark ? '#1d2835' : '#f2f5f8',
    rowHover: isDark ? '#1a2530' : '#f7f9fb',
    codeBg: isDark ? '#131c25' : '#f4f6f8',

    // 边框与文字
    border: isDark ? '#26313d' : '#e3e7ec',
    borderStrong: isDark ? '#323f4d' : '#d3dae2',
    text: isDark ? '#e6edf3' : '#1a2330',
    text2: isDark ? '#a3b2c0' : '#5a6a7a',
    text3: isDark ? '#75879a' : '#8a99a8',
    placeholder: isDark ? '#5d6f81' : '#a8b5c2',

    // 管理端侧边栏（深蓝灰实色，选中态恒为亮色主色底 + 白字）
    adminSide: isDark ? '#0c131a' : '#16222e',
    adminSideText: isDark ? '#8fa2b4' : '#9fb0c0',
    adminSideHover: isDark ? '#16222e' : '#1e2e3e',
    adminSideActive: '#2f5d8a',
    adminSideActiveText: zhimeshWhite,

    // 语义色与浅底
    success: isDark ? '#4cc38a' : '#1e9e6a',
    successBg: isDark ? '#17352a' : '#e8f7f0',
    warning: isDark ? '#e0a44a' : '#b97a14',
    warningBg: isDark ? '#382c17' : '#fdf3e3',
    danger: isDark ? '#f0778a' : '#d63a4e',
    dangerBg: isDark ? '#3d222a' : '#fdeef0',
    infoBg: isDark ? '#1d2f42' : '#eaf1f8',

    // 信息色（与主色同源，保留旧字段名兼容既有引用）
    infoSolid: primary,
    infoSolidHover: primaryHover,
    infoSolidPressed: primaryPressed,
    infoSurface: isDark ? '#1d2f42' : '#eaf1f8',
    infoSurfaceHover: isDark ? '#24394f' : '#dfeaf4',
    infoText: primary,
    infoContent: isDark ? '#a3b2c0' : '#5a6a7a',
    infoBorder: isDark ? '#2c4258' : '#c9d9e8',

    // 危险色（实底按钮需保证白字对比度，故 solid 比语义文字色深一档）
    dangerText: isDark ? '#f0778a' : '#d63a4e',
    dangerTextHover: isDark ? '#f58fa0' : '#c22f43',
    dangerTextPressed: isDark ? '#f9a9b6' : '#a82639',
    dangerSolid: isDark ? '#c24357' : '#c22f43',
    dangerSolidHover: isDark ? '#d6536a' : '#a82639',
    dangerSolidPressed: isDark ? '#a8364a' : '#8f1f30',
  }
}

/**
 * 精致化统一规范（第三轮）：单一事实源，App.vue 与 discrete API 共用。
 * 弹窗三档宽 480/640/800、圆角 14、标题 16/600、内边距 24、遮罩固定值；
 * 下拉/浮层圆角 10、菜单项高 36；按钮/输入圆角 6、卡片 8–10；
 * 阴影只两档（轻 0 1px 3px / 重 0 8px 24px），字重只 400/500/600。
 */
export const zhimeshModalWidths = { small: 480, medium: 640, large: 800 } as const
export const zhimeshMaskColor = 'rgba(15, 23, 32, 0.45)'
export const zhimeshShadowLight = '0 1px 3px rgba(20, 35, 55, 0.08)'
export const zhimeshShadowHeavy = '0 8px 24px rgba(20, 35, 55, 0.12)'
export const zhimeshShadowHeavyDark = '0 8px 24px rgba(0, 0, 0, 0.45)'

export function createZhiMeshDialogOverrides(isDark: boolean) {
  return {
    borderRadius: '14px',
    fontSize: '14px',
    lineHeight: '1.6',
    titleFontSize: '16px',
    titleFontWeight: '600',
    padding: '24px',
    iconSize: '22px',
    iconColorError: isDark ? '#f0778a' : '#d63a4e',
    iconColorWarning: isDark ? '#e0a44a' : '#b97a14',
    iconColorSuccess: isDark ? '#4cc38a' : '#1e9e6a',
    iconColorInfo: isDark ? '#7aa8cf' : '#2f5d8a',
    contentMargin: '12px 0 24px',
    actionSpace: '8px',
    closeSize: '28px',
    closeIconSize: '18px',
    closeBorderRadius: '6px',
    closeMargin: '16px 16px 0 0',
  }
}

/** 下拉 / Popover / 抽屉 / Message / Notification 浮层统一（App 与 discrete 共用）。 */
export function createZhiMeshOverlayOverrides(
  palette: ReturnType<typeof createZhiMeshPalette>,
  isDark: boolean
) {
  const heavy = isDark ? zhimeshShadowHeavyDark : zhimeshShadowHeavy
  return {
    Dropdown: {
      borderRadius: '10px',
      fontSizeSmall: '13px',
      fontSizeMedium: '14px',
      fontSizeLarge: '14px',
      optionHeightSmall: '32px',
      optionHeightMedium: '36px',
      optionHeightLarge: '36px',
      color: palette.surface,
      dividerColor: palette.border,
      optionTextColor: palette.text,
      optionTextColorHover: palette.text,
      optionTextColorActive: palette.primary,
      optionTextColorChildActive: palette.primary,
      optionColorHover: palette.hover,
      optionColorActive: palette.primarySoft,
      optionColorActivePending: palette.primarySoftHover,
      padding: '6px',
      groupHeaderTextColor: palette.text3,
      prefixColor: palette.text3,
      suffixColor: palette.text3,
      peers: {
        Popover: {
          borderRadius: '10px',
          color: palette.surface,
          textColor: palette.text,
          dividerColor: palette.border,
          boxShadow: heavy,
          padding: '6px',
        },
      },
    },
    Popover: {
      borderRadius: '10px',
      fontSize: '14px',
      color: palette.surface,
      textColor: palette.text,
      dividerColor: palette.border,
      boxShadow: heavy,
      padding: '12px',
    },
    Drawer: {
      borderRadius: '14px',
      color: palette.surface,
      textColor: palette.text,
      titleTextColor: palette.text,
      titleFontSize: '16px',
      titleFontWeight: '600',
      headerPadding: '20px 24px 16px',
      bodyPadding: '20px 24px 24px',
      footerPadding: '16px 24px 20px',
      headerBorderBottom: `1px solid ${palette.border}`,
      footerBorderTop: `1px solid ${palette.border}`,
      boxShadow: heavy,
      lineHeight: '1.6',
      closeSize: '28px',
      closeIconSize: '18px',
      closeBorderRadius: '6px',
      closeIconColor: palette.text3,
      closeIconColorHover: palette.text2,
      closeIconColorPressed: palette.text,
      closeColorHover: palette.hover,
      closeColorPressed: palette.surface2,
    },
    Message: {
      borderRadius: '10px',
      fontSize: '14px',
      lineHeight: '1.6',
      padding: '10px 14px',
      color: palette.surface,
      colorInfo: palette.surface,
      colorSuccess: palette.surface,
      colorWarning: palette.surface,
      colorError: palette.surface,
      colorLoading: palette.surface,
      textColor: palette.text,
      textColorInfo: palette.text,
      textColorSuccess: palette.text,
      textColorWarning: palette.text,
      textColorError: palette.text,
      textColorLoading: palette.text,
      boxShadow: heavy,
      boxShadowInfo: heavy,
      boxShadowSuccess: heavy,
      boxShadowWarning: heavy,
      boxShadowError: heavy,
      boxShadowLoading: heavy,
      closeBorderRadius: '6px',
      closeIconColor: palette.text3,
      closeIconColorHover: palette.text2,
      closeIconColorPressed: palette.text,
      closeColorHover: palette.hover,
      closeColorPressed: palette.surface2,
    },
    Notification: {
      borderRadius: '10px',
      fontSize: '14px',
      lineHeight: '1.6',
      titleFontSize: '15px',
      padding: '16px 20px',
      headerFontWeight: '600',
      color: palette.surface,
      textColor: palette.text2,
      headerTextColor: palette.text,
      descriptionTextColor: palette.text3,
      boxShadow: heavy,
      closeBorderRadius: '6px',
      closeIconColor: palette.text3,
      closeIconColorHover: palette.text2,
      closeIconColorPressed: palette.text,
      closeColorHover: palette.hover,
      closeColorPressed: palette.surface2,
    },
  }
}
