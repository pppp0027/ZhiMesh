export const zhimeshWhite = '#ffffff'

/**
 * ZhiMesh 设计令牌（Crisp Alabaster & Architectural Monochrome Ink，与 DESIGN.md 及 user-web 同源）。
 * 浅色：纯白画布 #ffffff、极淡中性灰侧栏 #f7f7f8、建筑墨黑 #18181b、柔和激活底 #efeff1；
 * 暗色：纯石墨黑曜石 #0f0f11、侧栏 #141417、卡片面 #18181b、亮墨主色 #fafafa、激活底 #26262b；
 * 彩色仅保留给真实语义状态（成功绿 / 警示琥珀 / 危险红）。
 */
export const zhimeshDefaultPrimary = '#18181b'

function normalizeHex(color: string) {
  const value = (color || '').replace('#', '')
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
  const isDefaultPrimary = normalizedTheme === zhimeshDefaultPrimary || normalizedTheme === '#2f5d8a'
  const lightPrimary = isDefaultPrimary
    ? zhimeshDefaultPrimary
    : withWhiteAaContrast(normalizedTheme)
  const lightPrimaryHover = isDefaultPrimary ? '#27272a' : shadeHex(lightPrimary, 0.86)
  const lightPrimaryPressed = isDefaultPrimary ? '#09090b' : shadeHex(lightPrimary, 0.74)

  const primary = isDark ? '#fafafa' : lightPrimary
  const primaryHover = isDark ? '#e4e4e7' : lightPrimaryHover
  const primaryPressed = isDark ? '#d4d4d8' : lightPrimaryPressed

  return {
    primary,
    primaryHover,
    primaryPressed,
    primarySoft: isDark ? '#26262b' : '#efeff1',
    primarySoftHover: isDark ? '#303036' : '#e4e4e7',
    onPrimary: isDark ? '#0f0f11' : zhimeshWhite,
    componentPrimary: primary,
    componentPrimaryHover: primaryHover,
    componentPrimaryPressed: primaryPressed,
    controlPrimary: primary,
    controlPrimaryHover: primaryHover,
    controlPrimaryPressed: primaryPressed,

    // 分层中性表面（纯白画布 + 极淡灰侧栏 / 纯石墨黑曜石）
    pageBg: isDark ? '#0f0f11' : '#ffffff',
    surface: isDark ? '#18181b' : '#ffffff',
    surface2: isDark ? '#202024' : '#f4f4f5',
    surface3: isDark ? '#2a2a30' : '#ebebee',
    hover: isDark ? '#232328' : '#f4f4f5',
    rowHover: isDark ? '#1c1c20' : '#fafafa',
    codeBg: isDark ? '#131316' : '#f8f8fa',

    // 细描边与墨色字阶（AA >= 4.5:1）
    border: isDark ? '#27272c' : '#e6e6e9',
    borderStrong: isDark ? '#383840' : '#d4d4d8',
    text: isDark ? '#f4f4f6' : '#111113',
    text2: isDark ? '#a1a1aa' : '#52525b',
    text3: isDark ? '#8b8b95' : '#71717a',
    placeholder: isDark ? '#7e7e88' : '#76767f',

    // 管理端侧边栏（与 user-web 同源：浅色 #f7f7f8，深色 #141417）
    adminSide: isDark ? '#141417' : '#f7f7f8',
    adminSideText: isDark ? '#a1a1aa' : '#52525b',
    adminSideHover: isDark ? '#232328' : '#ebebee',
    adminSideActive: isDark ? '#26262b' : '#efeff1',
    adminSideActiveText: isDark ? '#fafafa' : '#111113',

    // 语义色（仅用于真实状态提示）
    success: isDark ? '#4ade80' : '#15803d',
    successBg: isDark ? '#14291e' : '#eef7f1',
    warning: isDark ? '#fbbf24' : '#b45309',
    warningBg: isDark ? '#2b2112' : '#fef6e7',
    danger: isDark ? '#f87171' : '#dc2626',
    dangerBg: isDark ? '#2f171a' : '#fef0f0',
    infoBg: isDark ? '#232328' : '#f4f4f5',

    // 信息色与中性次级面
    infoSolid: primary,
    infoSolidHover: primaryHover,
    infoSolidPressed: primaryPressed,
    infoSurface: isDark ? '#232328' : '#f4f4f5',
    infoSurfaceHover: isDark ? '#2d2d34' : '#e8e8ec',
    infoText: isDark ? '#e4e4e7' : '#27272a',
    infoContent: isDark ? '#a1a1aa' : '#52525b',
    infoBorder: isDark ? '#36363e' : '#e4e4e7',

    // 危险实底按钮（保证白字对比度）
    dangerText: isDark ? '#f87171' : '#dc2626',
    dangerTextHover: isDark ? '#fca5a5' : '#b91c1c',
    dangerTextPressed: isDark ? '#fecaca' : '#991b1b',
    dangerSolid: '#dc2626',
    dangerSolidHover: isDark ? '#ef4444' : '#b91c1c',
    dangerSolidPressed: isDark ? '#b91c1c' : '#991b1b',

    // 焦点环与暗色开关激活轨道（避免白球撞白底）
    focusRing: isDark ? '0 0 0 3px rgba(250, 250, 250, 0.20)' : '0 0 0 3px rgba(24, 24, 27, 0.14)',
    switchActiveRail: isDark ? '#16a34a' : '#18181b',
  }
}

export const zhimeshFontSans =
  '"Inter", "PingFang SC", "Hiragino Sans GB", "Noto Sans SC", "Microsoft YaHei", -apple-system, BlinkMacSystemFont, sans-serif'
export const zhimeshFontMono =
  '"JetBrains Mono", "SF Mono", ui-monospace, SFMono-Regular, Menlo, Consolas, monospace'

export const zhimeshModalWidths = { small: 480, medium: 640, large: 800 } as const
export const zhimeshMaskColor = 'rgba(9, 9, 11, 0.40)'
export const zhimeshShadowLight = '0 1px 2px rgba(9, 9, 11, 0.04), 0 1px 3px rgba(9, 9, 11, 0.03)'
export const zhimeshShadowLightDark = '0 1px 3px rgba(0, 0, 0, 0.36)'
export const zhimeshShadowHeavy = '0 12px 32px rgba(9, 9, 11, 0.09), 0 2px 6px rgba(9, 9, 11, 0.04)'
export const zhimeshShadowHeavyDark = '0 16px 40px rgba(0, 0, 0, 0.58), 0 2px 8px rgba(0, 0, 0, 0.32)'

export function createZhiMeshDialogOverrides(isDark: boolean) {
  return {
    borderRadius: '16px',
    fontSize: '14px',
    lineHeight: '1.6',
    titleFontSize: '16px',
    titleFontWeight: '600',
    padding: '24px',
    iconSize: '22px',
    iconColorError: isDark ? '#f87171' : '#dc2626',
    iconColorWarning: isDark ? '#fbbf24' : '#b45309',
    iconColorSuccess: isDark ? '#4ade80' : '#15803d',
    iconColorInfo: isDark ? '#fafafa' : '#18181b',
    contentMargin: '12px 0 24px',
    actionSpace: '8px',
    closeSize: '28px',
    closeIconSize: '18px',
    closeBorderRadius: '8px',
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
      borderRadius: '12px',
      fontSizeSmall: '13px',
      fontSizeMedium: '13.5px',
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
      padding: '4px',
      groupHeaderTextColor: palette.text3,
      prefixColor: palette.text3,
      suffixColor: palette.text3,
      peers: {
        Popover: {
          borderRadius: '12px',
          color: palette.surface,
          textColor: palette.text,
          dividerColor: palette.border,
          boxShadow: heavy,
          padding: '4px',
        },
      },
    },
    Popover: {
      borderRadius: '12px',
      fontSize: '14px',
      color: palette.surface,
      textColor: palette.text,
      dividerColor: palette.border,
      boxShadow: heavy,
      padding: '12px 14px',
    },
    Drawer: {
      borderRadius: '16px',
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
      closeBorderRadius: '8px',
      closeIconColor: palette.text3,
      closeIconColorHover: palette.text,
      closeIconColorPressed: palette.text,
      closeColorHover: palette.hover,
      closeColorPressed: palette.surface3,
    },
    Message: {
      borderRadius: '12px',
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
      iconColorInfo: palette.primary,
      iconColorSuccess: palette.success,
      iconColorWarning: palette.warning,
      iconColorError: palette.danger,
      boxShadow: heavy,
      boxShadowInfo: heavy,
      boxShadowSuccess: heavy,
      boxShadowWarning: heavy,
      boxShadowError: heavy,
      boxShadowLoading: heavy,
      closeBorderRadius: '8px',
      closeIconColor: palette.text3,
      closeIconColorHover: palette.text,
      closeIconColorPressed: palette.text,
      closeColorHover: palette.hover,
      closeColorPressed: palette.surface3,
    },
    Notification: {
      borderRadius: '12px',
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
      closeBorderRadius: '8px',
      closeIconColor: palette.text3,
      closeIconColorHover: palette.text,
      closeIconColorPressed: palette.text,
      closeColorHover: palette.hover,
      closeColorPressed: palette.surface3,
    },
  }
}
