<script setup>
import { computed, inject, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useDisplay } from 'vuetify'
import { showAppMessage } from '../../../utils/ui-feedback'
import { formatBytes, formatDateTime } from '../../../utils/format'
import { formatTaskStatus, taskStatusColor } from '../../../utils/taskStatus'
import { getSiteConfig, saveSiteConfig } from '../../../api/site'
import { getLibraries } from '../../../api/media'
import {
  getAutoFillStatus,
  getAutoFillTargetDetail,
  ignoreAutoFillTarget,
  refreshAutoFillCandidates,
  runAutoFillNow,
  selectAutoFillCandidate,
  unignoreAutoFillTarget,
} from '../../../api/download'

const { mdAndUp } = useDisplay()
const navigateTo = inject('navigateTo', null)

const loading = ref(false)
const saving = ref(false)
const running = ref(false)
const statusLoading = ref(false)
const libraries = ref([])
const status = ref(null)

const resourceSearchReady = computed(() => {
  const health = status.value?.resourceSearch
  return !!(health?.configured && health?.available)
})
const resourceSearchMessage = computed(() => {
  const health = status.value?.resourceSearch
  if (!health) return '正在检测资源搜索接口…'
  if (!health.configured) return '尚未配置资源搜索节点地址，自动补全无法检索候选资源。'
  if (!health.available) return health.message || '资源搜索节点当前不可用，自动补全已暂停检索。'
  return health.message || '资源搜索接口连接正常'
})

const goResourceSettings = () => {
  if (typeof navigateTo === 'function') {
    navigateTo('settings')
  }
}

const detailOpen = ref(false)
const detailLoading = ref(false)
const detailRefreshing = ref(false)
const detailSwitchingId = ref(null)
const ignoreLoading = ref(false)
const detailData = ref(null)
const detailTargetId = ref(null)
const detailTab = ref('candidates')
const candidateFilter = ref('all')
const confirmCandidate = ref(null)
let detailTimer = null

const roleOptions = [
  { title: '普通用户', value: 'user', subtitle: '不自动补全（除非手动提升到此层级）' },
  { title: '高级用户', value: 'advanced-user', subtitle: '默认自动补全层级' },
  { title: '管理员', value: 'admin', subtitle: '包含高级用户能力' },
  { title: '超级管理员', value: 'super-admin', subtitle: '包含全部能力' },
]

const resolutionOptions = [
  { title: '1080P 及以上（推荐）', value: 1080 },
  { title: '2160P / 4K 及以上', value: 2160 },
  { title: '720P 及以上', value: 720 },
  { title: '480P 及以上', value: 480 },
]

const form = ref({
  autoFillEnabled: false,
  autoFillMinRole: 'advanced-user',
  autoFillLibraryId: '',
  autoFillMinResolution: 1080,
  autoFillSubtitleLanguages: ['zh-Hans', 'zh-Hant'],
  autoFillSubtitleModes: ['embedded', 'external', 'unknown'],
  autoFillPreferredSubgroups: '',
  autoFillExcludedSubgroups: '',
  autoFillAllowMultiSeasonPack: false,
  autoFillCheckIntervalMinutes: 30,
  autoFillExcludeAiring: false,
  autoFillMaxDownloadSizeGb: 0,
  autoFillAllowQualityFallback: false,
})

const libraryItems = computed(() =>
  libraries.value.map((lib) => ({
    title: `${lib.name || lib.id}${lib.path ? `（${lib.path}）` : ''}`,
    value: String(lib.id),
  }))
)

const statusItems = computed(() => {
  const counts = status.value?.counts || {}
  const labels = {
    ACTIVE: '待处理',
    WAITING: '等待资源',
    DOWNLOADING: '下载中',
    VERIFYING: '验证中',
    COMPLETED: '已补齐',
    PAUSED: '已暂停',
    IGNORED: '已忽略',
    ERROR: '异常',
  }
  return Object.keys(labels).map((key) => ({
    key,
    label: labels[key],
    count: counts[key] || 0,
    color: key === 'COMPLETED' ? 'success' : key === 'ERROR' ? 'error' : key === 'PAUSED' ? 'default' : 'primary',
  }))
})

const statusLabel = (value) => {
  const map = {
    ACTIVE: '待处理',
    WAITING: '等待资源',
    DOWNLOADING: '下载中',
    VERIFYING: '验证中',
    COMPLETED: '已补齐',
    PAUSED: '已暂停',
    IGNORED: '已忽略',
    ERROR: '异常',
  }
  return map[value] || value || '-'
}

const statusColor = (value) => {
  if (value === 'COMPLETED') return 'success'
  if (value === 'ERROR') return 'error'
  if (value === 'PAUSED') return 'default'
  if (value === 'IGNORED') return 'default'
  if (value === 'DOWNLOADING' || value === 'VERIFYING') return 'info'
  return 'primary'
}

const attemptStatusMeta = {
  PENDING: { label: '排队中', color: 'grey' },
  DOWNLOADING: { label: '下载中', color: 'primary' },
  WAITING_MATCH: { label: '等待入库匹配', color: 'info' },
  VERIFIED: { label: '已验证', color: 'success' },
  FAILED: { label: '失败', color: 'error' },
  STALLED: { label: '停滞', color: 'orange' },
  CANCELLED: { label: '已取消', color: 'grey' },
  SKIPPED: { label: '已跳过', color: 'grey' },
}
const attemptStatusLabel = (value) => attemptStatusMeta[value]?.label || value || '-'
const attemptStatusColor = (value) => attemptStatusMeta[value]?.color || 'grey'

const eventLabels = {
  TARGET_CREATED: '创建目标',
  TARGET_PAUSED: '暂停目标',
  TARGET_RESUMED: '恢复目标',
  TARGET_IGNORED: '忽略番剧',
  TARGET_UNIGNORED: '取消忽略',
  TARGET_EXCLUDED_AIRING: '排除连载中',
  TARGET_MERGED: '合并重复目标',
  EPISODE_COUNT_CHANGED: '集数变化',
  TARGET_ERROR: '目标异常',
  TARGET_WAITING: '等待资源',
  TARGET_COMPLETED: '补全完成',
  SEARCH: '检索候选',
  REFRESH_CANDIDATES: '手动刷新候选',
  CANDIDATE_SELECTED: '选择候选',
  DOWNLOAD_STARTED: '启动下载',
  DOWNLOAD_START_FAILED: '启动下载失败',
  DOWNLOAD_STATUS: '下载状态',
  DOWNLOAD_FAILED: '下载失败',
  DOWNLOAD_STALLED: '下载停滞',
  DOWNLOAD_CANCELLED: '下载取消',
  ATTEMPT_CANCELLED: '取消尝试',
  WAITING_MATCH: '等待入库匹配',
  VERIFIED: '验证通过',
  MANUAL_SWITCH: '手动切换',
  MANUAL_SWITCH_FAILED: '手动切换失败',
  QUALITY_FALLBACK: '画质回退',
}
const logLevelColor = (level) => (level === 'ERROR' ? 'error' : level === 'WARN' ? 'warning' : 'info')
const logLevelLabel = (level) => (level === 'ERROR' ? '错误' : level === 'WARN' ? '警告' : '信息')

const detailTarget = computed(() => detailData.value?.target || null)
const detailCandidates = computed(() => detailData.value?.candidates || [])
const detailAttempts = computed(() => detailData.value?.attempts || [])
const detailLogs = computed(() => detailData.value?.logs || [])
const rejectedCandidateCount = computed(() => detailCandidates.value.filter((item) => !item.eligible).length)
const visibleCandidates = computed(() => {
  if (candidateFilter.value === 'eligible') return detailCandidates.value.filter((item) => item.eligible)
  if (candidateFilter.value === 'rejected') return detailCandidates.value.filter((item) => !item.eligible)
  return detailCandidates.value
})
const switchConfirmOpen = computed({
  get: () => !!confirmCandidate.value,
  set: (value) => {
    if (!value) confirmCandidate.value = null
  },
})

const splitList = (value) =>
  String(value || '')
    .split(/[\n,，]+/)
    .map((item) => item.trim())
    .filter(Boolean)

const formatEpisodes = (positions) => {
  if (!Array.isArray(positions) || positions.length === 0) return '无'
  return positions.map((position) => `第${position}集`).join('、')
}

const displayAttempt = (target) => target?.latestAttempt || target?.activeAttempt || null

const attemptPercent = (attempt) => {
  const value = Number(attempt?.progressPercent ?? attempt?.downloadTask?.progressPercent ?? 0)
  if (!Number.isFinite(value)) return 0
  return Math.max(0, Math.min(100, Math.round(value)))
}

const attemptDownloadedBytes = (attempt) => attempt?.downloadedBytes ?? attempt?.downloadTask?.downloadedBytes
const attemptTotalBytes = (attempt) => attempt?.totalBytes ?? attempt?.downloadTask?.totalBytes
const attemptSpeedText = (attempt) => attempt?.speedText || attempt?.downloadTask?.speedText || ''
const attemptProgressAt = (attempt) => attempt?.progressUpdatedAt || attempt?.downloadTask?.updatedAt || null

const formatAttemptProgress = (attempt) => {
  const percent = attemptPercent(attempt)
  const downloaded = formatBytes(attemptDownloadedBytes(attempt), '0 B')
  const total = formatBytes(attemptTotalBytes(attempt), '-')
  const speed = attemptSpeedText(attempt)
  return `${percent}% · ${downloaded} / ${total}${speed ? ` · ${speed}` : ''}`
}

const formatSubtitleMeta = (candidate) => {
  const languageMap = { 'zh-Hans': '简中', 'zh-Hant': '繁中' }
  const modeMap = { embedded: '内封', external: '外挂', unknown: '未标注' }
  const parts = [
    ...(candidate.languages || []).map((item) => languageMap[item] || item),
    ...(candidate.modes || []).map((item) => modeMap[item] || item),
  ]
  return parts.join(' / ') || '-'
}

const fetchLibraries = async () => {
  try {
    const res = await getLibraries()
    libraries.value = res?.data || []
  } catch (error) {
    console.error('获取媒体库失败:', error)
  }
}

const fetchStatus = async () => {
  statusLoading.value = true
  try {
    const res = await getAutoFillStatus()
    status.value = res?.data || null
  } catch (error) {
    console.error('获取自动补全状态失败:', error)
    status.value = null
  } finally {
    statusLoading.value = false
  }
}

const fetchDetail = async (targetId, silent = false) => {
  if (!targetId) return
  if (!silent) detailLoading.value = true
  try {
    const res = await getAutoFillTargetDetail(targetId)
    if (res?.code === 200) {
      detailData.value = res.data || null
    } else if (!silent) {
      showAppMessage(res?.msg || '获取番剧详情失败', 'error')
    }
  } catch (error) {
    console.error('获取自动补全目标详情失败:', error)
    if (!silent) showAppMessage(error.response?.data?.msg || '获取番剧详情失败', 'error')
  } finally {
    if (!silent) detailLoading.value = false
  }
}

const stopDetailTimer = () => {
  if (detailTimer) {
    clearInterval(detailTimer)
    detailTimer = null
  }
}

const startDetailTimer = () => {
  stopDetailTimer()
  detailTimer = setInterval(() => {
    if (detailOpen.value && detailTargetId.value && !detailLoading.value && !detailRefreshing.value && !detailSwitchingId.value) {
      fetchDetail(detailTargetId.value, true)
    }
  }, 8000)
}

const openDetail = async (target) => {
  detailTargetId.value = target.id
  detailData.value = null
  detailTab.value = 'candidates'
  candidateFilter.value = 'all'
  confirmCandidate.value = null
  detailOpen.value = true
  startDetailTimer()
  await fetchDetail(target.id)
}

const refreshDetailCandidates = async () => {
  if (!detailTargetId.value) return
  detailRefreshing.value = true
  try {
    const res = await refreshAutoFillCandidates(detailTargetId.value)
    if (res?.code === 200) {
      detailData.value = res.data || null
      candidateFilter.value = 'all'
      showAppMessage(res?.msg || '候选已刷新', 'success')
      fetchStatus()
    } else {
      showAppMessage(res?.msg || '刷新候选失败', 'error')
      await fetchDetail(detailTargetId.value, true)
    }
  } catch (error) {
    console.error('刷新自动补全候选失败:', error)
    showAppMessage(error.response?.data?.msg || '刷新候选失败', 'error')
  } finally {
    detailRefreshing.value = false
  }
}

const askSwitch = (candidate) => {
  if (!candidate?.canSelect) return
  confirmCandidate.value = candidate
}

const confirmSwitch = async () => {
  const candidate = confirmCandidate.value
  if (!candidate || !detailTargetId.value) return
  const targetId = detailTargetId.value
  detailSwitchingId.value = candidate.id
  confirmCandidate.value = null
  try {
    const res = await selectAutoFillCandidate(targetId, candidate.id)
    if (res?.code === 200) {
      detailData.value = res.data || null
      showAppMessage(res?.msg || '已切换候选并启动下载', 'success')
      fetchStatus()
    } else {
      showAppMessage(res?.msg || '切换候选失败', 'error')
      await fetchDetail(targetId, true)
    }
  } catch (error) {
    console.error('手动切换自动补全候选失败:', error)
    showAppMessage(error.response?.data?.msg || '切换候选失败', 'error')
    await fetchDetail(targetId, true)
  } finally {
    detailSwitchingId.value = null
  }
}

const toggleIgnored = async () => {
  if (!detailTargetId.value || !detailTarget.value) return
  const ignored = detailTarget.value.status === 'IGNORED'
  ignoreLoading.value = true
  try {
    const res = ignored
      ? await unignoreAutoFillTarget(detailTargetId.value)
      : await ignoreAutoFillTarget(detailTargetId.value)
    if (res?.code === 200) {
      detailData.value = res.data || null
      showAppMessage(res?.msg || (ignored ? '已取消忽略' : '已忽略该番剧'), 'success')
      fetchStatus()
    } else {
      showAppMessage(res?.msg || (ignored ? '取消忽略失败' : '忽略失败'), 'error')
    }
  } catch (error) {
    console.error('切换番剧忽略状态失败:', error)
    showAppMessage(error.response?.data?.msg || (ignored ? '取消忽略失败' : '忽略失败'), 'error')
  } finally {
    ignoreLoading.value = false
  }
}

const copyText = async (text) => {
  if (!text) return
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
      showAppMessage('磁力链接已复制', 'success')
      return
    }
  } catch (error) {
    // HTTP 非安全上下文下 navigator.clipboard 可能不可用，继续走兼容复制。
  }
  try {
    const textarea = document.createElement('textarea')
    textarea.value = text
    textarea.style.position = 'fixed'
    textarea.style.opacity = '0'
    document.body.appendChild(textarea)
    textarea.select()
    const ok = document.execCommand('copy')
    document.body.removeChild(textarea)
    showAppMessage(ok ? '磁力链接已复制' : '复制失败，请手动复制', ok ? 'success' : 'warning')
  } catch (error) {
    showAppMessage('复制失败，请手动复制', 'warning')
  }
}

watch(detailOpen, (open) => {
  if (!open) {
    stopDetailTimer()
    detailTargetId.value = null
    detailData.value = null
    confirmCandidate.value = null
    fetchStatus()
  }
})

const fetchConfig = async () => {
  loading.value = true
  try {
    const res = await getSiteConfig()
    const data = res?.data || {}
    form.value = {
      autoFillEnabled: data.autoFillEnabled === true,
      autoFillMinRole: data.autoFillMinRole || 'advanced-user',
      autoFillLibraryId: data.autoFillLibraryId != null ? String(data.autoFillLibraryId) : '',
      autoFillMinResolution: Number(data.autoFillMinResolution || 1080),
      autoFillSubtitleLanguages: Array.isArray(data.autoFillSubtitleLanguages)
        ? [...data.autoFillSubtitleLanguages]
        : ['zh-Hans', 'zh-Hant'],
      autoFillSubtitleModes: Array.isArray(data.autoFillSubtitleModes)
        ? [...data.autoFillSubtitleModes]
        : ['embedded', 'external', 'unknown'],
      autoFillPreferredSubgroups: Array.isArray(data.autoFillPreferredSubgroups)
        ? data.autoFillPreferredSubgroups.join('\n')
        : (data.autoFillPreferredSubgroups || ''),
      autoFillExcludedSubgroups: Array.isArray(data.autoFillExcludedSubgroups)
        ? data.autoFillExcludedSubgroups.join('\n')
        : (data.autoFillExcludedSubgroups || ''),
      autoFillAllowMultiSeasonPack: data.autoFillAllowMultiSeasonPack === true,
      autoFillCheckIntervalMinutes: Number(data.autoFillCheckIntervalMinutes || 30),
      autoFillExcludeAiring: data.autoFillExcludeAiring === true,
      autoFillMaxDownloadSizeGb: Number(data.autoFillMaxDownloadSizeGb || 0),
      autoFillAllowQualityFallback: data.autoFillAllowQualityFallback === true,
    }
  } catch (error) {
    console.error('获取自动补全配置失败:', error)
    showAppMessage(error.response?.data?.msg || '获取自动补全配置失败', 'error')
  } finally {
    loading.value = false
  }
}

const saveConfig = async () => {
  if (form.value.autoFillEnabled && !resourceSearchReady.value) {
    showAppMessage('请先在「设置」中配置并测试可用的资源搜索接口，再启用自动补全', 'warning')
    return
  }
  saving.value = true
  try {
    const payload = {
      autoFillEnabled: !!form.value.autoFillEnabled,
      autoFillMinRole: form.value.autoFillMinRole || 'advanced-user',
      // 媒体库 ID 是 64 位雪花 ID，必须以字符串提交，避免 JS Number 精度丢失。
      autoFillLibraryId: form.value.autoFillLibraryId ? String(form.value.autoFillLibraryId) : '0',
      autoFillMinResolution: Number(form.value.autoFillMinResolution || 1080),
      autoFillSubtitleLanguages: [...(form.value.autoFillSubtitleLanguages || [])],
      autoFillSubtitleModes: [...(form.value.autoFillSubtitleModes || [])],
      autoFillPreferredSubgroups: splitList(form.value.autoFillPreferredSubgroups),
      autoFillExcludedSubgroups: splitList(form.value.autoFillExcludedSubgroups),
      autoFillAllowMultiSeasonPack: !!form.value.autoFillAllowMultiSeasonPack,
      autoFillCheckIntervalMinutes: Math.max(1, Number(form.value.autoFillCheckIntervalMinutes || 30)),
      autoFillExcludeAiring: !!form.value.autoFillExcludeAiring,
      autoFillMaxDownloadSizeGb: Math.max(0, Number(form.value.autoFillMaxDownloadSizeGb || 0)),
      autoFillAllowQualityFallback: !!form.value.autoFillAllowQualityFallback,
    }
    const res = await saveSiteConfig(payload)
    if (res?.code === 200) {
      showAppMessage('自动补全配置保存成功', 'success')
      await fetchStatus()
    } else {
      showAppMessage(res?.msg || '保存失败', 'error')
    }
  } catch (error) {
    console.error('保存自动补全配置失败:', error)
    showAppMessage(error.response?.data?.msg || '保存失败', 'error')
  } finally {
    saving.value = false
  }
}

const runNow = async () => {
  running.value = true
  try {
    const res = await runAutoFillNow()
    if (res?.code === 200) {
      showAppMessage('自动补全检查已触发，稍后刷新查看状态', 'success')
      setTimeout(fetchStatus, 1500)
    } else {
      showAppMessage(res?.msg || '触发失败', 'error')
    }
  } catch (error) {
    console.error('触发自动补全失败:', error)
    showAppMessage(error.response?.data?.msg || '触发失败', 'error')
  } finally {
    running.value = false
  }
}

onMounted(async () => {
  await fetchLibraries()
  await fetchConfig()
  await fetchStatus()
})

onBeforeUnmount(stopDetailTimer)
</script>

<template>
  <div>
    <v-card class="mb-4">
      <v-card-title>
        <v-icon start>mdi-auto-fix</v-icon>
        自动补全追番
      </v-card-title>
      <v-card-text>
        <v-alert type="info" variant="tonal" class="mb-4">
          开启后，达到下方角色层级的用户追番（在看 / 想看）会被系统自动解析季度、检索资源并补齐缺失正片。
          下载完成仍以媒体库扫描和弹弹匹配结果确认；下载失败或停滞会更换候选。本期使用确定性规则，不包含 LLM 决策。
        </v-alert>

        <v-alert v-if="status && !resourceSearchReady" type="warning" variant="tonal" class="mb-4">
          <div class="font-weight-medium mb-1">自动补全依赖可用的资源搜索接口</div>
          <div class="text-body-2">{{ resourceSearchMessage }}</div>
          <div class="text-caption mt-1">
            请先在「下载中心 → 设置」填写资源搜索节点地址并测试连接；接口未配置或不可用时，自动补全不会创建目标或启动新的检索。
          </div>
          <v-btn
            v-if="typeof navigateTo === 'function'"
            class="mt-2"
            size="small"
            color="warning"
            variant="tonal"
            @click="goResourceSettings"
          >
            <v-icon start>mdi-tune-variant</v-icon>
            前往配置资源搜索
          </v-btn>
        </v-alert>
        <v-alert v-else-if="status?.resourceSearch?.available" type="success" variant="tonal" density="compact" class="mb-4">
          资源搜索接口连接正常{{ status.resourceSearch.latencyMs != null ? `（${status.resourceSearch.latencyMs}ms）` : '' }}
        </v-alert>

        <v-form :disabled="loading">
          <v-switch
            v-model="form.autoFillEnabled"
            label="启用自动补全追番"
            color="primary"
            inset
            :disabled="!resourceSearchReady && !form.autoFillEnabled"
            class="mb-4"
            hint="关闭后不会创建新的自动补全目标，也不会启动新的候选下载；启用前必须保证资源搜索接口可用"
            persistent-hint
          />

          <v-row dense>
            <v-col cols="12" md="6">
              <v-select
                v-model="form.autoFillMinRole"
                label="自动补全所需最低角色层级"
                :items="roleOptions"
                item-title="title"
                item-value="value"
                variant="outlined"
                color="primary"
                hint="默认高级用户及以上；管理员和超级管理员自动满足"
                persistent-hint
              >
                <template #item="{ props, item }">
                  <v-list-item v-bind="props" :subtitle="item.raw.subtitle" />
                </template>
              </v-select>
            </v-col>
            <v-col cols="12" md="6">
              <v-select
                v-model="form.autoFillLibraryId"
                label="自动补全目标媒体库"
                :items="libraryItems"
                variant="outlined"
                color="primary"
                clearable
                hint="留空使用第一个媒体库；只补该库中缺失的剧集"
                persistent-hint
              />
            </v-col>
            <v-col cols="12" md="6">
              <v-select
                v-model="form.autoFillMinResolution"
                label="最低画质"
                :items="resolutionOptions"
                item-title="title"
                item-value="value"
                variant="outlined"
                color="primary"
                hint="标题中的分辨率仅用于初筛，下载后仍会探测实际视频"
                persistent-hint
              />
            </v-col>
            <v-col cols="12" md="6">
              <v-text-field
                v-model.number="form.autoFillCheckIntervalMinutes"
                label="检查间隔（分钟）"
                type="number"
                min="1"
                variant="outlined"
                color="primary"
                hint="到期目标会重新解析元数据、覆盖情况并尝试候选"
                persistent-hint
              />
            </v-col>
          </v-row>

          <v-row dense class="mt-2">
            <v-col cols="12" md="4">
              <v-text-field
                v-model.number="form.autoFillMaxDownloadSizeGb"
                label="单番剧下载体积上限（GB）"
                type="number"
                min="0"
                step="0.1"
                variant="outlined"
                color="primary"
                hint="0 表示不限制；超过上限的资源不会自动下载"
                persistent-hint
              />
            </v-col>
            <v-col cols="12" md="4">
              <v-switch
                v-model="form.autoFillExcludeAiring"
                label="排除连载中的番剧"
                color="primary"
                inset
                hint="开启后，仍在更新/未完结的番剧不会自动检索下载"
                persistent-hint
              />
            </v-col>
            <v-col cols="12" md="4">
              <v-switch
                v-model="form.autoFillAllowQualityFallback"
                label="画质均不符时降低画质匹配"
                color="primary"
                inset
                hint="目标画质没有可用候选时，允许降到更低画质重试"
                persistent-hint
              />
            </v-col>
          </v-row>

          <v-divider class="my-4" />

          <h3 class="text-h6 mb-3 text-primary font-weight-medium">
            <v-icon start color="primary">mdi-subtitles-outline</v-icon>
            全局字幕偏好
          </h3>
          <v-row dense>
            <v-col cols="12" md="6">
              <div class="text-subtitle-2 mb-2">可接受字幕语言</div>
              <v-checkbox
                v-model="form.autoFillSubtitleLanguages"
                value="zh-Hans"
                label="简体中文"
                color="primary"
                density="compact"
                hide-details
              />
              <v-checkbox
                v-model="form.autoFillSubtitleLanguages"
                value="zh-Hant"
                label="繁体中文"
                color="primary"
                density="compact"
                hide-details
              />
            </v-col>
            <v-col cols="12" md="6">
              <div class="text-subtitle-2 mb-2">可接受字幕模式</div>
              <v-checkbox
                v-model="form.autoFillSubtitleModes"
                value="embedded"
                label="内封 / 内嵌"
                color="primary"
                density="compact"
                hide-details
              />
              <v-checkbox
                v-model="form.autoFillSubtitleModes"
                value="external"
                label="外挂字幕"
                color="primary"
                density="compact"
                hide-details
              />
              <v-checkbox
                v-model="form.autoFillSubtitleModes"
                value="unknown"
                label="允许标题未标注字幕模式（下载后仍需验证）"
                color="primary"
                density="compact"
                hide-details
              />
            </v-col>
          </v-row>

          <v-row dense class="mt-2">
            <v-col cols="12" md="6">
              <v-textarea
                v-model="form.autoFillPreferredSubgroups"
                label="优先字幕组"
                variant="outlined"
                color="primary"
                rows="3"
                auto-grow
                hint="每行一个或逗号分隔；满足硬条件后优先选择这些字幕组"
                persistent-hint
              />
            </v-col>
            <v-col cols="12" md="6">
              <v-textarea
                v-model="form.autoFillExcludedSubgroups"
                label="排除字幕组"
                variant="outlined"
                color="primary"
                rows="3"
                auto-grow
                hint="每行一个或逗号分隔；命中则直接淘汰"
                persistent-hint
              />
            </v-col>
          </v-row>

          <v-switch
            v-model="form.autoFillAllowMultiSeasonPack"
            label="允许跨季合集（整包下载，后续仍需验证目标季）"
            color="primary"
            inset
            class="mb-2"
          />
        </v-form>
      </v-card-text>
      <v-card-actions>
        <v-spacer />
        <v-btn variant="outlined" :loading="loading" @click="fetchConfig">
          <v-icon start>mdi-refresh</v-icon>
          重新读取
        </v-btn>
        <v-btn color="primary" :loading="saving" @click="saveConfig">
          <v-icon start>mdi-content-save</v-icon>
          保存配置
        </v-btn>
      </v-card-actions>
    </v-card>

    <v-card>
      <v-card-title class="d-flex flex-wrap align-center ga-2">
        <v-icon start>mdi-progress-clock</v-icon>
        运行状态
        <v-spacer />
        <v-btn size="small" variant="outlined" :loading="statusLoading" @click="fetchStatus">
          <v-icon start>mdi-refresh</v-icon>
          刷新
        </v-btn>
        <v-btn size="small" color="primary" :loading="running" @click="runNow">
          <v-icon start>mdi-play</v-icon>
          立即检查
        </v-btn>
      </v-card-title>
      <v-card-text>
        <div class="d-flex flex-wrap ga-2 mb-4">
          <v-chip v-for="item in statusItems" :key="item.key" :color="item.color" variant="tonal" size="small">
            {{ item.label }} {{ item.count }}
          </v-chip>
          <v-chip v-if="status" size="small" variant="outlined">
            当前层级：{{ status.minRole || 'advanced-user' }}
          </v-chip>
        </div>

        <v-alert v-if="!status?.enabled" type="info" variant="tonal" class="mb-4">
          自动补全当前未启用；保存并开启后，定时任务会按配置同步活跃追番。
        </v-alert>

        <v-table v-if="status?.targets?.length && mdAndUp" density="compact" fixed-header height="520">
          <thead>
            <tr>
              <th>番剧</th>
              <th>状态</th>
              <th>已确认 / 已播出</th>
              <th>候选 / 尝试</th>
              <th>最近尝试</th>
              <th>最后检查</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="target in status.targets" :key="target.id">
              <td>{{ target.animeTitle || target.animeId || '-' }}</td>
              <td>
                <v-chip :color="statusColor(target.status)" size="x-small" variant="tonal">
                  {{ statusLabel(target.status) }}
                </v-chip>
                <div v-if="target.lastError" class="text-caption text-error mt-1" style="max-width: 260px;">
                  {{ target.lastError }}
                </div>
              </td>
              <td>{{ target.coveredEpisodes ?? 0 }} / {{ target.totalEpisodes ?? '-' }}</td>
              <td>
                <div class="text-caption">候选 {{ target.candidateCount ?? 0 }}（可用 {{ target.eligibleCandidateCount ?? 0 }}）</div>
                <div class="text-caption text-medium-emphasis">尝试 {{ target.attemptCount ?? 0 }}</div>
                <div
                  v-if="target.activeAttempt"
                  class="text-caption text-primary text-truncate"
                  style="max-width: 220px;"
                  :title="target.activeAttempt.title"
                >
                  进行中：{{ target.activeAttempt.title }}
                </div>
              </td>
              <td>
                <template v-if="target.latestAttempt">
                  <div class="text-caption">{{ target.latestAttempt.title }}</div>
                  <div class="text-caption text-medium-emphasis d-flex flex-wrap align-center ga-1 mt-1">
                    <v-chip :color="attemptStatusColor(target.latestAttempt.status)" size="x-small" variant="tonal">
                      {{ attemptStatusLabel(target.latestAttempt.status) }}
                    </v-chip>
                    <span>{{ target.latestAttempt.subgroupName || '-' }}</span>
                  </div>
                  <div v-if="displayAttempt(target)" class="mt-1" style="min-width: 180px;">
                    <v-progress-linear
                      :model-value="attemptPercent(displayAttempt(target))"
                      :color="attemptStatusColor(displayAttempt(target).status)"
                      height="5"
                      rounded
                    />
                    <div class="text-caption text-medium-emphasis mt-1">
                      {{ formatAttemptProgress(displayAttempt(target)) }}
                    </div>
                    <div v-if="attemptProgressAt(displayAttempt(target))" class="text-caption text-medium-emphasis">
                      进度更新 {{ formatDateTime(attemptProgressAt(displayAttempt(target)), '-') }}
                    </div>
                  </div>
                </template>
                <span v-else class="text-medium-emphasis">-</span>
              </td>
              <td>{{ formatDateTime(target.lastCheckedAt, '-') }}</td>
              <td>
                <v-btn size="small" variant="tonal" color="primary" @click="openDetail(target)">
                  <v-icon start>mdi-eye-outline</v-icon>
                  详情
                </v-btn>
              </td>
            </tr>
          </tbody>
        </v-table>
        <div v-else-if="status?.targets?.length" class="d-flex flex-column ga-3">
          <v-card v-for="target in status.targets" :key="target.id" variant="outlined">
            <v-card-text class="pa-3">
              <div class="d-flex align-start ga-2">
                <div class="flex-grow-1" style="min-width: 0;">
                  <div class="font-weight-medium text-body-2" style="word-break: break-word;">
                    {{ target.animeTitle || target.animeId || '-' }}
                  </div>
                  <div class="d-flex flex-wrap align-center ga-2 mt-2">
                    <v-chip :color="statusColor(target.status)" size="x-small" variant="tonal">
                      {{ statusLabel(target.status) }}
                    </v-chip>
                    <span class="text-caption text-medium-emphasis">
                      已确认 {{ target.coveredEpisodes ?? 0 }} / {{ target.totalEpisodes ?? '-' }}
                    </span>
                  </div>
                  <div class="text-caption text-medium-emphasis mt-2">
                    候选 {{ target.candidateCount ?? 0 }}（可用 {{ target.eligibleCandidateCount ?? 0 }}）
                    · 尝试 {{ target.attemptCount ?? 0 }}
                  </div>
                  <div v-if="target.activeAttempt" class="text-caption text-primary mt-1" style="word-break: break-word;">
                    进行中：{{ target.activeAttempt.title }}
                  </div>
                  <div v-if="target.latestAttempt" class="text-caption text-medium-emphasis mt-1" style="word-break: break-word;">
                    最近：{{ target.latestAttempt.title }}
                  </div>
                  <div v-if="displayAttempt(target)" class="mt-2">
                    <v-progress-linear
                      :model-value="attemptPercent(displayAttempt(target))"
                      :color="attemptStatusColor(displayAttempt(target).status)"
                      height="6"
                      rounded
                    />
                    <div class="text-caption text-medium-emphasis mt-1">
                      {{ formatAttemptProgress(displayAttempt(target)) }}
                    </div>
                    <div v-if="attemptProgressAt(displayAttempt(target))" class="text-caption text-medium-emphasis">
                      进度更新 {{ formatDateTime(attemptProgressAt(displayAttempt(target)), '-') }}
                    </div>
                  </div>
                  <div v-if="target.lastError" class="text-caption text-error mt-1" style="word-break: break-word;">
                    {{ target.lastError }}
                  </div>
                  <div class="text-caption text-medium-emphasis mt-1">
                    最后检查 {{ formatDateTime(target.lastCheckedAt, '-') }}
                  </div>
                </div>
                <v-btn size="small" variant="tonal" color="primary" @click="openDetail(target)">
                  <v-icon start>mdi-eye-outline</v-icon>
                  详情
                </v-btn>
              </div>
            </v-card-text>
          </v-card>
        </div>
        <v-alert v-else type="info" variant="tonal">
          暂无自动补全目标。启用后，高级用户及以上的活跃追番会自动出现在这里。
        </v-alert>
      </v-card-text>
    </v-card>

    <v-dialog v-model="detailOpen" max-width="1280" :fullscreen="!mdAndUp" scrollable>
      <v-card>
        <v-card-title class="d-flex flex-wrap align-center ga-2 auto-fill-dialog-header">
          <v-icon start>mdi-television-play</v-icon>
          <span class="text-truncate auto-fill-dialog-title">
            {{ detailTarget?.animeTitle || '番剧自动补全详情' }}
          </span>
          <v-chip v-if="detailTarget" :color="statusColor(detailTarget.status)" size="small" variant="tonal">
            {{ statusLabel(detailTarget.status) }}
          </v-chip>
          <v-spacer />
          <v-btn
            v-if="detailTarget"
            size="small"
            :color="detailTarget.status === 'IGNORED' ? 'primary' : 'warning'"
            variant="tonal"
            :loading="ignoreLoading"
            @click="toggleIgnored"
          >
            <v-icon start>{{ detailTarget.status === 'IGNORED' ? 'mdi-play-circle-outline' : 'mdi-eye-off-outline' }}</v-icon>
            {{ detailTarget.status === 'IGNORED' ? '取消忽略' : '忽略此剧' }}
          </v-btn>
          <v-btn icon="mdi-close" variant="text" size="small" @click="detailOpen = false" />
        </v-card-title>
        <v-card-subtitle v-if="detailTarget" class="pb-2 auto-fill-dialog-subtitle">
          <div class="d-flex flex-wrap align-center ga-3 text-caption">
            <span>已确认 {{ detailTarget.coveredEpisodes ?? 0 }} / 已播出 {{ detailTarget.totalEpisodes ?? '-' }}</span>
            <span>候选 {{ detailTarget.candidateCount ?? 0 }}（符合规则 {{ detailTarget.eligibleCandidateCount ?? 0 }}）</span>
            <span>尝试 {{ detailTarget.attemptCount ?? 0 }}</span>
            <span>最后检查 {{ formatDateTime(detailTarget.lastCheckedAt, '-') }}</span>
            <v-chip v-if="detailTarget.activeAttempt" size="x-small" color="primary" variant="tonal">
              进行中：{{ detailTarget.activeAttempt.title }}
            </v-chip>
          </div>
          <v-alert v-if="detailTarget.lastError" type="warning" variant="tonal" density="compact" class="mt-2">
            {{ detailTarget.lastError }}
          </v-alert>
        </v-card-subtitle>
        <v-tabs v-model="detailTab" color="primary" density="compact" class="auto-fill-dialog-tabs">
          <v-tab value="candidates">候选 ({{ detailCandidates.length }})</v-tab>
          <v-tab value="attempts">尝试记录 ({{ detailAttempts.length }})</v-tab>
          <v-tab value="logs">详细日志 ({{ detailLogs.length }})</v-tab>
        </v-tabs>
        <v-divider class="flex-shrink-0" />
        <v-card-text class="auto-fill-detail-body">
          <div class="d-flex flex-wrap align-center ga-2 mb-3">
            <v-btn size="small" variant="outlined" :loading="detailLoading" @click="fetchDetail(detailTargetId)">
              <v-icon start>mdi-refresh</v-icon>
              刷新详情
            </v-btn>
            <v-btn size="small" color="primary" variant="tonal" :loading="detailRefreshing" @click="refreshDetailCandidates">
              <v-icon start>mdi-magnify-scan</v-icon>
              重新检索候选
            </v-btn>
            <span class="text-caption text-medium-emphasis">
              “切换到此候选”会取消当前活跃下载并立即启动新候选；“重新检索候选”只刷新列表，不影响当前下载。
            </span>
          </div>

          <v-window v-model="detailTab">
            <v-window-item value="candidates">
              <div v-if="detailCandidates.length" class="d-flex flex-wrap align-center ga-2 mb-3">
                <v-btn-toggle v-model="candidateFilter" density="compact" mandatory variant="outlined" color="primary" class="flex-wrap">
                  <v-btn value="all" size="small">全部 {{ detailCandidates.length }}</v-btn>
                  <v-btn value="eligible" size="small">符合规则 {{ detailTarget?.eligibleCandidateCount ?? 0 }}</v-btn>
                  <v-btn value="rejected" size="small">已淘汰 {{ rejectedCandidateCount }}</v-btn>
                </v-btn-toggle>
              </div>
              <div v-if="visibleCandidates.length" class="d-flex flex-column ga-3">
                <v-card v-for="candidate in visibleCandidates" :key="candidate.id" variant="outlined">
                  <v-card-text class="pa-3">
                    <div class="d-flex align-start ga-3 candidate-row">
                      <v-chip
                        size="small"
                        :color="candidate.eligible ? (candidate.canSelect ? 'primary' : 'grey') : 'error'"
                        variant="tonal"
                      >
                        #{{ candidate.rankNo }}
                      </v-chip>
                      <div class="flex-grow-1" style="min-width: 0;">
                        <div class="font-weight-medium text-body-2" style="word-break: break-word;">
                          {{ candidate.title }}
                        </div>
                        <div class="d-flex flex-wrap align-center ga-2 mt-2">
                          <v-chip :color="candidate.eligible ? 'success' : 'error'" size="x-small" variant="tonal">
                            {{ candidate.eligible ? '符合规则' : '已淘汰' }}
                          </v-chip>
                          <v-chip v-if="candidate.resolution" size="x-small" variant="outlined">
                            {{ candidate.resolution }}P
                          </v-chip>
                          <v-chip v-if="candidate.score" size="x-small" variant="outlined">
                            评分 {{ candidate.score }}
                          </v-chip>
                          <span class="text-caption text-medium-emphasis">{{ candidate.subgroupName || '未知字幕组' }}</span>
                          <span v-if="candidate.fileSize" class="text-caption text-medium-emphasis">{{ candidate.fileSize }}</span>
                          <span v-if="candidate.publishDate" class="text-caption text-medium-emphasis">{{ candidate.publishDate }}</span>
                        </div>
                        <div class="text-caption mt-2">
                          <span class="text-medium-emphasis">规则：</span>{{ candidate.reasonText }}
                        </div>
                        <div class="text-caption mt-1">
                          <span class="text-medium-emphasis">匹配集：</span>{{ formatEpisodes(candidate.matchedEpisodes) }}
                          <span v-if="candidate.eligible" class="ml-2">
                            <span class="text-medium-emphasis">本次补齐：</span>{{ formatEpisodes(candidate.plannedEpisodes) }}
                          </span>
                          <span v-if="candidate.languages?.length" class="ml-2">
                            <span class="text-medium-emphasis">字幕：</span>{{ formatSubtitleMeta(candidate) }}
                          </span>
                        </div>
                        <div v-if="candidate.latestAttempt" class="text-caption mt-1 d-flex flex-wrap align-center ga-1">
                          <span class="text-medium-emphasis">最近尝试：</span>
                          <v-chip :color="attemptStatusColor(candidate.latestAttempt.status)" size="x-small" variant="tonal">
                            {{ attemptStatusLabel(candidate.latestAttempt.status) }}
                          </v-chip>
                          <span v-if="candidate.latestAttempt.errorMessage" class="text-error">
                            {{ candidate.latestAttempt.errorMessage }}
                          </span>
                        </div>
                      </div>
                      <div class="d-flex flex-column ga-2 align-end candidate-actions">
                        <v-btn
                          v-if="candidate.attemptActive"
                          size="small"
                          color="primary"
                          variant="tonal"
                          disabled
                        >
                          当前尝试中
                        </v-btn>
                        <v-btn
                          v-else-if="candidate.canSelect"
                          size="small"
                          color="primary"
                          :loading="detailSwitchingId === candidate.id"
                          @click="askSwitch(candidate)"
                        >
                          <v-icon start>mdi-swap-horizontal</v-icon>
                          切换到此候选
                        </v-btn>
                        <v-btn v-else size="small" variant="outlined" disabled>
                          {{ candidate.eligible ? (candidate.plannedEpisodes?.length ? '不可切换' : '无新增缺失集') : '未通过规则' }}
                        </v-btn>
                        <div class="d-flex ga-1">
                          <v-btn size="x-small" variant="text" @click="copyText(candidate.magnet)">复制磁力</v-btn>
                          <v-btn
                            v-if="candidate.pageUrl"
                            size="x-small"
                            variant="text"
                            :href="candidate.pageUrl"
                            target="_blank"
                            rel="noopener"
                          >
                            资源页
                          </v-btn>
                        </div>
                      </div>
                    </div>
                  </v-card-text>
                </v-card>
              </div>
              <v-alert v-else-if="detailCandidates.length" type="info" variant="tonal">
                当前筛选条件下没有候选。
              </v-alert>
              <v-alert v-else type="info" variant="tonal">
                还没有候选快照。点击“重新检索候选”立即搜索；自动调度在目标到期且没有活跃尝试时也会刷新候选。
              </v-alert>
            </v-window-item>

            <v-window-item value="attempts">
              <div v-if="detailAttempts.length" class="d-flex flex-column ga-3">
                <v-card v-for="attempt in detailAttempts" :key="attempt.id" variant="outlined">
                  <v-card-text class="pa-3">
                    <div class="d-flex align-start ga-2 attempt-row">
                      <div class="flex-grow-1" style="min-width: 0;">
                        <div class="d-flex flex-wrap align-center ga-2">
                          <v-chip :color="attemptStatusColor(attempt.status)" size="small" variant="tonal">
                            {{ attemptStatusLabel(attempt.status) }}
                          </v-chip>
                          <span class="text-caption text-medium-emphasis">
                            尝试 #{{ attempt.id }} · {{ formatDateTime(attempt.createdAt, '-') }}
                          </span>
                        </div>
                        <div class="font-weight-medium text-body-2 mt-2" style="word-break: break-word;">
                          {{ attempt.title }}
                        </div>
                        <div class="text-caption mt-1">
                          <span class="text-medium-emphasis">补齐集数：</span>{{ formatEpisodes(attempt.plannedEpisodes) }}
                          <span class="ml-2 text-medium-emphasis">评分：{{ attempt.score ?? '-' }}</span>
                          <span class="ml-2 text-medium-emphasis">字幕组：{{ attempt.subgroupName || '-' }}</span>
                        </div>
                        <div v-if="attempt.errorMessage" class="text-caption text-error mt-1">
                          {{ attempt.errorMessage }}
                        </div>
                        <div v-if="attempt.downloadTask" class="auto-task-box mt-2">
                          <div class="d-flex flex-wrap align-center ga-2 text-caption">
                            <span class="font-weight-medium">下载任务 #{{ attempt.downloadTask.id }}</span>
                            <v-chip
                              :color="taskStatusColor(attempt.downloadTask.status)"
                              size="x-small"
                              variant="tonal"
                            >
                              {{ formatTaskStatus(attempt.downloadTask.status) }}
                            </v-chip>
                            <span>{{ attempt.downloadTask.progressPercent ?? 0 }}%</span>
                            <span>
                              {{ formatBytes(attempt.downloadTask.downloadedBytes, '0 B') }}
                              / {{ formatBytes(attempt.downloadTask.totalBytes, '-') }}
                            </span>
                            <span v-if="attempt.downloadTask.speedText">{{ attempt.downloadTask.speedText }}</span>
                          </div>
                          <div v-if="attempt.downloadTask.errorMessage" class="text-caption text-error mt-1">
                            {{ attempt.downloadTask.errorMessage }}
                          </div>
                        </div>
                        <div v-else-if="attempt.progressPercent != null || attempt.downloadedBytes != null" class="auto-task-box mt-2">
                          <div class="d-flex flex-wrap align-center ga-2 text-caption">
                            <span class="font-weight-medium">历史下载进度</span>
                            <v-chip :color="attemptStatusColor(attempt.status)" size="x-small" variant="tonal">
                              {{ attemptStatusLabel(attempt.status) }}
                            </v-chip>
                            <span>{{ formatAttemptProgress(attempt) }}</span>
                          </div>
                          <v-progress-linear
                            :model-value="attemptPercent(attempt)"
                            :color="attemptStatusColor(attempt.status)"
                            height="5"
                            rounded
                            class="mt-2"
                          />
                          <div v-if="attemptProgressAt(attempt)" class="text-caption text-medium-emphasis mt-1">
                            进度更新 {{ formatDateTime(attemptProgressAt(attempt), '-') }}
                          </div>
                        </div>
                        <div class="text-caption text-medium-emphasis mt-1">
                          更新 {{ formatDateTime(attempt.updatedAt, '-') }}
                          <span v-if="attempt.finishedAt"> · 结束 {{ formatDateTime(attempt.finishedAt, '-') }}</span>
                        </div>
                      </div>
                      <div class="d-flex flex-column ga-1 attempt-actions">
                        <v-btn size="x-small" variant="text" @click="copyText(attempt.magnet)">复制磁力</v-btn>
                        <v-btn
                          v-if="attempt.pageUrl"
                          size="x-small"
                          variant="text"
                          :href="attempt.pageUrl"
                          target="_blank"
                          rel="noopener"
                        >
                          资源页
                        </v-btn>
                      </div>
                    </div>
                  </v-card-text>
                </v-card>
              </div>
              <v-alert v-else type="info" variant="tonal">暂无尝试记录。</v-alert>
            </v-window-item>

            <v-window-item value="logs">
              <div v-if="detailLogs.length" class="d-flex flex-column ga-3">
                <div v-for="entry in detailLogs" :key="entry.id" class="d-flex ga-3">
                  <v-chip :color="logLevelColor(entry.level)" size="x-small" variant="tonal" class="mt-1">
                    {{ logLevelLabel(entry.level) }}
                  </v-chip>
                  <div class="flex-grow-1" style="min-width: 0;">
                    <div class="d-flex flex-wrap align-center ga-2">
                      <span class="font-weight-medium text-body-2">{{ eventLabels[entry.event] || entry.event }}</span>
                      <span class="text-caption text-medium-emphasis">{{ formatDateTime(entry.createdAt, '-') }}</span>
                      <span v-if="entry.attemptId" class="text-caption text-medium-emphasis">尝试 #{{ entry.attemptId }}</span>
                    </div>
                    <div class="text-body-2 mt-1" style="word-break: break-word;">{{ entry.message }}</div>
                    <pre v-if="entry.detail" class="auto-log-pre text-caption mt-1">{{ entry.detail }}</pre>
                  </div>
                </div>
              </div>
              <v-alert v-else type="info" variant="tonal">暂无日志。</v-alert>
            </v-window-item>
          </v-window>
        </v-card-text>
        <v-card-actions class="flex-shrink-0">
          <v-spacer />
          <v-btn variant="text" @click="detailOpen = false">关闭</v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <v-dialog v-model="switchConfirmOpen" max-width="640">
      <v-card v-if="confirmCandidate">
        <v-card-title class="text-subtitle-1 font-weight-medium">
          <v-icon start color="warning">mdi-swap-horizontal</v-icon>
          确认切换候选
        </v-card-title>
        <v-card-text>
          <div class="text-body-2 mb-2">将使用以下候选启动下载：</div>
          <div class="font-weight-medium mb-3" style="word-break: break-word;">{{ confirmCandidate.title }}</div>
          <div class="text-caption text-medium-emphasis mb-3">
            计划补齐：{{ formatEpisodes(confirmCandidate.plannedEpisodes) }}
            <span v-if="confirmCandidate.subgroupName"> · {{ confirmCandidate.subgroupName }}</span>
          </div>
          <v-alert v-if="detailTarget?.activeAttempt" type="warning" variant="tonal" density="compact">
            当前活跃尝试“{{ detailTarget.activeAttempt.title }}”会被取消，随后立即启动新候选。
          </v-alert>
          <v-alert v-else type="info" variant="tonal" density="compact">
            当前没有活跃尝试，确认后将立即启动该候选的下载。
          </v-alert>
        </v-card-text>
        <v-card-actions>
          <v-spacer />
          <v-btn variant="text" @click="confirmCandidate = null">取消</v-btn>
          <v-btn color="primary" :loading="detailSwitchingId === confirmCandidate.id" @click="confirmSwitch">
            确认切换
          </v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>
  </div>
</template>

<style scoped>
.auto-log-pre {
  white-space: pre-wrap;
  word-break: break-word;
  font-family: ui-monospace, SFMono-Regular, Consolas, 'Liberation Mono', monospace;
  background: rgba(128, 128, 128, 0.08);
  border-radius: 6px;
  padding: 8px;
  margin: 0;
}

.auto-task-box {
  background: rgba(128, 128, 128, 0.08);
  border-radius: 6px;
  padding: 8px;
}

.auto-fill-dialog-title {
  max-width: 760px;
}

.auto-fill-dialog-header,
.auto-fill-dialog-subtitle,
.auto-fill-dialog-tabs {
  flex-shrink: 0;
}

.auto-fill-detail-body {
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
}

@media (max-width: 959px) {
  .auto-fill-dialog-title {
    flex: 1 1 100%;
    max-width: 100%;
  }

  .auto-fill-detail-body {
    min-height: 0;
    max-height: none;
  }

  .candidate-row,
  .attempt-row {
    flex-direction: column;
  }

  .candidate-actions,
  .attempt-actions {
    width: 100%;
    align-items: stretch !important;
  }

  .candidate-actions .v-btn,
  .attempt-actions .v-btn {
    width: 100%;
  }

  .auto-log-pre {
    font-size: 12px;
  }
}
</style>
