import axios from 'axios'
import { useAuth } from '../composables/useAuth'
import { refreshAuth } from '../api/auth'
import { showSessionExpiredDialog } from './ui-feedback'

let initialized = false
let sessionExpiredShown = false
let refreshPromise = null

// 业务成功码。后端约定 code === 200，历史接口存在 code === 0，统一在这里兼容。
export const SUCCESS_CODES = [200, 0]

/**
 * 判断响应体是否为业务成功。
 * 注意：无 code 字段的响应（如部分原始数据/流接口）视为成功。
 */
export const isBusinessSuccess = (body) =>
  body && typeof body === 'object' && !Array.isArray(body) &&
  typeof body.code === 'number' && SUCCESS_CODES.includes(body.code)

/**
 * 业务错误（HTTP 200 但 code 非成功码）。
 * 携带 code / msg / response，兼容既有 `error.response?.data?.msg` 读取方式。
 */
export class BusinessError extends Error {
  constructor(body, status = 200) {
    super(body?.msg || `请求失败（code=${body?.code}）`)
    this.name = 'BusinessError'
    this.code = body?.code
    this.msg = body?.msg
    this.response = { data: body, status }
  }
}

/**
 * 统一解包响应体：业务失败时抛出 BusinessError，
 * 成功时直接返回 body.data。供调用方省去重复的 `code === 200` 判断。
 */
export const unwrap = (body) => {
  if (!body || typeof body !== 'object' || Array.isArray(body) || typeof body.code !== 'number') {
    return body
  }
  if (!SUCCESS_CODES.includes(body.code)) {
    throw new BusinessError(body)
  }
  return body.data
}

export function setupHttpInterceptors() {
  if (initialized) {
    return
  }
  initialized = true

  const { token, refreshToken, tokenName, clearAuth, setAuthTokens } = useAuth()

  const announceSessionExpired = () => {
    // 多个并行请求同时失败时只弹一次对话框
    if (sessionExpiredShown) return
    sessionExpiredShown = true
    clearAuth()
    showSessionExpiredDialog('登录状态已过期，请重新登录。确认后将返回首页。')
    setTimeout(() => {
      sessionExpiredShown = false
    }, 2000)
  }

  // 单飞（single-flight）：并发 401 只触发一次 refresh，大家共享同一个结果。
  const refreshAccessToken = () => {
    if (refreshPromise) return refreshPromise
    refreshPromise = (async () => {
      if (!refreshToken.value) return { ok: false, invalid: true }
      try {
        const res = await refreshAuth(refreshToken.value)
        if (res?.code === 200 && res?.data?.tokenValue) {
          setAuthTokens(res.data)
          return { ok: true }
        }
        if (res?.code === 401 || res?.code === 400) return { ok: false, invalid: true }
        return { ok: false, invalid: false, message: res?.msg || '刷新登录状态失败' }
      } catch (error) {
        const status = error?.response?.status
        if (status === 400 || status === 401 || status === 403) {
          return { ok: false, invalid: true }
        }
        // 网络/服务端临时错误：保留本地登录态，不把用户误踢下线。
        return { ok: false, invalid: false, message: error?.message || '刷新登录状态失败' }
      }
    })().finally(() => {
      refreshPromise = null
    })
    return refreshPromise
  }

  const retryWithRefresh = async (config) => {
    const result = await refreshAccessToken()
    if (!result.ok) {
      if (result.invalid) announceSessionExpired()
      return null
    }
    return axios.request({ ...config, _retried: true })
  }

  axios.interceptors.request.use(
    (config) => {
      if (!config._skipAuthRefresh && token.value) {
        // 登录响应里的 tokenName 才是后端实际读取的头名；旧值兜底 satoken。
        const headerName = tokenName.value || 'satoken'
        config.headers[headerName] = token.value
      }
      return config
    },
    (error) => Promise.reject(error)
  )

  axios.interceptors.response.use(
    async (response) => {
      // 刷新/登出请求自己处理返回码，不进入自动刷新与业务错误拦截。
      if (response.config?._skipAuthRefresh) {
        return response
      }
      // 统一拦截业务失败：HTTP 200 但 code 非成功码时按错误抛出，
      // 让各调用方不再各自判断，避免把业务失败当成功/空数据处理。
      const body = response?.data
      if (
        body &&
        typeof body === 'object' &&
        !Array.isArray(body) &&
        typeof body.code === 'number' &&
        !SUCCESS_CODES.includes(body.code)
      ) {
        if (body.code === 401 && token.value && !response.config?._retried) {
          const retried = await retryWithRefresh(response.config)
          if (retried) return retried
        }
        return Promise.reject(new BusinessError(body, response.status))
      }
      return response
    },
    async (error) => {
      const config = error?.config || {}
      if (config._skipAuthRefresh) {
        return Promise.reject(error)
      }
      const status = error?.response?.status
      const hasToken = !!token.value

      if (status === 401 && hasToken) {
        if (!config._retried) {
          const retried = await retryWithRefresh(config)
          if (retried) return retried
        } else {
          // 用新 token 重放后仍然 401：登录态确实失效。
          announceSessionExpired()
        }
      }

      return Promise.reject(error)
    }
  )
}
