<script setup>
import { computed, ref, watch } from 'vue'
import { askAppConfirm, showAppMessage } from '../../../utils/ui-feedback'
import {
  getIgnoreRules,
  createIgnoreRule,
  updateIgnoreRule,
  deleteIgnoreRule,
  previewIgnoreRule
} from '../../../api/media'

const props = defineProps({
  modelValue: {
    type: Boolean,
    default: false
  },
  libraries: {
    type: Array,
    default: () => []
  }
})

const emit = defineEmits(['update:modelValue', 'changed'])

const innerVisible = computed({
  get: () => props.modelValue,
  set: (value) => emit('update:modelValue', value)
})

const ruleTypeOptions = [
  { title: '通配符（可跨目录）', value: 'GLOB' },
  { title: '单个文件（相对路径）', value: 'FILE' },
  { title: '目录（整棵子树）', value: 'DIRECTORY' }
]

const effectOptions = [
  { title: '忽略', value: 'IGNORE' },
  { title: '取消忽略例外', value: 'INCLUDE' }
]

const ruleTypeLabels = {
  GLOB: '通配符',
  FILE: '文件',
  DIRECTORY: '目录'
}

const rules = ref([])
const loading = ref(false)
const saving = ref(false)
const previewLoading = ref(false)
const preview = ref(null)
const togglingRuleId = ref('')
const deletingRuleId = ref('')
const rulePreviewDialog = ref(false)
const rulePreviewLoading = ref(false)
const rulePreviewTarget = ref(null)
const rulePreviewResult = ref(null)

const form = ref({
  libraryId: '',
  ruleType: 'GLOB',
  effect: 'IGNORE',
  pattern: '',
  remark: ''
})

const libraryItems = computed(() => [
  { title: '全部媒体库（仅通配符规则可用）', value: '' },
  ...props.libraries.map((lib) => ({ title: lib.name, value: lib.id }))
])

const patternHint = computed(() => {
  if (form.value.ruleType === 'GLOB') {
    return '示例：*NCOP*、*PV*.mkv、**/SPs/**；不含 / 时按文件名匹配，大小写不敏感'
  }
  if (form.value.ruleType === 'DIRECTORY') {
    return '相对媒体库根目录的目录路径，例如：番剧名/SPs'
  }
  return '相对媒体库根目录的文件路径，例如：番剧名/SPs/01.mkv'
})

const rulePreviewSummary = computed(() => {
  const target = rulePreviewTarget.value
  const result = rulePreviewResult.value
  if (!target || !result) return ''
  const count = Number(result.matchedCount ?? 0)
  if (target.effect === 'INCLUDE') {
    return `模式匹配到 ${count} 个已入库文件，启用后将作为“取消忽略”例外`
  }
  if (target.enabled === false) {
    return `启用后预计会忽略 ${count} 个已入库文件`
  }
  return `当前规则匹配到 ${count} 个已入库文件`
})

const loadRules = async () => {
  loading.value = true
  try {
    const res = await getIgnoreRules()
    if (res?.code === 200) {
      rules.value = res.data || []
    } else {
      showAppMessage(res?.msg || '加载忽略规则失败', 'error')
    }
  } catch (error) {
    showAppMessage('加载忽略规则失败: ' + (error.response?.data?.msg || error.message), 'error')
  } finally {
    loading.value = false
  }
}

const buildPayload = () => {
  const libraryId = form.value.ruleType === 'GLOB' ? (form.value.libraryId ?? null) : form.value.libraryId
  return {
    libraryId: libraryId || null,
    ruleType: form.value.ruleType,
    effect: form.value.effect,
    pattern: form.value.pattern.trim(),
    remark: form.value.remark.trim() || null
  }
}

const validateForm = () => {
  if (!form.value.pattern.trim()) {
    showAppMessage('请输入忽略模式', 'warning')
    return false
  }
  if (form.value.ruleType !== 'GLOB' && !form.value.libraryId) {
    showAppMessage('文件/目录规则必须选择所属媒体库', 'warning')
    return false
  }
  return true
}

const runPreview = async () => {
  if (!validateForm()) return
  previewLoading.value = true
  preview.value = null
  try {
    const res = await previewIgnoreRule(buildPayload())
    if (res?.code === 200) {
      preview.value = res.data || { matchedCount: 0, samplePaths: [] }
    } else {
      showAppMessage(res?.msg || '预览失败', 'error')
    }
  } catch (error) {
    showAppMessage('预览失败: ' + (error.response?.data?.msg || error.message), 'error')
  } finally {
    previewLoading.value = false
  }
}

const saveRule = async () => {
  if (!validateForm()) return
  saving.value = true
  try {
    const res = await createIgnoreRule(buildPayload())
    if (res?.code === 200) {
      showAppMessage('忽略规则已保存', 'success')
      form.value.pattern = ''
      form.value.remark = ''
      preview.value = null
      await loadRules()
      emit('changed')
    } else {
      showAppMessage(res?.msg || '保存失败', 'error')
    }
  } catch (error) {
    showAppMessage('保存失败: ' + (error.response?.data?.msg || error.message), 'error')
  } finally {
    saving.value = false
  }
}

const toggleRule = async (rule, enabled) => {
  togglingRuleId.value = rule.id
  try {
    const res = await updateIgnoreRule(rule.id, { enabled })
    if (res?.code === 200) {
      rule.enabled = enabled
      showAppMessage(enabled ? '规则已启用' : '规则已停用', 'success')
      emit('changed')
    } else {
      showAppMessage(res?.msg || '更新规则失败', 'error')
    }
  } catch (error) {
    showAppMessage('更新规则失败: ' + (error.response?.data?.msg || error.message), 'error')
  } finally {
    togglingRuleId.value = ''
  }
}

const removeRule = async (rule) => {
  const confirmed = await askAppConfirm({
    title: '删除忽略规则',
    message: `确定删除规则「${rule.pattern}」吗？不再命中规则的文件会重新进入匹配队列。`,
    color: 'error'
  })
  if (!confirmed) return
  deletingRuleId.value = rule.id
  try {
    const res = await deleteIgnoreRule(rule.id)
    if (res?.code === 200) {
      showAppMessage('规则已删除', 'success')
      await loadRules()
      emit('changed')
    } else {
      showAppMessage(res?.msg || '删除规则失败', 'error')
    }
  } catch (error) {
    showAppMessage('删除规则失败: ' + (error.response?.data?.msg || error.message), 'error')
  } finally {
    deletingRuleId.value = ''
  }
}

const previewExistingRule = async (rule) => {
  rulePreviewTarget.value = rule
  rulePreviewResult.value = null
  rulePreviewDialog.value = true
  rulePreviewLoading.value = true
  try {
    const res = await previewIgnoreRule({
      libraryId: rule.libraryId ?? null,
      ruleType: rule.ruleType,
      effect: 'IGNORE',
      pattern: rule.pattern
    })
    if (res?.code === 200) {
      rulePreviewResult.value = res.data || { matchedCount: 0, samplePaths: [] }
    } else {
      rulePreviewResult.value = { error: res?.msg || '预览失败' }
    }
  } catch (error) {
    rulePreviewResult.value = { error: error.response?.data?.msg || error.message || '预览失败' }
  } finally {
    rulePreviewLoading.value = false
  }
}

const effectLabel = (effect) => (effect === 'INCLUDE' ? '取消忽略例外' : '忽略')

watch(
  () => props.modelValue,
  (opened) => {
    if (opened) {
      preview.value = null
      loadRules()
    } else {
      rulePreviewDialog.value = false
    }
  }
)
</script>

<template>
  <v-dialog v-model="innerVisible" max-width="1000" scrollable>
    <v-card>
      <v-toolbar color="primary" flat>
        <v-toolbar-title class="text-white">忽略规则</v-toolbar-title>
        <v-spacer />
        <v-btn icon="mdi-close" color="white" @click="innerVisible = false" />
      </v-toolbar>

      <v-card-text class="pa-4">
        <v-alert
          type="info"
          variant="tonal"
          density="compact"
          class="mb-4"
          text="命中忽略规则的文件不会出现在默认列表，也不会进入元数据提取与自动匹配队列。取消忽略时会自动创建单文件例外，不会删除整个目录/通配规则。"
        />

        <v-card variant="outlined" class="mb-4">
          <v-card-title class="text-subtitle-1">新增规则</v-card-title>
          <v-card-text>
            <v-row dense>
              <v-col cols="12" md="3">
                <v-select
                  v-model="form.ruleType"
                  :items="ruleTypeOptions"
                  item-title="title"
                  item-value="value"
                  label="规则类型"
                  variant="outlined"
                  density="compact"
                  hide-details
                />
              </v-col>
              <v-col cols="12" md="3">
                <v-select
                  v-model="form.effect"
                  :items="effectOptions"
                  item-title="title"
                  item-value="value"
                  label="效果"
                  variant="outlined"
                  density="compact"
                  hide-details
                />
              </v-col>
              <v-col cols="12" md="6">
                <v-select
                  v-model="form.libraryId"
                  :items="libraryItems"
                  item-title="title"
                  item-value="value"
                  label="所属媒体库"
                  variant="outlined"
                  density="compact"
                  hide-details
                  clearable
                />
              </v-col>
              <v-col cols="12" md="7">
                <v-text-field
                  v-model="form.pattern"
                  label="模式"
                  variant="outlined"
                  density="compact"
                  hide-details
                  :hint="patternHint"
                  persistent-hint
                  class="mt-1"
                />
              </v-col>
              <v-col cols="12" md="5">
                <v-text-field
                  v-model="form.remark"
                  label="备注（可选）"
                  variant="outlined"
                  density="compact"
                  hide-details
                />
              </v-col>
              <v-col cols="12" class="d-flex ga-2 mt-2">
                <v-btn
                  color="secondary"
                  variant="outlined"
                  size="small"
                  :loading="previewLoading"
                  @click="runPreview"
                >
                  <v-icon start>mdi-eye-outline</v-icon>
                  预览命中
                </v-btn>
                <v-btn
                  color="primary"
                  variant="elevated"
                  size="small"
                  :loading="saving"
                  @click="saveRule"
                >
                  <v-icon start>mdi-content-save-outline</v-icon>
                  保存规则
                </v-btn>
              </v-col>
            </v-row>

            <v-alert
              v-if="preview"
              type="info"
              variant="tonal"
              density="compact"
              class="mt-3"
            >
              <div class="text-body-2">已收录文件中命中 {{ preview.matchedCount }} 条。</div>
              <ul v-if="preview.samplePaths && preview.samplePaths.length" class="text-caption mt-1">
                <li v-for="(sample, index) in preview.samplePaths" :key="index" style="word-break: break-all;">
                  {{ sample }}
                </li>
              </ul>
            </v-alert>
          </v-card-text>
        </v-card>

        <v-card variant="outlined">
          <v-card-title class="text-subtitle-1">现有规则</v-card-title>
          <v-card-text>
            <div v-if="loading" class="text-center py-6">
              <v-progress-circular indeterminate color="primary" />
            </div>
            <div v-else-if="rules.length === 0" class="text-body-2 text-grey text-center py-6">
              暂无忽略规则
            </div>
            <div v-else class="d-flex flex-column ga-2">
              <div
                v-for="rule in rules"
                :key="rule.id"
                class="d-flex flex-wrap align-center ga-2 pa-2 rounded border"
              >
                <v-chip size="small" :color="rule.effect === 'INCLUDE' ? 'success' : 'grey'" label>
                  {{ effectLabel(rule.effect) }}
                </v-chip>
                <v-chip size="small" variant="tonal" label>
                  {{ ruleTypeLabels[rule.ruleType] || rule.ruleType }}
                </v-chip>
                <span class="font-monospace text-body-2" style="word-break: break-all;">{{ rule.pattern }}</span>
                <span class="text-caption text-grey">
                  {{ rule.libraryName || (rule.libraryId ? `媒体库 #${rule.libraryId}` : '全部媒体库') }}
                </span>
                <span v-if="rule.remark" class="text-caption text-grey">· {{ rule.remark }}</span>
                <v-spacer />
                <v-btn
                  size="x-small"
                  color="info"
                  variant="tonal"
                  :loading="rulePreviewLoading && rulePreviewTarget?.id === rule.id"
                  @click="previewExistingRule(rule)"
                >
                  <v-icon start size="small">mdi-eye-outline</v-icon>
                  预览
                </v-btn>
                <v-switch
                  :model-value="rule.enabled"
                  :loading="togglingRuleId === rule.id"
                  color="primary"
                  density="compact"
                  hide-details
                  inset
                  @update:model-value="(value) => toggleRule(rule, value)"
                />
                <v-btn
                  icon="mdi-delete-outline"
                  size="x-small"
                  color="error"
                  variant="text"
                  :loading="deletingRuleId === rule.id"
                  @click="removeRule(rule)"
                />
              </div>
            </div>
          </v-card-text>
        </v-card>
      </v-card-text>
    </v-card>
  </v-dialog>

  <!-- 现有规则预览（启用前先查看命中文件） -->
  <v-dialog v-model="rulePreviewDialog" max-width="760" scrollable>
    <v-card>
      <v-toolbar color="primary" flat>
        <v-toolbar-title class="text-white">规则预览</v-toolbar-title>
        <v-spacer />
        <v-btn icon="mdi-close" color="white" @click="rulePreviewDialog = false" />
      </v-toolbar>
      <v-card-text v-if="rulePreviewTarget" class="pa-4">
        <div class="d-flex flex-wrap align-center ga-2 mb-3">
          <v-chip size="small" :color="rulePreviewTarget.effect === 'INCLUDE' ? 'success' : 'grey'" label>
            {{ effectLabel(rulePreviewTarget.effect) }}
          </v-chip>
          <v-chip size="small" variant="tonal" label>
            {{ ruleTypeLabels[rulePreviewTarget.ruleType] || rulePreviewTarget.ruleType }}
          </v-chip>
          <span class="font-monospace text-body-2" style="word-break: break-all;">{{ rulePreviewTarget.pattern }}</span>
          <span class="text-caption text-grey">
            {{ rulePreviewTarget.libraryName || (rulePreviewTarget.libraryId ? `媒体库 #${rulePreviewTarget.libraryId}` : '全部媒体库') }}
          </span>
        </div>

        <div v-if="rulePreviewLoading" class="d-flex align-center ga-2 py-6">
          <v-progress-circular indeterminate size="20" width="2" color="primary" />
          <span class="text-body-2">正在统计已入库文件...</span>
        </div>

        <template v-else-if="rulePreviewResult">
          <v-alert v-if="rulePreviewResult.error" type="error" variant="tonal" density="compact">
            {{ rulePreviewResult.error }}
          </v-alert>
          <template v-else>
            <v-alert
              :type="Number(rulePreviewResult.matchedCount) > 0 ? (rulePreviewTarget.effect === 'INCLUDE' ? 'info' : 'warning') : 'success'"
              variant="tonal"
              density="compact"
            >
              {{ rulePreviewSummary }}
            </v-alert>
            <div v-if="rulePreviewResult.samplePaths && rulePreviewResult.samplePaths.length" class="mt-3">
              <div class="text-caption text-grey mb-1">命中样例（最多显示 20 条）</div>
              <v-list density="compact" border rounded class="preview-list">
                <v-list-item v-for="(sample, index) in rulePreviewResult.samplePaths" :key="index">
                  <v-list-item-title class="text-caption" style="word-break: break-all;">{{ sample }}</v-list-item-title>
                </v-list-item>
              </v-list>
            </div>
            <div v-else-if="Number(rulePreviewResult.matchedCount) === 0" class="text-body-2 text-grey mt-3">
              当前已入库文件中没有命中项。
            </div>
          </template>
        </template>

        <v-alert
          v-if="rulePreviewTarget.enabled === false"
          type="info"
          variant="tonal"
          density="compact"
          class="mt-3"
        >
          该规则当前为停用状态，以上只是按此规则单独计算的结果；打开右侧开关后才会真正生效。
        </v-alert>

        <div class="text-caption text-grey mt-3">
          预览只统计当前已入库的文件，最多返回 20 条样例路径；未扫描入库的文件不会显示。
        </div>
      </v-card-text>
      <v-divider />
      <v-card-actions class="pa-4">
        <v-spacer />
        <v-btn color="primary" variant="text" @click="rulePreviewDialog = false">关闭</v-btn>
      </v-card-actions>
    </v-card>
  </v-dialog>
</template>

<style scoped>
.font-monospace {
  font-family: 'Courier New', monospace;
}

.preview-list {
  max-height: 320px;
  overflow-y: auto;
}
</style>
