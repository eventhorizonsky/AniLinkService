import { ref, computed } from 'vue'

// 模块级单例：token / userInfo 为响应式状态，所有组件共享同一份，
// 避免各处直接读 localStorage 导致登录/登出后 UI 不更新（此前依赖 location.reload()）。
const TOKEN_KEY = 'token'
const REFRESH_TOKEN_KEY = 'refreshToken'
const TOKEN_NAME_KEY = 'tokenName'
const USER_INFO_KEY = 'userInfo'
const REMEMBER_ME_KEY = 'rememberMe'

function readUserInfo() {
  try {
    const raw = localStorage.getItem(USER_INFO_KEY)
    return raw ? JSON.parse(raw) : null
  } catch (e) {
    return null
  }
}

const token = ref(localStorage.getItem(TOKEN_KEY) || '')
const refreshToken = ref(localStorage.getItem(REFRESH_TOKEN_KEY) || '')
const tokenName = ref(localStorage.getItem(TOKEN_NAME_KEY) || '')
const userInfo = ref(readUserInfo())

export function useAuth() {
  const isLoggedIn = computed(() => !!token.value && !!userInfo.value)

  function setToken(value) {
    token.value = value || ''
    if (value) {
      localStorage.setItem(TOKEN_KEY, value)
    } else {
      localStorage.removeItem(TOKEN_KEY)
    }
  }

  function setRefreshToken(value) {
    refreshToken.value = value || ''
    if (value) {
      localStorage.setItem(REFRESH_TOKEN_KEY, value)
    } else {
      localStorage.removeItem(REFRESH_TOKEN_KEY)
    }
  }

  function setTokenName(value) {
    tokenName.value = value || ''
    if (value) {
      localStorage.setItem(TOKEN_NAME_KEY, value)
    } else {
      localStorage.removeItem(TOKEN_NAME_KEY)
    }
  }

  /**
   * 统一接收登录/刷新接口返回的令牌信息。
   * 兼容旧服务端：没有 refreshToken 字段时清空本地已存的 refresh token，避免误用旧值。
   */
  function setAuthTokens(data) {
    if (!data || typeof data !== 'object') return
    if (typeof data.tokenName === 'string' && data.tokenName.trim()) {
      setTokenName(data.tokenName.trim())
    }
    if (typeof data.tokenValue === 'string') {
      setToken(data.tokenValue)
    }
    if (Object.prototype.hasOwnProperty.call(data, 'refreshToken')) {
      setRefreshToken(typeof data.refreshToken === 'string' ? data.refreshToken : '')
    }
  }

  function setUserInfo(value) {
    userInfo.value = value
    if (value) {
      localStorage.setItem(USER_INFO_KEY, JSON.stringify(value))
    } else {
      localStorage.removeItem(USER_INFO_KEY)
    }
  }

  function clearAuth() {
    setToken('')
    setRefreshToken('')
    setTokenName('')
    setUserInfo(null)
    localStorage.removeItem(REMEMBER_ME_KEY)
  }

  return {
    token,
    refreshToken,
    tokenName,
    userInfo,
    isLoggedIn,
    setToken,
    setRefreshToken,
    setTokenName,
    setAuthTokens,
    setUserInfo,
    clearAuth
  }
}
