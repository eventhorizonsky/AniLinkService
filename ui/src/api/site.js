// 站点配置与安装相关接口（返回响应体 res.data）。

import axios from 'axios'
import { API_BASE } from '../utils/constants'

export const getSiteConfig = () => axios.get(`${API_BASE}/site/config`).then((r) => r.data)

export const sendTestEmail = (data) => axios.post(`${API_BASE}/site/test-email`, data).then((r) => r.data)

export const saveSiteConfig = (data) => axios.put(`${API_BASE}/site/config`, data).then((r) => r.data)

// ============ Bangumi 网络方案（三选一：DoH / 代理 / 镜像） ============

/** 连通性测试：传入表单值即可测试（无需先保存），未传字段沿用已保存配置。 */
export const testBangumiNetwork = (data) =>
  axios.post(`${API_BASE}/site/bangumi-network/test`, data || {}).then((r) => r.data)

/** Bangumi 图片缓存状态（文件数 / 总字节 / 目录 / 命中率 / 容量 / 当前下发方式）。 */
export const getBangumiImageStats = () =>
  axios.get(`${API_BASE}/site/bangumi-images/stats`).then((r) => r.data)

/** 启动封面预热（异步，把追番与已入库番剧的封面抓进本地缓存）。 */
export const startBangumiImagePrefetch = () =>
  axios.post(`${API_BASE}/site/bangumi-images/prefetch`).then((r) => r.data)

/** 查询封面预热进度。 */
export const getBangumiImagePrefetchStatus = () =>
  axios.get(`${API_BASE}/site/bangumi-images/prefetch/status`).then((r) => r.data)

/** 清空 Bangumi 本地图片缓存。 */
export const clearBangumiImageCache = () =>
  axios.post(`${API_BASE}/site/bangumi-images/clear`).then((r) => r.data)

export const initSiteConfig = (data) => axios.post(`${API_BASE}/init/site-config`, data).then((r) => r.data)

export const getInitSystemInfo = () => axios.get(`${API_BASE}/init/system-info`).then((r) => r.data)
