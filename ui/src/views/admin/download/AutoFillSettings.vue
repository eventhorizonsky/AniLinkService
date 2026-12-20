<script setup>
import { computed, onMounted, ref } from 'vue'
import { showAppMessage } from '../../../utils/ui-feedback'
import { formatDateTime } from '../../../utils/format'
import { getSiteConfig, saveSiteConfig } from '../../../api/site'
import { getLibraries } from '../../../api/media'
import { getAutoFillStatus, runAutoFillNow } from '../../../api/download'

const loading = ref(false)
const saving = ref(false)
const running = ref(false)
const statusLoading = ref(false)
const libraries = ref([])
const status = ref(null)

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
    ERROR: '异常',
  }
  return map[value] || value || '-'
}

const statusColor = (value) => {
  if (value === 'COMPLETED') return 'success'
  if (value === 'ERROR') return 'error'
  if (value === 'PAUSED') return 'default'
  if (value === 'DOWNLOADING' || value === 'VERIFYING') return 'info'
  return 'primary'
}

const splitList = (value) =>
  String(value || '')
    .split(/[\n,，]+/)
    .map((item) => item.trim())
    .filter(Boolean)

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
    }
  } catch (error) {
    console.error('获取自动补全配置失败:', error)
    showAppMessage(error.response?.data?.msg || '获取自动补全配置失败', 'error')
  } finally {
    loading.value = false
  }
}

const saveConfig = async () => {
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

        <v-form :disabled="loading">
          <v-switch
            v-model="form.autoFillEnabled"
            label="启用自动补全追番"
            color="primary"
            inset
            class="mb-4"
            hint="关闭后不会创建新的自动补全目标，也不会启动新的候选下载"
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

        <v-table v-if="status?.targets?.length" density="compact" fixed-header height="420">
          <thead>
            <tr>
              <th>番剧</th>
              <th>状态</th>
              <th>已确认 / 已播出</th>
              <th>最近尝试</th>
              <th>最后检查</th>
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
                <template v-if="target.latestAttempt">
                  <div class="text-caption">{{ target.latestAttempt.title }}</div>
                  <div class="text-caption text-medium-emphasis">
                    {{ target.latestAttempt.status }} · {{ target.latestAttempt.subgroupName || '-' }}
                  </div>
                </template>
                <span v-else class="text-medium-emphasis">-</span>
              </td>
              <td>{{ formatDateTime(target.lastCheckedAt, '-') }}</td>
            </tr>
          </tbody>
        </v-table>
        <v-alert v-else type="info" variant="tonal">
          暂无自动补全目标。启用后，高级用户及以上的活跃追番会自动出现在这里。
        </v-alert>
      </v-card-text>
    </v-card>
  </div>
</template>
