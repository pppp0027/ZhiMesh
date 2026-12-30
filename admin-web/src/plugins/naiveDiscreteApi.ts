import * as NaiveUI from 'naive-ui'
import { computed } from 'vue'
import { useDesignSetting } from '@/store/modules/designSetting'
import {
  createZhiMeshDialogOverrides,
  createZhiMeshOverlayOverrides,
  createZhiMeshPalette,
  zhimeshShadowHeavy,
  zhimeshShadowHeavyDark,
  zhimeshShadowLight,
} from '@/theme/zhimeshPalette'

/**
 * 挂载 Naive-ui 脱离上下文的 API
 * 如果你想在 setup 外使用 useDialog、useMessage、useNotification、useLoadingBar，可以通过 createDiscreteApi 来构建对应的 API。
 * https://www.naiveui.com/zh-CN/dark/components/discrete
 */

export function setupNaiveDiscreteApi() {
  const designStore = useDesignSetting()

  const configProviderPropsRef = computed(() => {
    const isDark = designStore.darkTheme
    const palette = createZhiMeshPalette(designStore.appTheme, isDark)
    const {
      componentPrimary,
      componentPrimaryHover,
      componentPrimaryPressed,
      controlPrimary,
      controlPrimaryHover,
      controlPrimaryPressed,
      infoSolid,
      infoSolidHover,
      infoSolidPressed,
      infoText,
      dangerText,
      dangerTextHover,
      dangerTextPressed,
      dangerSolid,
      dangerSolidHover,
      dangerSolidPressed,
    } = palette
    return {
      theme: isDark ? NaiveUI.darkTheme : undefined,
      themeOverrides: {
        common: {
          primaryColor: componentPrimary,
          primaryColorHover: componentPrimaryHover,
          primaryColorPressed: componentPrimaryPressed,
          primaryColorSuppl: componentPrimary,
          infoColor: componentPrimary,
          infoColorHover: componentPrimaryHover,
          infoColorPressed: componentPrimaryPressed,
          infoColorSuppl: componentPrimary,
          errorColor: dangerText,
          errorColorHover: dangerTextHover,
          errorColorPressed: dangerTextPressed,
          errorColorSuppl: dangerText,
          successColor: palette.success,
          warningColor: palette.warning,
          textColor1: palette.text,
          textColor2: palette.text2,
          textColor3: palette.text3,
          borderColor: palette.border,
          borderRadius: '6px',
          borderRadiusSmall: '6px',
          fontSize: '14px',
          lineHeight: '1.6',
          fontWeight: '400',
          fontWeightStrong: '600',
          heightSmall: '32px',
          heightMedium: '36px',
          heightLarge: '40px',
          boxShadow1: zhimeshShadowLight,
          boxShadow2: isDark ? zhimeshShadowHeavyDark : zhimeshShadowHeavy,
          boxShadow3: isDark ? zhimeshShadowHeavyDark : zhimeshShadowHeavy,
          popoverBoxShadow: isDark ? zhimeshShadowHeavyDark : zhimeshShadowHeavy,
          bodyColor: palette.pageBg,
          cardColor: palette.surface,
          modalColor: palette.surface,
          popoverColor: palette.surface,
        },
        Button: {
          borderRadiusTiny: '6px',
          borderRadiusSmall: '6px',
          borderRadiusMedium: '6px',
          borderRadiusLarge: '6px',
          heightSmall: '32px',
          heightMedium: '36px',
          heightLarge: '40px',
          fontWeight: '500',
          color: palette.surface,
          colorHover: palette.hover,
          colorPressed: palette.surface2,
          textColor: palette.text,
          textColorHover: palette.text,
          textColorPressed: palette.text,
          border: `1px solid ${palette.border}`,
          borderHover: `1px solid ${palette.borderStrong}`,
          borderPressed: `1px solid ${palette.borderStrong}`,
          colorPrimary: controlPrimary,
          colorHoverPrimary: controlPrimaryHover,
          colorPressedPrimary: controlPrimaryPressed,
          colorFocusPrimary: controlPrimaryHover,
          colorDisabledPrimary: controlPrimary,
          textColorPrimary: palette.onPrimary,
          textColorHoverPrimary: palette.onPrimary,
          textColorPressedPrimary: palette.onPrimary,
          textColorFocusPrimary: palette.onPrimary,
          textColorDisabledPrimary: palette.onPrimary,
          textColorTextPrimary: componentPrimary,
          textColorTextHoverPrimary: componentPrimaryHover,
          textColorTextPressedPrimary: componentPrimaryPressed,
          textColorGhostPrimary: componentPrimary,
          textColorGhostHoverPrimary: componentPrimaryHover,
          textColorGhostPressedPrimary: componentPrimaryPressed,
          colorInfo: infoSolid,
          colorHoverInfo: infoSolidHover,
          colorPressedInfo: infoSolidPressed,
          colorFocusInfo: infoSolidHover,
          colorDisabledInfo: infoSolid,
          textColorInfo: palette.onPrimary,
          textColorHoverInfo: palette.onPrimary,
          textColorPressedInfo: palette.onPrimary,
          textColorFocusInfo: palette.onPrimary,
          textColorDisabledInfo: palette.onPrimary,
          textColorTextInfo: infoText,
          textColorGhostInfo: infoText,
          colorError: dangerSolid,
          colorHoverError: dangerSolidHover,
          colorPressedError: dangerSolidPressed,
          colorFocusError: dangerSolidHover,
          colorDisabledError: dangerSolid,
          textColorError: '#ffffff',
          textColorHoverError: '#ffffff',
          textColorPressedError: '#ffffff',
          textColorFocusError: '#ffffff',
          textColorDisabledError: '#ffffff',
          textColorTextError: dangerText,
          textColorTextHoverError: dangerTextHover,
          textColorTextPressedError: dangerTextPressed,
          textColorGhostError: dangerText,
          textColorGhostHoverError: dangerTextHover,
          textColorGhostPressedError: dangerTextPressed,
        },
        Dialog: createZhiMeshDialogOverrides(isDark),
        ...createZhiMeshOverlayOverrides(palette, isDark),
        LoadingBar: {
          colorLoading: controlPrimary,
        },
      },
    }
  })
  const { message, dialog, notification, loadingBar } = NaiveUI.createDiscreteApi(
    ['message', 'dialog', 'notification', 'loadingBar'],
    {
      configProviderProps: configProviderPropsRef,
    }
  )

  window['$message'] = message
  window['$dialog'] = dialog
  window['$notification'] = notification
  window['$loading'] = loadingBar
}
