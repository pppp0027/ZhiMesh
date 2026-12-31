import { defineStore } from 'pinia'
import { store } from '@/store'
import designSetting from '@/settings/designSetting'

const DARK_THEME_STORAGE_KEY = 'zhimesh_admin_dark_theme'

function readInitialDarkTheme(fallback: boolean): boolean {
  try {
    const saved = window.localStorage.getItem(DARK_THEME_STORAGE_KEY)
    if (saved === 'true') return true
    if (saved === 'false') return false
  } catch {
    // Ignore storage read issues in restricted environments.
  }
  return fallback
}

const { darkTheme, appTheme, appThemeList } = designSetting

interface DesignSettingState {
  darkTheme: boolean
  appTheme: string
  appThemeList: string[]
}

export const useDesignSettingStore = defineStore({
  id: 'app-design-setting',
  state: (): DesignSettingState => ({
    darkTheme: readInitialDarkTheme(darkTheme),
    appTheme,
    appThemeList,
  }),
  getters: {
    getDarkTheme(): boolean {
      return this.darkTheme
    },
    getAppTheme(): string {
      return this.appTheme
    },
    getAppThemeList(): string[] {
      return this.appThemeList
    },
  },
  actions: {
    setDarkTheme(value: boolean) {
      this.darkTheme = value
      try {
        window.localStorage.setItem(DARK_THEME_STORAGE_KEY, String(value))
      } catch {
        // Ignore storage write issues in restricted environments.
      }
    },
    toggleDarkTheme() {
      this.setDarkTheme(!this.darkTheme)
    },
  },
})

// Need to be used outside the setup
export function useDesignSetting() {
  return useDesignSettingStore(store)
}
