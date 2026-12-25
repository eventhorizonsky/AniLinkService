<script setup>
import { computed, ref, onMounted, watch, onBeforeUnmount } from 'vue'
import { askAppConfirm, showAppMessage } from '../../../utils/ui-feedback'
import MediaRematchDialog from '../../../components/admin/media/MediaRematchDialog.vue'
import IgnoreRulesDialog from '../../../components/admin/media/IgnoreRulesDialog.vue'
import SubtitleManager from '../../../components/admin/media/SubtitleManager.vue'
import { formatFileSize, formatDurationHuman } from '../../../utils/format'
import { getMatchStatusMeta } from '../../../utils/mediaMatchStatus'
import {
  getLibraries,
  getMediaFiles,
  removeMediaFile,
  reprocessMediaFileMetadata,
  unmatchMediaFile,
  ignoreMediaFile,
  unignoreMediaFile,
  ignoreMediaDirectory,
  batchIgnoreMediaFiles,
  batchUnignoreMediaFiles,
  batchUnmatchMediaFiles
} from '../../../api/media'
import { useServerPagination } from '../../../composables/useServerPagination'

const mediaFiles = ref([])
const detailDialog = ref(false)
const selectedLibraryId = ref(null)
const searchKeyword = ref('')
const statusFilter = ref(null)
const mediaLibraries = ref([])
const reprocessingLibraryId = ref(null)
const rematchDialog = ref(false)
const rematchTargetFile = ref(null)
const ignoreRulesDialog = ref(false)
const subtitleDialog = ref(false)
const selectedFileForSubtitle = ref(null)
const selectedFile = ref(null)
const selectedIds = ref([])
const batchLoading = ref(false)
let refreshTimer = null

const statusOptions = [
  { title: '全部状态（不含已忽略）', value: null },
  { title: '已匹配', value: 'MATCHED' },
  { title: '未找到匹配', value: 'NO_MATCH_FOUND' },
  { title: '未匹配', value: 'UNMATCHED' },
  { title: '手动未匹配', value: 'MANUALLY_UNMATCHED' },
  { title: '已忽略', value: 'IGNORED' }
]

const {
  page,
  pageSize,
  totalElements,
  pageCount,
  loading,
  onOptionsChange,
  fetchPage
} = useServerPagination({
  pageSize: 10,
  fetchFn: async (query) => {
    try {
      const params = {
        page: query.page,
        pageSize: query.pageSize
      }
      if (selectedLibraryId.value) {
        params.libraryId = selectedLibraryId.value
      }
      if (searchKeyword.value.trim()) {
        params.keyword = searchKeyword.value.trim()
      }
      if (statusFilter.value !== null) {
        params.status = statusFilter.value
      }

      const res = await getMediaFiles(params)
      if (res?.code === 200 && res?.data) {
        mediaFiles.value = res.data.content || []
        const visibleIds = new Set(mediaFiles.value.map((item) => item.id))
        selectedIds.value = selectedIds.value.filter((id) => visibleIds.has(id))
      }
      return res
    } catch (error) {
      console.error('获取媒体文件失败:', error)
      return null
    }
  }
})

watch([page, pageSize], () => {
  fetchPage()
})

const reloadFromFirstPage = () => {
  if (page.value === 1) {
    fetchPage()
  } else {
    page.value = 1
  }
}

const selectedCount = computed(() => selectedIds.value.length)
const pageAllSelected = computed(
  () => mediaFiles.value.length > 0 && mediaFiles.value.every((item) => selectedIds.value.includes(item.id))
)

const toggleSelect = (id, checked) => {
  if (checked) {
    if (!selectedIds.value.includes(id)) {
      selectedIds.value = [...selectedIds.value, id]
    }
  } else {
    selectedIds.value = selectedIds.value.filter((item) => item !== id)
  }
}

const toggleSelectAllPage = (checked) => {
  const pageIds = mediaFiles.value.map((item) => item.id)
  if (checked) {
    selectedIds.value = Array.from(new Set([...selectedIds.value, ...pageIds]))
  } else {
    selectedIds.value = selectedIds.value.filter((id) => !pageIds.includes(id))
  }
}

const clearSelection = () => {
  selectedIds.value = []
}

const headers = [
  { title: '', key: 'select', sortable: false, width: '44px' },
  { title: '文件名', key: 'fileName', width: '30%' },
  { title: '大小', key: 'size', width: '10%' },
  { title: '状态', key: 'metadataFetched', width: '10%' },
  { title: '弹幕匹配', key: 'matchStatus', width: '10%' },
  { title: '视频编码', key: 'videoCodec', width: '12%' },
  { title: '分辨率', key: 'resolution', width: '12%' },
  { title: '操作', key: 'actions', width: '30%', sortable: false }
]

// 获取媒体库列表
const fetchLibraries = async () => {
  try {
    const res = await getLibraries()
    if (res?.code === 200) {
      mediaLibraries.value = res.data || []
    }
  } catch (error) {
    console.error('获取媒体库失败:', error)
  }
}

// 打开重新匹配弹窗
const openRematchDialog = (file) => {
  rematchTargetFile.value = file
  rematchDialog.value = true
}

const closeRematchDialog = () => {
  rematchDialog.value = false
  rematchTargetFile.value = null
}

const handleRematchApplied = async () => {
  await fetchPage()
}

const openSubtitleManager = (file) => {
  selectedFileForSubtitle.value = file
  subtitleDialog.value = true
}

const closeSubtitleDialog = () => {
  subtitleDialog.value = false
  selectedFileForSubtitle.value = null
}

// 查看文件详情
const viewFileDetail = (file) => {
  selectedFile.value = { ...file }
  detailDialog.value = true
}

// 删除文件
const deleteFile = async (fileId, deletePhysicalFile = false) => {
  const confirmed = await askAppConfirm({
    title: '删除文件',
    message: `确定要删除此文件${deletePhysicalFile ? '及其物理文件' : ''}吗？`,
    color: 'error'
  })
  if (!confirmed) {
    return
  }

  loading.value = true
  try {
    const res = await removeMediaFile(fileId, { deleteFile: deletePhysicalFile })
    if (res?.code === 200) {
      showAppMessage('删除成功', 'success')
      reloadFromFirstPage()
    } else {
      showAppMessage(res?.msg || '删除失败', 'error')
    }
  } catch (error) {
    showAppMessage('删除失败: ' + (error.response?.data?.msg || error.message), 'error')
  } finally {
    loading.value = false
  }
}

const apiErrorMessage = (error) => error.response?.data?.msg || error.message

// 设为手动未匹配
const handleUnmatch = async (file) => {
  const confirmed = await askAppConfirm({
    title: '设为未匹配',
    message: `确定清空「${file.fileName}」的番剧/剧集匹配吗？之后自动匹配和定时重匹配都不会再处理它，可随时手动重新匹配。`,
    color: 'warning'
  })
  if (!confirmed) return

  loading.value = true
  try {
    const res = await unmatchMediaFile(file.id)
    if (res?.code === 200) {
      showAppMessage(res.msg || '已设为未匹配', 'success')
      fetchPage()
    } else {
      showAppMessage(res?.msg || '设为未匹配失败', 'error')
    }
  } catch (error) {
    showAppMessage('设为未匹配失败: ' + apiErrorMessage(error), 'error')
  } finally {
    loading.value = false
  }
}

// 忽略单个文件
const handleIgnore = async (file) => {
  const confirmed = await askAppConfirm({
    title: '忽略文件',
    message: `确定忽略「${file.fileName}」吗？忽略后它不会出现在默认列表，也不会参与元数据提取和自动匹配，可随时在“已忽略”筛选中取消忽略。`,
    color: 'warning'
  })
  if (!confirmed) return

  loading.value = true
  try {
    const res = await ignoreMediaFile(file.id)
    if (res?.code === 200) {
      showAppMessage(res.msg || '已忽略文件', 'success')
      fetchPage()
    } else {
      showAppMessage(res?.msg || '忽略失败', 'error')
    }
  } catch (error) {
    showAppMessage('忽略失败: ' + apiErrorMessage(error), 'error')
  } finally {
    loading.value = false
  }
}

// 取消忽略单个文件
const handleUnignore = async (file) => {
  loading.value = true
  try {
    const res = await unignoreMediaFile(file.id)
    if (res?.code === 200) {
      showAppMessage(res.msg || '已取消忽略', 'success')
      fetchPage()
    } else {
      showAppMessage(res?.msg || '取消忽略失败', 'error')
    }
  } catch (error) {
    showAppMessage('取消忽略失败: ' + apiErrorMessage(error), 'error')
  } finally {
    loading.value = false
  }
}

// 忽略文件所在目录
const handleIgnoreDirectory = async (file) => {
  const confirmed = await askAppConfirm({
    title: '忽略所在目录',
    message: `确定为「${file.fileName}」所在目录创建忽略规则吗？该目录下所有视频都会被忽略，可随时在“忽略规则”中删除或停用该规则。`,
    color: 'warning'
  })
  if (!confirmed) return

  loading.value = true
  try {
    const res = await ignoreMediaDirectory(file.id)
    if (res?.code === 200) {
      showAppMessage(res.msg || '已忽略所在目录', 'success')
      fetchPage()
    } else {
      showAppMessage(res?.msg || '忽略目录失败', 'error')
    }
  } catch (error) {
    showAppMessage('忽略目录失败: ' + apiErrorMessage(error), 'error')
  } finally {
    loading.value = false
  }
}

const runBatch = async (action, { title, message, successLabel }) => {
  if (selectedIds.value.length === 0) return
  const confirmed = await askAppConfirm({
    title,
    message: `${message}（已选 ${selectedIds.value.length} 个文件）`,
    color: 'warning'
  })
  if (!confirmed) return

  batchLoading.value = true
  try {
    const res = await action([...selectedIds.value])
    if (res?.code === 200) {
      const data = res.data || {}
      const skipped = data.skippedIds?.length || 0
      const errorCount = data.errors?.length || 0
      let text = `${successLabel}：成功 ${data.affected ?? 0} 个`
      if (skipped > 0) text += `，跳过 ${skipped} 个`
      if (errorCount > 0) text += `，失败 ${errorCount} 个`
      showAppMessage(text, errorCount > 0 ? 'warning' : 'success')
      selectedIds.value = []
      fetchPage()
    } else {
      showAppMessage(res?.msg || '操作失败', 'error')
    }
  } catch (error) {
    showAppMessage('操作失败: ' + apiErrorMessage(error), 'error')
  } finally {
    batchLoading.value = false
  }
}

const handleBatchIgnore = () => runBatch(batchIgnoreMediaFiles, {
  title: '批量忽略',
  message: '忽略所选文件后，它们不会出现在默认列表，也不会参与元数据提取和自动匹配，可随时取消忽略。',
  successLabel: '批量忽略完成'
})

const handleBatchUnignore = () => runBatch(batchUnignoreMediaFiles, {
  title: '批量取消忽略',
  message: '取消所选文件的忽略状态后，不再命中其他规则的文件会重新进入匹配队列。',
  successLabel: '批量取消忽略完成'
})

const handleBatchUnmatch = () => runBatch(batchUnmatchMediaFiles, {
  title: '批量设为未匹配',
  message: '清空所选文件的番剧/剧集匹配后，它们不会被自动匹配队列再次处理。',
  successLabel: '批量设为未匹配完成'
})

const handleRulesChanged = () => {
  selectedIds.value = []
  reloadFromFirstPage()
}

// 批量重新获取元数据
const reprocessMetadata = async (libraryId) => {
  if (!libraryId) {
    showAppMessage('请先选择媒体库', 'warning')
    return
  }

  const confirmed = await askAppConfirm({
    title: '重新获取元数据',
    message: '确定要重新获取此媒体库中所有文件的元数据吗？',
    color: 'warning'
  })
  if (!confirmed) {
    return
  }

  reprocessingLibraryId.value = libraryId
  try {
    const res = await reprocessMediaFileMetadata(libraryId)
    if (res?.code === 200) {
      showAppMessage('已提交重新获取任务', 'success')
      // 延迟刷新文件列表，等待后台任务状态更新（保存句柄以便卸载时清理）
      clearTimeout(refreshTimer)
      refreshTimer = setTimeout(() => {
        reloadFromFirstPage()
      }, 5000)
    } else {
      showAppMessage(res?.msg || '提交任务失败', 'error')
    }
  } catch (error) {
    showAppMessage('提交任务失败: ' + (error.response?.data?.msg || error.message), 'error')
  } finally {
    reprocessingLibraryId.value = null
  }
}
onBeforeUnmount(() => {
  clearTimeout(refreshTimer)
  refreshTimer = null
})

// 获取分辨率
const getResolution = (file) => {
  if (file.width && file.height) {
    return `${file.width}x${file.height}`
  }
  return '-'
}

// 库选择变化
const handleLibraryChange = () => {
  reloadFromFirstPage()
}

const handleFilterSearch = () => {
  reloadFromFirstPage()
}

const resetFilters = () => {
  searchKeyword.value = ''
  statusFilter.value = null
  selectedLibraryId.value = null
  reloadFromFirstPage()
}

onMounted(() => {
  fetchLibraries()
  fetchPage()
})
</script>

<template>
  <div>
    <!-- 操作工具栏 -->
    <v-card class="mb-4">
      <v-card-title class="d-flex align-center ga-2">
        <i class="mdi mdi-file-video-outline" style="color: var(--al-accent);"></i>
        文件搜索
      </v-card-title>
      <v-card-text class="pa-4">
        <v-row dense class="align-center">
          <v-col cols="12" md="3">
            <v-select
              v-model="selectedLibraryId"
              :items="mediaLibraries"
              item-title="name"
              item-value="id"
              label="媒体库"
              variant="outlined"
              density="compact"
              hide-details
              @update:model-value="handleLibraryChange"
              clearable
            />
          </v-col>
          <v-col cols="12" md="4">
            <v-text-field
              v-model="searchKeyword"
              label="文件名"
              variant="outlined"
              density="compact"
              prepend-inner-icon="mdi-magnify"
              hide-details
              clearable
              @keyup.enter="handleFilterSearch"
            />
          </v-col>
          <v-col cols="12" md="3">
            <v-select
              v-model="statusFilter"
              :items="statusOptions"
              item-title="title"
              item-value="value"
              label="匹配状态"
              variant="outlined"
              density="compact"
              hide-details
              @update:model-value="handleFilterSearch"
            />
          </v-col>
          <v-col cols="12" md="2" class="d-flex ga-2 justify-md-end">
            <v-btn color="primary" variant="elevated" size="small" @click="handleFilterSearch">查询</v-btn>
            <v-btn color="grey" variant="text" size="small" @click="resetFilters">重置</v-btn>
          </v-col>
          <v-col cols="12" class="d-flex flex-wrap align-center ga-2">
            <v-btn
              v-if="selectedLibraryId"
              color="warning"
              variant="outlined"
              size="small"
              :loading="reprocessingLibraryId === selectedLibraryId"
              @click="reprocessMetadata(selectedLibraryId)"
            >
              <v-icon start>mdi-refresh</v-icon>
              重新获取元数据
            </v-btn>
            <v-btn
              color="secondary"
              variant="outlined"
              size="small"
              @click="ignoreRulesDialog = true"
            >
              <v-icon start>mdi-eye-off-outline</v-icon>
              忽略规则
            </v-btn>
            <template v-if="selectedCount > 0">
              <v-divider vertical class="mx-1" />
              <v-chip size="small" color="primary" variant="tonal">已选 {{ selectedCount }} 项</v-chip>
              <v-btn
                size="small"
                color="error"
                variant="outlined"
                :loading="batchLoading"
                @click="handleBatchIgnore"
              >
                <v-icon start>mdi-eye-off-outline</v-icon>
                忽略所选
              </v-btn>
              <v-btn
                size="small"
                color="success"
                variant="outlined"
                :loading="batchLoading"
                @click="handleBatchUnignore"
              >
                <v-icon start>mdi-eye-outline</v-icon>
                取消忽略
              </v-btn>
              <v-btn
                size="small"
                color="primary"
                variant="outlined"
                :loading="batchLoading"
                @click="handleBatchUnmatch"
              >
                <v-icon start>mdi-link-variant-off</v-icon>
                设为未匹配
              </v-btn>
              <v-btn size="small" variant="text" @click="clearSelection">清除选择</v-btn>
            </template>
          </v-col>
        </v-row>
      </v-card-text>
    </v-card>

    <!-- 文件列表（桌面表格） -->
    <v-card>
      <div class="d-none d-lg-block">
        <v-data-table-server
          :headers="headers"
          :items="mediaFiles"
          :loading="loading"
          v-model:page="page"
          v-model:items-per-page="pageSize"
          :items-length="totalElements"
          density="compact"
          class="elevation-0"
          @update:options="onOptionsChange"
        >

          <template v-slot:header.select>
            <v-checkbox-btn
              :model-value="pageAllSelected"
              :indeterminate="selectedCount > 0 && !pageAllSelected"
              density="compact"
              hide-details
              @update:model-value="toggleSelectAllPage"
            />
          </template>

          <template v-slot:item.select="{ item }">
            <v-checkbox-btn
              :model-value="selectedIds.includes(item.id)"
              density="compact"
              hide-details
              @update:model-value="(value) => toggleSelect(item.id, value)"
            />
          </template>

          <template v-slot:item.size="{ item }">
            <span class="text-caption">{{ formatFileSize(item.size) }}</span>
          </template>

          <template v-slot:item.metadataFetched="{ item }">
            <v-chip
              :color="item.metadataFetched ? 'success' : 'warning'"
              size="small"
              label
            >
              {{ item.metadataFetched ? '已解析' : '待解析' }}
            </v-chip>
          </template>

          <template v-slot:item.matchStatus="{ item }">
            <v-chip
              :color="getMatchStatusMeta(item.matchStatus).color"
              size="small"
              label
            >
              {{ getMatchStatusMeta(item.matchStatus).text }}
            </v-chip>
          </template>

          <template v-slot:item.videoCodec="{ item }">
            <span class="text-caption">{{ item.videoCodec || '-' }}</span>
          </template>

          <template v-slot:item.resolution="{ item }">
            <span class="text-caption">{{ getResolution(item) }}</span>
          </template>

          <template v-slot:item.actions="{ item }">
            <div class="d-flex align-center ga-1">
              <v-btn
                icon="mdi-eye"
                variant="text"
                size="x-small"
                color="info"
                @click="viewFileDetail(item)"
              />
              <v-tooltip location="top" text="重新搜索匹配">
                <template #activator="{ props }">
                  <v-btn
                    icon="mdi-sync"
                    variant="text"
                    size="x-small"
                    color="primary"
                    :disabled="loading || item.matchStatus === 'IGNORED'"
                    v-bind="props"
                    @click="openRematchDialog(item)"
                  />
                </template>
              </v-tooltip>
              <v-tooltip location="top" text="字幕管理">
                <template #activator="{ props }">
                  <v-btn
                    icon="mdi-subtitles"
                    variant="text"
                    size="x-small"
                    color="purple"
                    v-bind="props"
                    @click="openSubtitleManager(item)"
                  />
                </template>
              </v-tooltip>
              <v-menu location="end">
                <template v-slot:activator="{ props }">
                  <v-btn
                    icon="mdi-dots-vertical"
                    variant="text"
                    size="x-small"
                    color="grey-darken-1"
                    v-bind="props"
                  />
                </template>
                <v-list density="compact">
                  <v-list-item
                    v-if="item.matchStatus !== 'IGNORED' && item.matchStatus !== 'MANUALLY_UNMATCHED'"
                    @click="handleUnmatch(item)"
                  >
                    <template #prepend><v-icon size="small">mdi-link-variant-off</v-icon></template>
                    <v-list-item-title>设为未匹配</v-list-item-title>
                  </v-list-item>
                  <v-list-item
                    v-if="item.matchStatus !== 'IGNORED'"
                    @click="handleIgnore(item)"
                  >
                    <template #prepend><v-icon size="small">mdi-eye-off-outline</v-icon></template>
                    <v-list-item-title>忽略此文件</v-list-item-title>
                  </v-list-item>
                  <v-list-item
                    v-if="item.matchStatus !== 'IGNORED'"
                    @click="handleIgnoreDirectory(item)"
                  >
                    <template #prepend><v-icon size="small">mdi-folder-outline</v-icon></template>
                    <v-list-item-title>忽略所在目录</v-list-item-title>
                  </v-list-item>
                  <v-list-item
                    v-if="item.matchStatus === 'IGNORED'"
                    @click="handleUnignore(item)"
                  >
                    <template #prepend><v-icon size="small">mdi-eye-outline</v-icon></template>
                    <v-list-item-title>取消忽略</v-list-item-title>
                  </v-list-item>
                  <v-divider class="my-1" />
                  <v-list-item @click="deleteFile(item.id, false)">
                    <v-list-item-title>删除记录</v-list-item-title>
                  </v-list-item>
                  <v-list-item @click="deleteFile(item.id, true)">
                    <v-list-item-title>删除记录及文件</v-list-item-title>
                  </v-list-item>
                </v-list>
              </v-menu>
            </div>
          </template>

          <template v-slot:no-data>
            <div class="text-center py-8">
              <v-icon size="64" color="grey-lighten-1">mdi-file-video-outline</v-icon>
              <p class="text-body-1 mt-4 text-grey">暂无视频文件</p>
            </div>
          </template>
        </v-data-table-server>
      </div>

      <!-- 文件列表（移动端卡片） -->
      <v-card-text class="d-lg-none pa-4">
        <div v-if="loading" class="text-center py-8">
          <v-progress-circular indeterminate color="primary" />
        </div>

        <template v-else-if="mediaFiles.length > 0">
          <v-card v-for="item in mediaFiles" :key="item.id" class="mb-3" variant="outlined">
            <v-card-item>
              <template #prepend>
                <v-checkbox-btn
                  :model-value="selectedIds.includes(item.id)"
                  density="compact"
                  hide-details
                  class="mr-1"
                  @update:model-value="(value) => toggleSelect(item.id, value)"
                />
                <v-avatar color="info" variant="tonal">
                  <v-icon>mdi-file-video</v-icon>
                </v-avatar>
              </template>
              <v-card-title class="text-body-1 text-wrap">{{ item.fileName }}</v-card-title>
              <v-card-subtitle class="text-caption text-truncate" :title="item.filePath">
                {{ item.filePath || '-' }}
              </v-card-subtitle>
            </v-card-item>

            <v-card-text class="pt-2">
              <div class="text-caption mb-2">
                {{ formatFileSize(item.size) }} · {{ getResolution(item) }} · {{ item.videoCodec || '-' }}
              </div>
              <div class="d-flex flex-wrap ga-2">
                <v-chip :color="item.metadataFetched ? 'success' : 'warning'" size="x-small" label>
                  {{ item.metadataFetched ? '已解析' : '待解析' }}
                </v-chip>
                <v-chip :color="getMatchStatusMeta(item.matchStatus).color" size="x-small" label>
                  {{ getMatchStatusMeta(item.matchStatus).text }}
                </v-chip>
              </div>
            </v-card-text>

            <v-card-actions>
              <v-btn icon="mdi-eye" variant="text" size="small" color="info" @click="viewFileDetail(item)" />
              <v-btn icon="mdi-sync" variant="text" size="small" color="primary" :disabled="loading || item.matchStatus === 'IGNORED'" @click="openRematchDialog(item)" />
              <v-btn icon="mdi-subtitles" variant="text" size="small" color="purple" @click="openSubtitleManager(item)" />
              <v-spacer />
              <v-menu location="end">
                <template v-slot:activator="{ props }">
                  <v-btn icon="mdi-dots-vertical" variant="text" size="small" color="grey-darken-1" v-bind="props" />
                </template>
                <v-list density="compact">
                  <v-list-item
                    v-if="item.matchStatus !== 'IGNORED' && item.matchStatus !== 'MANUALLY_UNMATCHED'"
                    @click="handleUnmatch(item)"
                  >
                    <template #prepend><v-icon size="small">mdi-link-variant-off</v-icon></template>
                    <v-list-item-title>设为未匹配</v-list-item-title>
                  </v-list-item>
                  <v-list-item v-if="item.matchStatus !== 'IGNORED'" @click="handleIgnore(item)">
                    <template #prepend><v-icon size="small">mdi-eye-off-outline</v-icon></template>
                    <v-list-item-title>忽略此文件</v-list-item-title>
                  </v-list-item>
                  <v-list-item v-if="item.matchStatus !== 'IGNORED'" @click="handleIgnoreDirectory(item)">
                    <template #prepend><v-icon size="small">mdi-folder-outline</v-icon></template>
                    <v-list-item-title>忽略所在目录</v-list-item-title>
                  </v-list-item>
                  <v-list-item v-if="item.matchStatus === 'IGNORED'" @click="handleUnignore(item)">
                    <template #prepend><v-icon size="small">mdi-eye-outline</v-icon></template>
                    <v-list-item-title>取消忽略</v-list-item-title>
                  </v-list-item>
                  <v-divider class="my-1" />
                  <v-list-item @click="deleteFile(item.id, false)">
                    <v-list-item-title>删除记录</v-list-item-title>
                  </v-list-item>
                  <v-list-item @click="deleteFile(item.id, true)">
                    <v-list-item-title>删除记录及文件</v-list-item-title>
                  </v-list-item>
                </v-list>
              </v-menu>
            </v-card-actions>
          </v-card>

          <div
            v-if="totalElements > pageSize"
            class="d-flex justify-center mt-2"
          >
            <v-pagination
              v-model="page"
              :length="pageCount"
            />
          </div>
        </template>

        <div v-else class="text-center py-8">
          <v-icon size="64" color="grey-lighten-1">mdi-file-video-outline</v-icon>
          <p class="text-body-1 mt-4 text-grey">暂无视频文件</p>
        </div>
      </v-card-text>
    </v-card>

    <MediaRematchDialog
      v-model="rematchDialog"
      :media-file="rematchTargetFile"
      @applied="handleRematchApplied"
      @update:model-value="(value) => { if (!value) closeRematchDialog() }"
    />

    <IgnoreRulesDialog
      v-model="ignoreRulesDialog"
      :libraries="mediaLibraries"
      @changed="handleRulesChanged"
    />

    <!-- 文件详情对话框 -->
    <v-dialog v-model="detailDialog" max-width="900">
      <v-card v-if="selectedFile">
        <v-toolbar color="primary" flat>
          <v-toolbar-title class="text-white">文件详情</v-toolbar-title>
          <v-spacer />
          <v-btn icon="mdi-close" color="white" @click="detailDialog = false" />
        </v-toolbar>

        <v-card-text class="pa-6">
          <v-row>
            <v-col cols="12" md="6">
              <v-list density="compact">
                <v-list-item>
                  <v-list-item-title class="text-caption text-grey">文件名</v-list-item-title>
                  <v-list-item-subtitle>{{ selectedFile.fileName }}</v-list-item-subtitle>
                </v-list-item>
                <v-list-item>
                  <v-list-item-title class="text-caption text-grey">文件路径</v-list-item-title>
                  <v-list-item-subtitle class="text-caption" style="word-break: break-all;">{{ selectedFile.filePath }}</v-list-item-subtitle>
                </v-list-item>
                <v-list-item>
                  <v-list-item-title class="text-caption text-grey">文件大小</v-list-item-title>
                  <v-list-item-subtitle>{{ formatFileSize(selectedFile.size) }}</v-list-item-subtitle>
                </v-list-item>
                <v-list-item>
                  <v-list-item-title class="text-caption text-grey">时长</v-list-item-title>
                  <v-list-item-subtitle>{{ formatDurationHuman(selectedFile.duration) }}</v-list-item-subtitle>
                </v-list-item>
                <v-list-item>
                  <v-list-item-title class="text-caption text-grey">MD5 哈希</v-list-item-title>
                  <v-list-item-subtitle class="font-monospace text-caption">{{ selectedFile.hash || '-' }}</v-list-item-subtitle>
                </v-list-item>
              </v-list>
            </v-col>
            <v-col cols="12" md="6">
              <v-list density="compact">
                <v-list-item>
                  <v-list-item-title class="text-caption text-grey">分辨率</v-list-item-title>
                  <v-list-item-subtitle>{{ getResolution(selectedFile) }}</v-list-item-subtitle>
                </v-list-item>
                <v-list-item>
                  <v-list-item-title class="text-caption text-grey">帧率</v-list-item-title>
                  <v-list-item-subtitle>{{ selectedFile.fps ? selectedFile.fps.toFixed(2) + ' fps' : '-' }}</v-list-item-subtitle>
                </v-list-item>
                <v-list-item>
                  <v-list-item-title class="text-caption text-grey">视频编码</v-list-item-title>
                  <v-list-item-subtitle>{{ selectedFile.videoCodec || '-' }}</v-list-item-subtitle>
                </v-list-item>
                <v-list-item>
                  <v-list-item-title class="text-caption text-grey">音频编码</v-list-item-title>
                  <v-list-item-subtitle>{{ selectedFile.audioCodec || '-' }}</v-list-item-subtitle>
                </v-list-item>
                <v-list-item>
                  <v-list-item-title class="text-caption text-grey">容器格式</v-list-item-title>
                  <v-list-item-subtitle>{{ selectedFile.containerFormat || '-' }}</v-list-item-subtitle>
                </v-list-item>
                <v-list-item>
                  <v-list-item-title class="text-caption text-grey">HDR 类型</v-list-item-title>
                  <v-list-item-subtitle>{{ selectedFile.hdrType || '-' }}</v-list-item-subtitle>
                </v-list-item>
                <v-list-item>
                  <v-list-item-title class="text-caption text-grey">色彩空间</v-list-item-title>
                  <v-list-item-subtitle>{{ selectedFile.colorSpace || '-' }}</v-list-item-subtitle>
                </v-list-item>
              </v-list>
            </v-col>
          </v-row>

          <v-divider class="my-4" />

          <v-row>
            <v-col cols="12">
              <span class="text-subtitle-2 font-weight-medium">动漫信息</span>
              <v-list density="compact" class="mt-2">
                <v-list-item>
                  <v-list-item-title class="text-caption text-grey">番名</v-list-item-title>
                  <v-list-item-subtitle>{{ selectedFile.animeTitle || '-' }}</v-list-item-subtitle>
                </v-list-item>
                <v-list-item>
                  <v-list-item-title class="text-caption text-grey">话数</v-list-item-title>
                  <v-list-item-subtitle>{{ selectedFile.episodeTitle || '-' }}</v-list-item-subtitle>
                </v-list-item>
                <v-list-item>
                  <v-list-item-title class="text-caption text-grey">弹幕库ID</v-list-item-title>
                  <v-list-item-subtitle>{{ selectedFile.episodeId || '-' }}</v-list-item-subtitle>
                </v-list-item>
              </v-list>
            </v-col>
          </v-row>
        </v-card-text>

        <v-divider />

        <v-card-actions class="pa-4">
          <v-spacer />
          <v-btn color="grey" variant="text" @click="detailDialog = false">
            关闭
          </v-btn>
        </v-card-actions>
      </v-card>
    </v-dialog>

    <!-- 字幕管理对话框 -->
    <v-dialog v-model="subtitleDialog" max-width="900px" scrollable>
      <v-card v-if="selectedFileForSubtitle">
        <v-card-title class="d-flex align-center">
          <v-icon start>mdi-subtitles</v-icon>
          字幕管理 - {{ selectedFileForSubtitle.fileName }}
          <v-spacer />
          <v-btn
            icon="mdi-close"
            variant="text"
            @click="closeSubtitleDialog"
          />
        </v-card-title>
        <v-divider />
        <v-card-text class="pa-4">
          <SubtitleManager :media-file-id="selectedFileForSubtitle.id" />
        </v-card-text>
      </v-card>
    </v-dialog>
  </div>
</template>

<style scoped>
:deep(.v-data-table) {
  background: transparent;
}

.font-monospace {
  font-family: 'Courier New', monospace;
}
</style>
