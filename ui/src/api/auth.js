// 认证相关接口（返回响应体 res.data）。

import axios from 'axios'
import { API_BASE } from '../utils/constants'

export const login = (data) => axios.post(`${API_BASE}/auth/login`, data).then((r) => r.data)

/** 用 refresh token 换新的 access token（不经过自动刷新拦截器）。 */
export const refreshAuth = (refreshToken) =>
  axios
    .post(`${API_BASE}/auth/refresh`, { refreshToken }, { _skipAuthRefresh: true })
    .then((r) => r.data)

/** 退出登录：撤销服务端 access token 与 refresh token。 */
export const logoutAuth = (refreshToken) =>
  axios
    .post(`${API_BASE}/auth/logout`, { refreshToken }, { _skipAuthRefresh: true })
    .then((r) => r.data)

export const register = (data) => axios.post(`${API_BASE}/auth/register`, data).then((r) => r.data)

export const getCaptcha = () => axios.get(`${API_BASE}/auth/captcha`).then((r) => r.data)

export const sendRegisterEmailCode = (data) =>
  axios.post(`${API_BASE}/auth/send-register-email-code`, data).then((r) => r.data)

export const getCurrentUser = () => axios.post(`${API_BASE}/auth/currentUser`).then((r) => r.data)

export const useBangumiAvatar = () =>
  axios.post(`${API_BASE}/user/avatar/bangumi`).then((r) => r.data)

export const useQqAvatar = (qq) =>
  axios.post(`${API_BASE}/user/avatar/qq`, { qq }).then((r) => r.data)

export const uploadAvatar = (file) => {
  const form = new FormData()
  form.append('file', file)
  return axios.post(`${API_BASE}/user/avatar/upload`, form).then((r) => r.data)
}

export const resetAvatar = () =>
  axios.delete(`${API_BASE}/user/avatar`).then((r) => r.data)
