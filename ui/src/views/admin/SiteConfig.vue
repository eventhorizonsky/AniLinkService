<script setup>
import { ref, computed, onMounted, onBeforeUnmount } from 'vue'
import { showAppMessage } from '../../utils/ui-feedback'
import { getUserRoles } from '../../api/system'
import {
  getSiteConfig,
  saveSiteConfig,
  testBangumiNetwork as apiTestBangumiNetwork,
  getBangumiImageStats as apiGetBangumiImageStats,
  startBangumiImagePrefetch as apiStartBangumiImagePrefetch,
  getBangumiImagePrefetchStatus as apiGetBangumiImagePrefetchStatus,
  clearBangumiImageCache as apiClearBangumiImageCache,
  sendTestEmail as apiSendTestEmail
} from '../../api/site'
import { updateSiteConfig } from '../../utils/siteConfig'
import { DEFAULT_DANDAN_BASE_URL } from '../../utils/constants'

const loading = ref(false)
const saving = ref(false)
const activeTab = ref('basic')
const showTestEmailDialog = ref(false)
const testEmail = ref('')
const sendingTestEmail = ref(false)
const roleOptions = ref([])

// ===== Bangumi 网络方案 =====
const testingBangumiNetwork = ref(false)
const bangumiTestResult = ref(null)
const bangumiImageStats = ref(null)
const clearingImageCache = ref(false)
const prefetchingImages = ref(false)
const prefetchStatus = ref(null)
const bangumiImagePrefetchProgress = ref(0)

/** 三个方案的单选卡片定义 */
const BANGUMI_MODES = [
  {
    value: 'DOH',
    label: 'DoH 解析',
    icon: 'mdi-shield-lock-outline',
    desc: '用加密 DNS 解析 Bangumi 域名后直连；图片由服务器代理并缓存。无需代理软件。',
    imageServing: 'SERVER_CACHE'
  },
  {
    value: 'PROXY',
    label: 'HTTP / SOCKS 代理',
    icon: 'mdi-swap-horizontal-bold',
    desc: '所有请求经你的代理出站（SOCKS 由代理侧解析 DNS）；图片由服务器代理并缓存。',
    imageServing: 'SERVER_CACHE'
  },
  {
    value: 'MIRROR',
    label: '镜像站',
    icon: 'mdi-server-network',
    desc: '请求镜像地址；图片由客户端直接从镜像 CDN 拉取，不占用服务器带宽。',
    imageServing: 'CLIENT_DIRECT'
  }
]

const form = ref({
  siteName: '',
  siteDescription: '',
  siteUrl: '',
  authRegisterEnabled: false,
  remoteAccessEnabled: false,
  remoteAccessTokenRequired: false,
  remoteAccessRequiredRole: 'user',
  smtpHost: '',
  smtpPort: 465,
  smtpUsername: '',
  smtpPassword: '',
  smtpFromEmail: '',
  smtpFromName: '',
  smtpSslEnabled: true,
  smtpStarttlsEnabled: false,
  thumbnailPlaybackEnabled: false,
  // Bangumi 网络方案
  bangumiNetworkMode: 'MIRROR',
  bangumiImageServing: 'CLIENT_DIRECT',
  bangumiDohUrl: 'https://doh.pub/dns-query',
  bangumiDohFallbackUrls:
    'https://1.12.12.12/dns-query,https://120.53.53.53/dns-query,https://dns.alidns.com/resolve',
  bangumiDohBootstrapIps: '',
  bangumiProxyType: 'HTTP',
  bangumiProxyHost: '',
  bangumiProxyPort: 7890,
  bangumiProxyUsername: '',
  bangumiProxyPassword: '',
  bangumiProxyPasswordConfigured: false,
  bangumiMirrorBaseUrl: '',
  bangumiNextMirrorBaseUrl: '',
  bangumiMirrorImageBaseUrl: ''
})

// Dandan 字段
form.value.dandanAppId = ''
form.value.dandanAppSecret = ''
form.value.dandanBaseUrl = DEFAULT_DANDAN_BASE_URL
form.value.dandanAppSecretConfigured = false
form.value.smtpPasswordConfigured = false

/** 当前选中方案的定义 */
const activeModeMeta = computed(
  () => BANGUMI_MODES.find((m) => m.value === form.value.bangumiNetworkMode) || BANGUMI_MODES[2]
)

/** 图片下发方式是否被用户手动改过（未改时跟随方案联动） */
const imageServingDirty = ref(false)

const selectMode = (mode) => {
  form.value.bangumiNetworkMode = mode.value
  if (!imageServingDirty.value) {
    form.value.bangumiImageServing = mode.imageServing
  }
  bangumiTestResult.value = null
}


const fetchRoleOptions = async () => {
  try {
    const res = await getUserRoles()
    if (res?.code === 200 && Array.isArray(res.data)) {
      roleOptions.value = res.data
      return
    }
    roleOptions.value = []
  } catch (error) {
    console.error('获取角色列表失败:', error)
    roleOptions.value = []
  }
}

const fetchConfig = async () => {
  loading.value = true
  try {
    const res = await getSiteConfig()
    if (res?.data) {
      form.value = {
        siteName: res.data.siteName || '',
        siteDescription: res.data.siteDescription || '',
        siteUrl: res.data.siteUrl || '',
        dandanAppId: res.data.dandanAppId || '',
        dandanAppSecret: '',
        dandanBaseUrl: res.data.dandanBaseUrl || DEFAULT_DANDAN_BASE_URL,
        dandanAppSecretConfigured: !!res.data.dandanAppSecretConfigured,
        authRegisterEnabled: !!res.data.authRegisterEnabled,
        remoteAccessEnabled: !!res.data.remoteAccessEnabled,
        remoteAccessTokenRequired: !!res.data.remoteAccessTokenRequired,
        remoteAccessRequiredRole: res.data.remoteAccessRequiredRole || 'user',
        smtpHost: res.data.smtpHost || '',
        smtpPort: res.data.smtpPort || 465,
        smtpUsername: res.data.smtpUsername || '',
        smtpPassword: '',
        smtpFromEmail: res.data.smtpFromEmail || '',
        smtpFromName: res.data.smtpFromName || '',
        smtpSslEnabled: res.data.smtpSslEnabled !== false,
        smtpStarttlsEnabled: !!res.data.smtpStarttlsEnabled,
        smtpPasswordConfigured: !!res.data.smtpPasswordConfigured,
        thumbnailPlaybackEnabled: !!res.data.thumbnailPlaybackEnabled,
        bangumiNetworkMode: res.data.bangumiNetworkMode || 'MIRROR',
        bangumiImageServing: res.data.bangumiImageServing || 'CLIENT_DIRECT',
        bangumiDohUrl: res.data.bangumiDohUrl || 'https://doh.pub/dns-query',
        bangumiDohFallbackUrls: res.data.bangumiDohFallbackUrls
          || 'https://1.12.12.12/dns-query,https://120.53.53.53/dns-query,https://dns.alidns.com/resolve',
        bangumiDohBootstrapIps: res.data.bangumiDohBootstrapIps || '',
        bangumiProxyType: res.data.bangumiProxyType || 'HTTP',
        bangumiProxyHost: res.data.bangumiProxyHost || '',
        bangumiProxyPort: res.data.bangumiProxyPort || 7890,
        bangumiProxyUsername: res.data.bangumiProxyUsername || '',
        bangumiProxyPassword: '',
        bangumiProxyPasswordConfigured: !!res.data.bangumiProxyPasswordConfigured,
        bangumiMirrorBaseUrl: res.data.bangumiMirrorBaseUrl || '',
        bangumiNextMirrorBaseUrl: res.data.bangumiNextMirrorBaseUrl || '',
        bangumiMirrorImageBaseUrl: res.data.bangumiMirrorImageBaseUrl || ''
      }
    }
  } catch (error) {
    console.error('获取站点配置失败:', error)
    showAppMessage('获取配置失败', 'error')
  } finally {
    loading.value = false
  }
}

const saveConfig = async () => {
  if (!form.value.siteName || !form.value.siteDescription || !form.value.siteUrl) {
    showAppMessage('请填写所有必填项', 'warning')
    return
  }

  saving.value = true

  try {
    const res = await saveSiteConfig({
      siteName: form.value.siteName,
      siteDescription: form.value.siteDescription,
      siteUrl: form.value.siteUrl,
      dandanAppId: form.value.dandanAppId,
      dandanAppSecret: form.value.dandanAppSecret || null,
      dandanBaseUrl: form.value.dandanBaseUrl,
      authRegisterEnabled: form.value.authRegisterEnabled,
      remoteAccessEnabled: form.value.remoteAccessEnabled,
      remoteAccessTokenRequired: form.value.remoteAccessTokenRequired,
      remoteAccessRequiredRole: form.value.remoteAccessRequiredRole,
      smtpHost: form.value.smtpHost,
      smtpPort: form.value.smtpPort,
      smtpUsername: form.value.smtpUsername,
      smtpPassword: form.value.smtpPassword || null,
      smtpFromEmail: form.value.smtpFromEmail,
      smtpFromName: form.value.smtpFromName,
      smtpSslEnabled: form.value.smtpSslEnabled,
      smtpStarttlsEnabled: form.value.smtpStarttlsEnabled,
      thumbnailPlaybackEnabled: form.value.thumbnailPlaybackEnabled,
      bangumiNetworkMode: form.value.bangumiNetworkMode,
      bangumiImageServing: form.value.bangumiImageServing,
      bangumiDohUrl: form.value.bangumiDohUrl,
      bangumiDohFallbackUrls: form.value.bangumiDohFallbackUrls,
      bangumiDohBootstrapIps: form.value.bangumiDohBootstrapIps,
      bangumiProxyType: form.value.bangumiProxyType,
      bangumiProxyHost: form.value.bangumiProxyHost,
      bangumiProxyPort: Math.max(0, Number(form.value.bangumiProxyPort || 0)),
      bangumiProxyUsername: form.value.bangumiProxyUsername,
      bangumiProxyPassword: form.value.bangumiProxyPassword || null,
      bangumiMirrorBaseUrl: form.value.bangumiMirrorBaseUrl || null,
      bangumiNextMirrorBaseUrl: form.value.bangumiNextMirrorBaseUrl || null,
      bangumiMirrorImageBaseUrl: form.value.bangumiMirrorImageBaseUrl || null
    })

    if (res?.code === 200) {
      showAppMessage('保存成功', 'success')
      updateSiteConfig({
        siteName: form.value.siteName,
        siteDescription: form.value.siteDescription,
        siteUrl: form.value.siteUrl,
        authRegisterEnabled: form.value.authRegisterEnabled,
        remoteAccessEnabled: form.value.remoteAccessEnabled,
        remoteAccessTokenRequired: form.value.remoteAccessTokenRequired,
        remoteAccessRequiredRole: form.value.remoteAccessRequiredRole
      })
    } else {
      showAppMessage(res?.msg || '保存失败', 'error')
    }
  } catch (error) {
    showAppMessage(error.response?.data?.msg || '保存失败，请稍后重试', 'error')
  } finally {
    saving.value = false
  }
}

/** 用当前表单值测试所选 Bangumi 网络方案（无需先保存） */
const testBangumiNetwork = async () => {
  if (testingBangumiNetwork.value) return
  testingBangumiNetwork.value = true
  bangumiTestResult.value = null
  try {
    const res = await apiTestBangumiNetwork({
      bangumiNetworkMode: form.value.bangumiNetworkMode,
      bangumiImageServing: form.value.bangumiImageServing,
      bangumiDohUrl: form.value.bangumiDohUrl,
      bangumiDohFallbackUrls: form.value.bangumiDohFallbackUrls,
      bangumiDohBootstrapIps: form.value.bangumiDohBootstrapIps,
      bangumiProxyType: form.value.bangumiProxyType,
      bangumiProxyHost: form.value.bangumiProxyHost,
      bangumiProxyPort: Math.max(0, Number(form.value.bangumiProxyPort || 0)),
      bangumiProxyUsername: form.value.bangumiProxyUsername,
      bangumiProxyPassword: form.value.bangumiProxyPassword || null,
      bangumiMirrorBaseUrl: form.value.bangumiMirrorBaseUrl || null,
      bangumiNextMirrorBaseUrl: form.value.bangumiNextMirrorBaseUrl || null,
      bangumiMirrorImageBaseUrl: form.value.bangumiMirrorImageBaseUrl || null
    })
    bangumiTestResult.value = res?.data || null
    if (res?.data?.ok) {
      showAppMessage('该方案连通性正常，可以保存使用', 'success')
    } else {
      showAppMessage(res?.msg || '存在失败项，请查看下方明细', 'warning')
    }
  } catch (error) {
    bangumiTestResult.value = {
      ok: false,
      checks: [],
      summary: error.response?.data?.msg || '测试失败，请稍后重试'
    }
    showAppMessage(error.response?.data?.msg || '测试失败', 'error')
  } finally {
    testingBangumiNetwork.value = false
  }
}

const fetchBangumiImageStats = async () => {
  try {
    const res = await apiGetBangumiImageStats()
    bangumiImageStats.value = res?.data || null
  } catch (e) {
    bangumiImageStats.value = null
  }
}

/** 启动封面预热并轮询进度 */
let prefetchTimer = null

const stopPrefetchPolling = () => {
  if (prefetchTimer) {
    clearInterval(prefetchTimer)
    prefetchTimer = null
  }
}

const pollPrefetchStatus = async () => {
  try {
    const res = await apiGetBangumiImagePrefetchStatus()
    const data = res?.data || null
    prefetchStatus.value = data
    if (data) {
      bangumiImagePrefetchProgress.value = data.total
        ? Math.round((data.done / data.total) * 100)
        : 0
    }
    if (!data || data.state === 'DONE' || data.state === 'FAILED') {
      stopPrefetchPolling()
      prefetchingImages.value = false
      if (data?.message) {
        showAppMessage(data.message, data.state === 'DONE' ? 'success' : 'error')
      }
      await fetchBangumiImageStats()
    }
  } catch (e) {
    stopPrefetchPolling()
    prefetchingImages.value = false
  }
}

const startBangumiImagePrefetch = async () => {
  if (prefetchingImages.value) return
  prefetchingImages.value = true
  try {
    const res = await apiStartBangumiImagePrefetch()
    if (res?.code === 200) {
      showAppMessage('预热已启动，正在后台抓取封面', 'success')
      stopPrefetchPolling()
      prefetchTimer = setInterval(pollPrefetchStatus, 1500)
      await pollPrefetchStatus()
    } else {
      showAppMessage(res?.msg || '启动失败', 'warning')
      prefetchingImages.value = false
    }
  } catch (error) {
    showAppMessage(error.response?.data?.msg || '启动失败', 'error')
    prefetchingImages.value = false
  }
}

/** 格式化字节数 */
const formatBytes = (bytes) => {
  const n = Number(bytes || 0)
  if (n < 1024) return `${n} B`
  if (n < 1048576) return `${(n / 1024).toFixed(1)} KB`
  if (n < 1073741824) return `${(n / 1048576).toFixed(1)} MB`
  return `${(n / 1073741824).toFixed(2)} GB`
}

const clearBangumiImageCache = async () => {
  if (clearingImageCache.value) return
  clearingImageCache.value = true
  try {
    const res = await apiClearBangumiImageCache()
    if (res?.code === 200) {
      showAppMessage(res?.msg || '已清空图片缓存', 'success')
      await fetchBangumiImageStats()
    } else {
      showAppMessage(res?.msg || '清理失败', 'error')
    }
  } catch (error) {
    showAppMessage(error.response?.data?.msg || '清理失败', 'error')
  } finally {
    clearingImageCache.value = false
  }
}

/** 测试结果项的颜色 / 图标 */
const checkColor = (check) => (check.ok ? 'success' : 'error')
const checkIcon = (check) => (check.ok ? 'mdi-check-circle' : 'mdi-close-circle')

const openTestEmailDialog = () => {
  testEmail.value = ''
  showTestEmailDialog.value = true
}

const sendTestEmail = async () => {
  if (!testEmail.value) {
    showAppMessage('请填写测试收件邮箱', 'warning')
    return
  }

  sendingTestEmail.value = true

  try {
    const res = await apiSendTestEmail({
      toEmail: testEmail.value
    })
    if (res?.code === 200) {
      showAppMessage('测试邮件已发送，请检查邮箱', 'success')
      showTestEmailDialog.value = false
    } else {
      showAppMessage(res?.msg || '测试邮件发送失败', 'error')
    }
  } catch (error) {
    showAppMessage(error.response?.data?.msg || '测试邮件发送失败，请稍后重试', 'error')
  } finally {
    sendingTestEmail.value = false
  }
}

onMounted(() => {
  fetchRoleOptions()
  fetchConfig()
  fetchBangumiImageStats()
})

onBeforeUnmount(() => {
  stopPrefetchPolling()
})
</script>

<template>
  <div>
    <v-card>
      <v-card-title>
        <v-icon start>mdi-web</v-icon>
        站点配置
      </v-card-title>
      <v-card-text>
        <v-tabs v-model="activeTab" color="primary" class="mb-4 site-config-tabs">
          <v-tab value="basic">
            <v-icon start>mdi-tune</v-icon>
            站点基础配置
          </v-tab>
          <v-tab value="user">
            <v-icon start>mdi-account-cog</v-icon>
            用户配置
          </v-tab>
          <v-tab value="integration">
            <v-icon start>mdi-link-variant</v-icon>
            关联配置
          </v-tab>
          <v-tab value="remote-access">
            <v-icon start>mdi-access-point-network</v-icon>
            远程访问
          </v-tab>
        </v-tabs>

        <v-form>
          <v-window v-model="activeTab">
            <v-window-item value="basic">
              <h3 class="text-h6 mb-4 text-primary font-weight-medium">
                <v-icon start color="primary">mdi-tune</v-icon>
                站点基础配置
              </h3>
              <v-text-field
                v-model="form.siteName"
                label="站点名称"
                prepend-inner-icon="mdi-label"
                variant="outlined"
                color="primary"
                required
                class="mb-4"
              />
              <v-textarea
                v-model="form.siteDescription"
                label="站点描述"
                prepend-inner-icon="mdi-text"
                variant="outlined"
                color="primary"
                rows="3"
                class="mb-4"
              />
              <v-text-field
                v-model="form.siteUrl"
                label="站点 URL"
                prepend-inner-icon="mdi-link"
                variant="outlined"
                color="primary"
                required
              />

              <v-divider class="my-4" />

              <h3 class="text-h6 mb-4 text-primary font-weight-medium">
                <v-icon start color="primary">mdi-play-box-multiple</v-icon>
                媒体功能
              </h3>

              <v-switch
                v-model="form.thumbnailPlaybackEnabled"
                label="生成播放缩略图（鼠标悬停进度条时预览画面）"
                color="primary"
                inset
                hint="开启后，新扫描的媒体文件将在元数据提取阶段生成 VTT 雪碧图缩略图。已有文件需要重新触发元数据提取才会生成。"
                persistent-hint
              />
            </v-window-item>

            <v-window-item value="user">
              <h3 class="text-h6 mb-4 text-primary font-weight-medium">
                <v-icon start color="primary">mdi-account-plus</v-icon>
                注册设置
              </h3>
              <v-switch
                v-model="form.authRegisterEnabled"
                label="允许新用户注册"
                color="primary"
                inset
                class="mb-4"
              />

              <v-divider class="my-4" />

              <h3 class="text-h6 mb-4 text-primary font-weight-medium">
                <v-icon start color="primary">mdi-email-fast</v-icon>
                SMTP 配置（注册验证码）
              </h3>
              <v-row dense>
                <v-col cols="12" md="8">
                  <v-text-field
                    v-model="form.smtpHost"
                    label="SMTP Host"
                    prepend-inner-icon="mdi-server"
                    variant="outlined"
                    color="primary"
                    class="mb-3"
                  />
                </v-col>
                <v-col cols="12" md="4">
                  <v-text-field
                    v-model.number="form.smtpPort"
                    label="SMTP Port"
                    type="number"
                    prepend-inner-icon="mdi-numeric"
                    variant="outlined"
                    color="primary"
                    class="mb-3"
                  />
                </v-col>

                <v-col cols="12" md="6">
                  <v-text-field
                    v-model="form.smtpUsername"
                    label="SMTP Username"
                    prepend-inner-icon="mdi-account"
                    variant="outlined"
                    color="primary"
                    class="mb-3"
                  />
                </v-col>
                <v-col cols="12" md="6">
                  <v-text-field
                    v-model="form.smtpPassword"
                    :hint="form.smtpPasswordConfigured ? '已配置密码，不填则保持不变' : '请输入 SMTP 密码'"
                    persistent-hint
                    label="SMTP Password"
                    type="password"
                    prepend-inner-icon="mdi-lock"
                    variant="outlined"
                    color="primary"
                    class="mb-3"
                  />
                </v-col>

                <v-col cols="12" md="6">
                  <v-text-field
                    v-model="form.smtpFromEmail"
                    label="发件邮箱"
                    prepend-inner-icon="mdi-email"
                    variant="outlined"
                    color="primary"
                    class="mb-3"
                  />
                </v-col>
                <v-col cols="12" md="6">
                  <v-text-field
                    v-model="form.smtpFromName"
                    label="发件人名称"
                    prepend-inner-icon="mdi-badge-account"
                    variant="outlined"
                    color="primary"
                    class="mb-3"
                  />
                </v-col>

                <v-col cols="12" md="6">
                  <v-switch
                    v-model="form.smtpSslEnabled"
                    label="启用 SMTP SSL"
                    color="primary"
                    inset
                    class="mt-0"
                  />
                </v-col>
                <v-col cols="12" md="6">
                  <v-switch
                    v-model="form.smtpStarttlsEnabled"
                    label="启用 STARTTLS"
                    color="primary"
                    inset
                    class="mt-0"
                  />
                </v-col>
              </v-row>
            </v-window-item>

            <v-window-item value="integration">
              <h3 class="text-h6 mb-4 text-primary font-weight-medium">
                <v-icon start color="primary">mdi-shield-key</v-icon>
                弹弹PLAY开放平台配置
              </h3>
              <v-text-field
                v-model="form.dandanAppId"
                label="Dandan App ID"
                prepend-inner-icon="mdi-account-key"
                variant="outlined"
                color="primary"
                class="mb-4"
              />
              <v-text-field
                v-model="form.dandanAppSecret"
                :hint="form.dandanAppSecretConfigured ? '已配置密钥，不填则保持不变' : '请输入 Dandan App Secret'"
                persistent-hint
                label="Dandan App Secret"
                type="password"
                prepend-inner-icon="mdi-lock"
                variant="outlined"
                color="primary"
                class="mb-4"
              />
              <v-text-field
                v-model="form.dandanBaseUrl"
                label="Dandan API 地址"
                prepend-inner-icon="mdi-web"
                variant="outlined"
                color="primary"
                hint="默认 https://api.dandanplay.net"
                persistent-hint
                class="mb-4"
              />

              <v-divider class="my-4" />
              <h3 class="text-h6 mb-2 text-primary font-weight-medium">
                <v-icon start color="primary">mdi-server-network</v-icon>
                Bangumi 网络方案
              </h3>
              <p class="text-body-2 text-medium-emphasis mb-4">
                三选一，决定<b>服务器如何访问 Bangumi</b>。选好后点「测试当前方案」可实测连通性，通过再保存。
              </p>

              <!-- 方案单选卡片 -->
              <v-row dense class="mb-2">
                <v-col
                  v-for="mode in BANGUMI_MODES"
                  :key="mode.value"
                  cols="12"
                  md="4"
                >
                  <v-card
                    :variant="form.bangumiNetworkMode === mode.value ? 'tonal' : 'outlined'"
                    :color="form.bangumiNetworkMode === mode.value ? 'primary' : undefined"
                    class="bangumi-mode-card"
                    :class="{ active: form.bangumiNetworkMode === mode.value }"
                    @click="selectMode(mode)"
                  >
                    <v-card-text class="py-3">
                      <div class="d-flex align-center mb-1">
                        <v-icon size="20" class="mr-2">{{ mode.icon }}</v-icon>
                        <strong>{{ mode.label }}</strong>
                        <v-spacer />
                        <v-icon
                          size="18"
                          :color="form.bangumiNetworkMode === mode.value ? 'primary' : 'grey'"
                        >
                          {{ form.bangumiNetworkMode === mode.value
                            ? 'mdi-radiobox-marked' : 'mdi-radiobox-blank' }}
                        </v-icon>
                      </div>
                      <div class="text-caption text-medium-emphasis mode-desc">{{ mode.desc }}</div>
                    </v-card-text>
                  </v-card>
                </v-col>
              </v-row>

              <!-- 分方案参数 -->
              <template v-if="form.bangumiNetworkMode === 'DOH'">
                <v-text-field
                  v-model="form.bangumiDohUrl"
                  label="DoH 主端点"
                  prepend-inner-icon="mdi-shield-lock"
                  variant="outlined"
                  color="primary"
                  placeholder="https://doh.pub/dns-query"
                  hint="推荐 doh.pub / 1.12.12.12；AliDNS 的 DoH 通道可达但解析结果可能被污染"
                  persistent-hint
                  class="mb-3"
                />
                <v-text-field
                  v-model="form.bangumiDohFallbackUrls"
                  label="DoH 备用端点（逗号分隔）"
                  prepend-inner-icon="mdi-shield-sync"
                  variant="outlined"
                  color="primary"
                  hint="主端点失败时依次尝试；留空则只用主端点"
                  persistent-hint
                  class="mb-3"
                />
                <v-text-field
                  v-model="form.bangumiDohBootstrapIps"
                  label="DoH 端点直连 IP（可选）"
                  prepend-inner-icon="mdi-ip-network"
                  variant="outlined"
                  color="primary"
                  placeholder="cloudflare-dns.com=1.1.1.1,1.0.0.1"
                  hint="格式 host=ip,ip。用于避免「解析 DoH 服务器本身」这一步再次走被污染的 DNS"
                  persistent-hint
                  class="mb-3"
                />
                <v-alert type="info" variant="tonal" density="compact" class="mb-3">
                  <span class="text-body-2">
                    DoH 只能解决 <b>DNS 污染</b>，无法绕过针对域名 / IP 的封锁。
                    如果下方测试出现「DNS 解析成功但 TLS 握手失败」或「连接超时」，说明该网络需要改用代理方案。
                  </span>
                </v-alert>
              </template>

              <template v-else-if="form.bangumiNetworkMode === 'PROXY'">
                <v-row dense>
                  <v-col cols="12" md="4">
                    <v-select
                      v-model="form.bangumiProxyType"
                      :items="[
                        { title: 'HTTP', value: 'HTTP' },
                        { title: 'SOCKS', value: 'SOCKS' }
                      ]"
                      label="代理类型"
                      prepend-inner-icon="mdi-swap-horizontal"
                      variant="outlined"
                      color="primary"
                      class="mb-3"
                    />
                  </v-col>
                  <v-col cols="12" md="5">
                    <v-text-field
                      v-model="form.bangumiProxyHost"
                      label="代理主机"
                      prepend-inner-icon="mdi-server"
                      variant="outlined"
                      color="primary"
                      placeholder="127.0.0.1"
                      class="mb-3"
                    />
                  </v-col>
                  <v-col cols="12" md="3">
                    <v-text-field
                      v-model.number="form.bangumiProxyPort"
                      label="端口"
                      type="number"
                      prepend-inner-icon="mdi-numeric"
                      variant="outlined"
                      color="primary"
                      placeholder="7890"
                      class="mb-3"
                    />
                  </v-col>
                  <v-col cols="12" md="6">
                    <v-text-field
                      v-model="form.bangumiProxyUsername"
                      label="代理用户名（可选）"
                      prepend-inner-icon="mdi-account"
                      variant="outlined"
                      color="primary"
                      class="mb-3"
                    />
                  </v-col>
                  <v-col cols="12" md="6">
                    <v-text-field
                      v-model="form.bangumiProxyPassword"
                      :hint="form.bangumiProxyPasswordConfigured ? '已配置密码，不填则保持不变' : '（可选）'"
                      persistent-hint
                      label="代理密码（可选）"
                      type="password"
                      prepend-inner-icon="mdi-lock"
                      variant="outlined"
                      color="primary"
                      class="mb-3"
                    />
                  </v-col>
                </v-row>
                <v-alert type="info" variant="tonal" density="compact" class="mb-3">
                  <span class="text-body-2">
                    SOCKS 代理由<b>代理解析 DNS</b>，因此对 DNS 污染天然免疫，通常是最稳的方案。
                  </span>
                </v-alert>
              </template>

              <template v-else>
                <v-text-field
                  v-model="form.bangumiMirrorBaseUrl"
                  label="Bangumi API 镜像地址（api.bgm.tv）"
                  prepend-inner-icon="mdi-web"
                  variant="outlined"
                  color="primary"
                  placeholder="https://api.bangumi.pro"
                  hint="留空使用官方 api.bgm.tv"
                  persistent-hint
                  class="mb-3"
                />
                <v-text-field
                  v-model="form.bangumiNextMirrorBaseUrl"
                  label="Bangumi Next API 镜像地址（next.bgm.tv）"
                  prepend-inner-icon="mdi-web"
                  variant="outlined"
                  color="primary"
                  placeholder="https://next.bangumi.pro"
                  hint="留空则复用上面的 API 镜像地址"
                  persistent-hint
                  class="mb-3"
                />
                <v-text-field
                  v-model="form.bangumiMirrorImageBaseUrl"
                  label="镜像图片 CDN 基址（可选）"
                  prepend-inner-icon="mdi-image-multiple"
                  variant="outlined"
                  color="primary"
                  placeholder="https://lain.bangumi.pro"
                  hint="留空则按 api.x → lain.x 的惯例自动推导，多数镜像无需填写"
                  persistent-hint
                  class="mb-3"
                />
              </template>

              <!-- 图片下发方式（可选覆盖） -->
              <v-divider class="my-4" />
              <h3 class="text-h6 mb-2 text-primary font-weight-medium">
                <v-icon start color="primary">mdi-image-sync</v-icon>
                图片下发方式
              </h3>
              <v-select
                v-model="form.bangumiImageServing"
                :items="[
                  { title: '服务器代理并缓存（推荐，客户端不直连上游）', value: 'SERVER_CACHE' },
                  { title: '客户端直接请求（节省服务器带宽）', value: 'CLIENT_DIRECT' }
                ]"
                label="图片下发方式"
                prepend-inner-icon="mdi-image-multiple-outline"
                variant="outlined"
                color="primary"
                :hint="`默认跟随所选方案（当前方案推荐：${
                  activeModeMeta.imageServing === 'SERVER_CACHE'
                    ? '服务器代理并缓存' : '客户端直接请求'
                }）`"
                persistent-hint
                class="mb-3"
                @update:model-value="imageServingDirty = true"
              />
              <v-alert
                v-if="form.bangumiImageServing === 'SERVER_CACHE'"
                type="info"
                variant="tonal"
                density="compact"
                class="mb-3"
              >
                <span class="text-body-2">
                  图片将经由本服务 <code>/api/images/bgm</code> 代理并落盘缓存：
                  上游域名被污染 / 被封 / 镜像换地址都不再影响已缓存的封面。
                </span>
              </v-alert>

              <!-- 测试 -->
              <v-alert
                :type="bangumiTestResult ? (bangumiTestResult.ok ? 'success' : 'warning') : 'info'"
                variant="tonal"
                density="compact"
                class="mb-3"
              >
                <div class="d-flex align-center flex-wrap ga-2">
                  <span class="text-body-2 flex-grow-1">
                    保存前先实测：会真实请求 Bangumi，逐个检查解析 / 接口 / 图片链路。
                  </span>
                  <v-btn
                    color="primary"
                    size="small"
                    :loading="testingBangumiNetwork"
                    :disabled="testingBangumiNetwork"
                    prepend-icon="mdi-flask-outline"
                    @click="testBangumiNetwork"
                  >
                    {{ testingBangumiNetwork ? '测试中...' : '测试当前方案' }}
                  </v-btn>
                </div>
              </v-alert>

              <!-- 测试结果明细 -->
              <v-card
                v-if="bangumiTestResult"
                variant="outlined"
                class="mb-3 bangumi-test-result"
              >
                <v-card-text class="py-3">
                  <div class="d-flex align-center mb-2">
                    <v-icon
                      :color="bangumiTestResult.ok ? 'success' : 'error'"
                      class="mr-2"
                    >
                      {{ bangumiTestResult.ok ? 'mdi-check-decagram' : 'mdi-alert-decagram' }}
                    </v-icon>
                    <strong>{{ bangumiTestResult.ok ? '全部通过' : '存在失败项' }}</strong>
                    <v-chip
                      v-if="bangumiTestResult.elapsedMs != null"
                      size="x-small"
                      variant="tonal"
                      class="ml-2"
                    >
                      {{ bangumiTestResult.elapsedMs }} ms
                    </v-chip>
                  </div>
                  <p
                    v-if="bangumiTestResult.summary"
                    class="text-body-2 mb-3 test-summary"
                  >
                    {{ bangumiTestResult.summary }}
                  </p>
                  <div
                    v-for="check in bangumiTestResult.checks || []"
                    :key="check.key"
                    class="test-check-row"
                  >
                    <v-icon :color="checkColor(check)" size="18" class="mr-2">
                      {{ checkIcon(check) }}
                    </v-icon>
                    <span class="test-check-label">{{ check.label }}</span>
                    <span class="test-check-detail">{{ check.detail }}</span>
                    <v-chip
                      v-if="check.latencyMs != null"
                      size="x-small"
                      variant="text"
                      class="ml-auto"
                    >
                      {{ check.latencyMs }} ms
                    </v-chip>
                    <div
                      v-if="check.hint"
                      class="test-check-hint"
                    >
                      {{ check.hint }}
                    </div>
                  </div>
                </v-card-text>
              </v-card>

              <!-- 图片缓存状态与预热 -->
              <v-card
                v-if="form.bangumiImageServing === 'SERVER_CACHE'"
                variant="outlined"
                class="bangumi-cache-card"
              >
                <v-card-text class="py-3">
                  <div class="d-flex align-center flex-wrap ga-2 mb-2">
                    <v-icon color="primary">mdi-database</v-icon>
                    <strong class="text-body-1">本地图片缓存</strong>
                    <v-chip
                      v-if="bangumiImageStats"
                      size="x-small"
                      variant="tonal"
                      color="primary"
                    >
                      命中率 {{ bangumiImageStats.sessionHitRate }}%
                    </v-chip>
                    <v-spacer />
                    <v-btn
                      size="small"
                      variant="text"
                      prepend-icon="mdi-refresh"
                      @click="fetchBangumiImageStats"
                    >
                      刷新
                    </v-btn>
                    <v-btn
                      size="small"
                      color="error"
                      variant="text"
                      :loading="clearingImageCache"
                      :disabled="clearingImageCache"
                      prepend-icon="mdi-delete-sweep"
                      @click="clearBangumiImageCache"
                    >
                      清空
                    </v-btn>
                  </div>

                  <template v-if="bangumiImageStats">
                    <v-row dense class="mb-2">
                      <v-col cols="6" sm="3">
                        <div class="cache-metric">
                          <div class="cache-metric-value">{{ bangumiImageStats.fileCount }}</div>
                          <div class="cache-metric-label">缓存文件</div>
                        </div>
                      </v-col>
                      <v-col cols="6" sm="3">
                        <div class="cache-metric">
                          <div class="cache-metric-value">{{ formatBytes(bangumiImageStats.trackedBytes) }}</div>
                          <div class="cache-metric-label">已占用</div>
                        </div>
                      </v-col>
                      <v-col cols="6" sm="3">
                        <div class="cache-metric">
                          <div class="cache-metric-value">{{ bangumiImageStats.hotImageCount }}</div>
                          <div class="cache-metric-label">热图待预热</div>
                        </div>
                      </v-col>
                      <v-col cols="6" sm="3">
                        <div class="cache-metric">
                          <div class="cache-metric-value">{{ bangumiImageStats.ttlDays }} 天</div>
                          <div class="cache-metric-label">有效期</div>
                        </div>
                      </v-col>
                    </v-row>

                    <v-progress-linear
                      :model-value="bangumiImageStats.usedPercent"
                      color="primary"
                      height="6"
                      rounded
                      class="mb-1"
                    />
                    <div class="text-caption text-medium-emphasis mb-3">
                      已用 {{ formatBytes(bangumiImageStats.trackedBytes) }} /
                      {{ bangumiImageStats.maxMb }} MB（{{ bangumiImageStats.usedPercent }}%），
                      超限将按最久未访问自动回收
                      <template v-if="bangumiImageStats.failedCount > 0">
                        · 失败占位 {{ bangumiImageStats.failedCount }} 条
                      </template>
                    </div>
                    <div class="text-caption text-medium-emphasis mb-3 cache-dir">
                      目录：{{ bangumiImageStats.cacheDir }}
                    </div>
                  </template>
                  <div v-else class="text-body-2 text-medium-emphasis mb-3">
                    暂无缓存数据，点击「刷新」加载。
                  </div>

                  <v-alert
                    type="info"
                    variant="tonal"
                    density="compact"
                    class="mb-2"
                  >
                    <div class="d-flex align-center flex-wrap ga-2">
                      <span class="text-body-2 flex-grow-1">
                        预热会把追番与已入库番剧的封面提前抓进本地缓存，
                        之后首页 / 追番页 / 已录入资源即使上游故障也能正常显示。
                      </span>
                      <v-btn
                        color="primary"
                        size="small"
                        :loading="prefetchingImages"
                        :disabled="prefetchingImages"
                        prepend-icon="mdi-cloud-download-outline"
                        @click="startBangumiImagePrefetch"
                      >
                        {{ prefetchingImages ? '预热中...' : '立即预热' }}
                      </v-btn>
                    </div>
                  </v-alert>

                  <template v-if="prefetchingImages || prefetchStatus?.state === 'DONE'">
                    <v-progress-linear
                      :model-value="bangumiImagePrefetchProgress"
                      color="teal"
                      height="8"
                      rounded
                      striped
                      :indeterminate="prefetchingImages && !prefetchStatus?.total"
                      class="mb-1"
                    />
                    <div class="text-caption text-medium-emphasis">
                      {{ prefetchStatus?.message || '准备中…' }}
                      <template v-if="prefetchStatus?.total">
                        （{{ prefetchStatus.done }} / {{ prefetchStatus.total }}）
                      </template>
                    </div>
                  </template>
                </v-card-text>
              </v-card>
            </v-window-item>

            <v-window-item value="remote-access">
              <h3 class="text-h6 mb-4 text-primary font-weight-medium">
                <v-icon start color="primary">mdi-access-point-network</v-icon>
                API v1 远程访问配置
              </h3>

              <v-switch
                v-model="form.remoteAccessEnabled"
                label="开启远程访问（启用 API v1）"
                color="primary"
                inset
                class="mb-4"
              />

              <v-switch
                v-model="form.remoteAccessTokenRequired"
                label="远程访问需要授权"
                color="primary"
                inset
                class="mb-4"
              />

              <v-select
                v-model="form.remoteAccessRequiredRole"
                label="授权所需角色"
                prepend-inner-icon="mdi-shield-account"
                :items="roleOptions"
                item-title="roleName"
                item-value="roleCode"
                variant="outlined"
                color="primary"
                hint="具备该角色（或 super-admin）的用户密钥可访问 API v1"
                persistent-hint
                :disabled="!form.remoteAccessTokenRequired"
              />
            </v-window-item>
          </v-window>
        </v-form>
      </v-card-text>
      <v-card-actions>
        <v-spacer />
        <template v-if="activeTab === 'user'">
          <v-btn
            color="amber-darken-2"
            variant="elevated"
            prepend-icon="mdi-email-check-outline"
            class="action-btn"
            @click="openTestEmailDialog"
          >
            发送测试邮件
          </v-btn>
          <v-btn
            color="teal-darken-1"
            variant="elevated"
            :loading="saving"
            :disabled="saving"
            class="action-btn"
            @click="saveConfig"
          >
            <v-icon start>mdi-content-save</v-icon>
            保存配置
          </v-btn>
        </template>
        <v-btn
          v-else
          color="teal-darken-1"
          variant="elevated"
          :loading="saving"
          :disabled="saving"
          class="action-btn"
          @click="saveConfig"
        >
          <v-icon start>mdi-content-save</v-icon>
          保存配置
        </v-btn>
      </v-card-actions>
    </v-card>

    <v-dialog v-model="showTestEmailDialog" max-width="460">
      <v-card>
        <v-card-title class="text-h6">
          <v-icon start color="primary">mdi-email-check-outline</v-icon>
          发送测试邮件
        </v-card-title>
        <v-card-text>
          <v-text-field
            v-model="testEmail"
            label="收件邮箱"
            type="email"
            prepend-inner-icon="mdi-email"
            variant="outlined"
            color="primary"
            autofocus
            placeholder="example@domain.com"
          />
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="showTestEmailDialog = false">取消</v-btn>
          <v-btn
            color="primary"
            :loading="sendingTestEmail"
            :disabled="sendingTestEmail"
            @click="sendTestEmail"
          >
            发送
          </v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>
  </div>
</template>

<style scoped>
.site-config-tabs :deep(.v-tab) {
  border-radius: 8px;
}

.action-btn {
  padding-inline: 18px;
  min-height: 40px;
}

/* ===== Bangumi 网络方案：单选卡片 ===== */
.bangumi-mode-card {
  cursor: pointer;
  height: 100%;
  transition: border-color 0.16s ease, background-color 0.16s ease;
}

.bangumi-mode-card.active {
  border-width: 2px;
}

.bangumi-mode-card:hover {
  border-color: rgb(var(--v-theme-primary));
}

.mode-desc {
  line-height: 1.5;
  min-height: 3em;
}

/* ===== 测试结果明细 ===== */
.test-summary {
  opacity: 0.9;
}

.test-check-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  padding: 5px 0;
  border-top: 1px solid rgba(var(--v-border-color), var(--v-border-opacity));
}

.test-check-label {
  font-size: 0.82rem;
  font-weight: 500;
}

.test-check-detail {
  font-size: 0.78rem;
  opacity: 0.72;
  margin-left: 6px;
  word-break: break-all;
}

.test-check-hint {
  flex-basis: 100%;
  margin-left: 26px;
  font-size: 0.76rem;
  line-height: 1.5;
  color: rgb(var(--v-theme-warning));
  word-break: break-word;
}

/* ===== 图片缓存面板 ===== */
.bangumi-cache-card {
  border-radius: 10px;
}

.cache-metric {
  padding: 2px 0;
}

.cache-metric-value {
  font-size: 1.05rem;
  font-weight: 600;
  line-height: 1.3;
}

.cache-metric-label {
  font-size: 0.74rem;
  opacity: 0.7;
}

.cache-dir {
  word-break: break-all;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 0.72rem;
}
</style>
