<script setup>
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { getAnimeAutoFillDownloads } from '../../api/anime'
import { formatBytes } from '../../utils/format'

const props = defineProps({
  animeId: {
    type: [String, Number],
    default: null,
  },
})

const items = ref([])
let timer = null

const statusLabel = (value) => {
  const map = {
    PENDING: '排队中',
    DOWNLOADING: '下载中',
    WAITING_MATCH: '等待入库匹配',
  }
  return map[value] || value || '下载中'
}

const formatEpisodes = (positions) => {
  if (!Array.isArray(positions) || positions.length === 0) return ''
  return `补齐 ${positions.map((position) => `第${position}集`).join('、')}`
}

const fetchDownloads = async () => {
  if (!props.animeId) {
    items.value = []
    return
  }
  try {
    const res = await getAnimeAutoFillDownloads(props.animeId)
    if (res?.code === 200) {
      items.value = Array.isArray(res.data) ? res.data : []
    }
  } catch (error) {
    // 自动补全下载进度属于增强信息，请求失败不打断番剧详情页。
  }
}

const startTimer = () => {
  if (timer) clearInterval(timer)
  timer = setInterval(fetchDownloads, 8000)
}

watch(() => props.animeId, fetchDownloads)

onMounted(() => {
  fetchDownloads()
  startTimer()
})

onBeforeUnmount(() => {
  if (timer) clearInterval(timer)
})
</script>

<template>
  <v-card v-if="items.length" class="anime-download-progress mb-4" variant="outlined">
    <v-card-title class="d-flex align-center ga-2 text-subtitle-1">
      <v-icon start color="primary">mdi-download-network</v-icon>
      自动补全下载中
      <v-spacer />
      <v-chip size="x-small" color="primary" variant="tonal">{{ items.length }} 项</v-chip>
    </v-card-title>
    <v-card-text class="pt-1">
      <div v-for="item in items" :key="item.id" class="download-progress-item">
        <div class="d-flex flex-wrap align-center ga-2 mb-1">
          <v-chip size="x-small" color="primary" variant="tonal">{{ statusLabel(item.status) }}</v-chip>
          <span class="text-body-2 font-weight-medium flex-grow-1" style="word-break: break-word;">
            {{ item.title }}
          </span>
        </div>
        <v-progress-linear :model-value="item.progressPercent || 0" color="primary" height="7" rounded />
        <div class="d-flex flex-wrap align-center ga-3 text-caption text-medium-emphasis mt-1">
          <span>{{ item.progressPercent || 0 }}%</span>
          <span>
            {{ formatBytes(item.downloadedBytes, '0 B') }} / {{ formatBytes(item.totalBytes, '-') }}
          </span>
          <span v-if="item.speedText">{{ item.speedText }}</span>
          <span v-if="item.subgroupName">{{ item.subgroupName }}</span>
          <span v-if="item.plannedEpisodes?.length">{{ formatEpisodes(item.plannedEpisodes) }}</span>
        </div>
      </div>
    </v-card-text>
  </v-card>
</template>

<style scoped>
.download-progress-item + .download-progress-item {
  margin-top: 14px;
  padding-top: 14px;
  border-top: 1px solid rgba(128, 128, 128, 0.16);
}
</style>
