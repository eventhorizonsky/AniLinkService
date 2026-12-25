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

const effectLabel = (effect) => (effect === 'INCLUDE' ? '取消忽略例外' : '忽略')

watch(
  () => props.modelValue,
  (opened) => {
    if (opened) {
      preview.value = null
      loadRules()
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
</template>

<style scoped>
.font-monospace {
  font-family: 'Courier New', monospace;
}
</style>
