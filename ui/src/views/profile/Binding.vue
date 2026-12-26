<script setup>
import { ref, onMounted, onBeforeUnmount, computed } from 'vue'
import { askAppConfirm, showAppMessage } from '../../utils/ui-feedback'
import {
  getBangumiAccountStatus,
  verifyBangumiToken,
  bindBangumiAccount,
  unbindBangumiAccount
} from '../../api/bangumi'
import { getCurrentUser, useBangumiAvatar, useQqAvatar, uploadAvatar, resetAvatar } from '../../api/auth'
import { useAuth } from '../../composables/useAuth'
import { BANGUMI_ACCESS_TOKEN_URL } from '../../utils/constants'

const { userInfo, setUserInfo } = useAuth()
const statusLoading = ref(false)
const binding = ref(false)
const unbinding = ref(false)
const verifying = ref(false)
const tokenInput = ref('')
const qqInput = ref('')
const avatarBusy = ref(false)
const avatarBroken = ref(false)
const fileInput = ref(null)

const createSeedStatus = (user) => {
  const bound = !!user?.bangumiBound
  return {
    bound,
    tokenValid: false,
    tokenExpired: false,
    bangumiUserId: null,
    bangumiUsername: user?.bangumiUsername || '',
    bangumiNickname: user?.bangumiNickname || '',
    profile: null,
    statusMessage: bound ? '已绑定，Token 有效期尚未验证' : '未绑定 Bangumi 账号',
    tokenCheckedAt: null
  }
}

const status = ref(createSeedStatus(userInfo.value))
const isBound = computed(() => !!status.value.bound || !!userInfo.value?.bangumiBound)

const avatar = computed(() => {
  const p = status.value.profile
  return (
    p?.avatar?.large ||
    p?.avatar?.medium ||
    p?.avatar?.small ||
    (userInfo.value?.avatarSource === 'bangumi' ? userInfo.value?.avatarUrl : '') ||
    ''
  )
})

const currentAvatar = computed(() => userInfo.value?.avatarUrl || '')
const avatarSourceLabel = computed(() => {
  const source = userInfo.value?.avatarSource
  if (source === 'bangumi') return 'Bangumi 头像'
  if (source === 'qq') return 'QQ 头像'
  if (source === 'upload') return '自定义上传'
  return '默认头像'
})
const userInitial = computed(() => (userInfo.value?.username || '用').charAt(0).toUpperCase())

const stateTone = computed(() => {
  if (!isBound.value) return { label: '未绑定', color: '#6b7280' }
  if (verifying.value) return { label: '已绑定 · 验证中', color: '#2563eb' }
  if (status.value.tokenValid) return { label: '已绑定 · Token 有效', color: '#16a34a' }
  if (status.value.tokenExpired) return { label: '已绑定 · Token 过期', color: '#d97706' }
  return { label: '已绑定 · 待验证', color: '#6b7280' }
})

const displayedStatusMessage = computed(() => {
  if (verifying.value) return '正在后台验证 Bangumi Token 有效期…'
  return status.value.statusMessage || ''
})

const refreshCurrentUser = async () => {
  try {
    const res = await getCurrentUser()
    if (res?.code === 200 && res?.data) {
      setUserInfo(res.data)
      qqInput.value = res.data.qqNumber || ''
    }
  } catch (e) {
    console.debug('获取当前用户头像信息失败:', e)
  }
}

const applyAvatarResult = (res, fallbackMessage) => {
  if (res?.code === 200 && res?.data) {
    setUserInfo(res.data)
    avatarBroken.value = false
    if (res.data.qqNumber) qqInput.value = res.data.qqNumber
    showAppMessage(res?.msg || fallbackMessage, 'success')
    return true
  }
  showAppMessage(res?.msg || fallbackMessage || '头像设置失败', 'error')
  return false
}

const useBangumiAvatarNow = async () => {
  if (!isBound.value) {
    showAppMessage('请先绑定 Bangumi 账号', 'warning')
    return
  }
  avatarBusy.value = true
  try {
    const res = await useBangumiAvatar()
    applyAvatarResult(res, '已使用 Bangumi 头像')
  } catch (e) {
    showAppMessage(e.response?.data?.msg || '获取 Bangumi 头像失败', 'error')
  } finally {
    avatarBusy.value = false
  }
}

const useQqAvatarNow = async () => {
  const qq = qqInput.value.trim()
  if (!/^[1-9]\d{4,11}$/.test(qq)) {
    showAppMessage('请输入 5-12 位且不以 0 开头的 QQ 号', 'warning')
    return
  }
  avatarBusy.value = true
  try {
    const res = await useQqAvatar(qq)
    applyAvatarResult(res, '已使用 QQ 头像')
  } catch (e) {
    showAppMessage(e.response?.data?.msg || '设置 QQ 头像失败', 'error')
  } finally {
    avatarBusy.value = false
  }
}

const chooseAvatarFile = () => fileInput.value?.click()

const onAvatarFileChange = async (event) => {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file) return
  if (!['image/jpeg', 'image/png', 'image/webp', 'image/gif'].includes(file.type)) {
    showAppMessage('仅支持 JPG、PNG、WebP、GIF 图片', 'warning')
    return
  }
  if (file.size > 2 * 1024 * 1024) {
    showAppMessage('头像图片不能超过 2MB', 'warning')
    return
  }
  avatarBusy.value = true
  try {
    const res = await uploadAvatar(file)
    applyAvatarResult(res, '头像上传成功')
  } catch (e) {
    showAppMessage(e.response?.data?.msg || '头像上传失败', 'error')
  } finally {
    avatarBusy.value = false
  }
}

const resetAvatarNow = async () => {
  const confirmed = await askAppConfirm({
    title: '恢复默认头像',
    message: '确定要移除当前头像并恢复为用户名首字母头像吗？'
  })
  if (!confirmed) return
  avatarBusy.value = true
  try {
    const res = await resetAvatar()
    applyAvatarResult(res, '已恢复默认头像')
  } catch (e) {
    showAppMessage(e.response?.data?.msg || '恢复默认头像失败', 'error')
  } finally {
    avatarBusy.value = false
  }
}

let verifySeq = 0
let disposed = false

/** 只读本地持久化的绑定状态，不访问 Bangumi，页面可立即渲染。 */
const fetchStatus = async () => {
  statusLoading.value = true
  try {
    const res = await getBangumiAccountStatus()
    if (!disposed && res?.code === 200 && res?.data) {
      status.value = { ...createSeedStatus(userInfo.value), ...res.data }
    }
  } catch (e) {
    // 保留本地种子信息渲染；不因为状态接口失败阻塞页面。
    console.debug('获取 Bangumi 本地绑定状态失败:', e)
  } finally {
    if (!disposed) statusLoading.value = false
  }
}

/** 异步验证 Token 有效期：不阻塞渲染，也不阻塞其它请求。 */
const verifyTokenNow = async ({ silent = false } = {}) => {
  if (verifying.value || !isBound.value) return
  const seq = ++verifySeq
  verifying.value = true
  try {
    const res = await verifyBangumiToken()
    if (disposed || seq !== verifySeq) return
    if (res?.code === 200 && res?.data) {
      status.value = { ...createSeedStatus(userInfo.value), ...res.data }
      if (!silent) {
        if (res.data.tokenValid) showAppMessage('Bangumi Token 有效', 'success')
        else if (res.data.tokenExpired) showAppMessage('Bangumi Token 已过期或无效', 'warning')
        else showAppMessage(res.msg || res.data.statusMessage || '暂时无法验证 Bangumi Token 状态', 'warning')
      }
    } else if (!silent) {
      showAppMessage(res?.msg || '验证 Bangumi Token 失败', 'error')
    }
  } catch (e) {
    if (disposed || seq !== verifySeq) return
    if (!silent) {
      showAppMessage(e.response?.data?.msg || '暂时无法验证 Bangumi Token 状态', 'error')
    }
  } finally {
    if (!disposed && seq === verifySeq) {
      verifying.value = false
    }
  }
}

const bindToken = async () => {
  const token = tokenInput.value.trim()
  if (!token) { showAppMessage('请输入 Bangumi Access Token', 'warning'); return }
  binding.value = true
  try {
    const res = await bindBangumiAccount({ accessToken: token })
    if (res?.code === 200 && res?.data) {
      verifySeq++
      verifying.value = false
      status.value = { ...createSeedStatus(userInfo.value), ...res.data }
      tokenInput.value = ''
      showAppMessage('Bangumi 账号绑定成功', 'success')
      await refreshCurrentUser()
    } else showAppMessage(res?.msg || '绑定失败', 'error')
  } catch (e) {
    showAppMessage(e.response?.data?.msg || '绑定失败', 'error')
  } finally {
    binding.value = false
  }
}

const unbind = async () => {
  const confirmed = await askAppConfirm({
    title: '解除 Bangumi 绑定',
    message: '确定要解除 Bangumi 账号绑定吗？'
  })
  if (!confirmed) return
  unbinding.value = true
  try {
    const res = await unbindBangumiAccount()
    if (res?.code === 200) {
      verifySeq++
      verifying.value = false
      status.value = createSeedStatus(null)
      showAppMessage('已解除 Bangumi 绑定', 'success')
      await refreshCurrentUser()
    } else showAppMessage(res?.msg || '解除绑定失败', 'error')
  } catch (e) {
    showAppMessage('解除绑定失败', 'error')
  } finally {
    unbinding.value = false
  }
}

onMounted(() => {
  // 页面立即用本地 userInfo 渲染；本地绑定状态与 Bangumi 校验都不参与首屏阻塞。
  refreshCurrentUser()
  fetchStatus().then(() => {
    if (!disposed && isBound.value) verifyTokenNow({ silent: true })
  })
})

onBeforeUnmount(() => {
  disposed = true
})
</script>

<template>
  <div class="binding-page">
    <div class="page-head">
      <h2><i class="mdi mdi-link-variant"></i> 账号绑定</h2>
    </div>

    <div class="bind-card avatar-card">
      <div class="bind-card-head">
        <div class="provider">
          <i class="mdi mdi-account-circle-outline provider-logo avatar-provider-icon"></i>
          <div>
            <h3>个人头像</h3>
            <span class="provider-desc">支持 Bangumi、QQ 头像或自行上传</span>
          </div>
        </div>
        <span class="state-chip avatar-source-chip">{{ avatarSourceLabel }}</span>
      </div>
      <div class="bind-card-body avatar-body">
        <div class="avatar-preview">
          <img
            v-if="currentAvatar && !avatarBroken"
            :src="currentAvatar"
            alt="当前头像"
            @error="avatarBroken = true"
          />
          <span v-else>{{ userInitial }}</span>
        </div>
        <div class="avatar-controls">
          <div class="avatar-actions">
            <button
              class="btn btn-primary"
              :disabled="avatarBusy || !isBound"
              @click="useBangumiAvatarNow"
            >
              <i class="mdi mdi-account-circle"></i> 使用 Bangumi 头像
            </button>
            <button class="btn btn-ghost" :disabled="avatarBusy" @click="chooseAvatarFile">
              <i class="mdi mdi-upload-outline"></i> 上传图片
            </button>
            <button
              v-if="currentAvatar"
              class="btn btn-danger"
              :disabled="avatarBusy"
              @click="resetAvatarNow"
            >
              <i class="mdi mdi-restore"></i> 恢复默认
            </button>
            <input
              ref="fileInput"
              type="file"
              class="avatar-file-input"
              accept="image/jpeg,image/png,image/webp,image/gif"
              @change="onAvatarFileChange"
            />
          </div>
          <div class="qq-row">
            <input
              v-model="qqInput"
              type="text"
              inputmode="numeric"
              maxlength="12"
              placeholder="输入 QQ 号，自动获取 QQ 头像"
              @keyup.enter="useQqAvatarNow"
            />
            <button class="btn btn-primary" :disabled="avatarBusy" @click="useQqAvatarNow">
              <i class="mdi mdi-qqchat"></i> 使用 QQ 头像
            </button>
          </div>
          <p class="avatar-hint">
            上传支持 JPG、PNG、WebP、GIF，大小不超过 2MB；QQ 头像使用 QQ 官方头像直链，若无法显示会自动回退为用户名首字母。
          </p>
        </div>
      </div>
    </div>

    <!-- Bangumi 绑定：先用本地持久化信息渲染，验证 Token 有效期是异步动作 -->
    <div class="bind-card">
      <div class="bind-card-head">
        <div class="provider">
          <img class="provider-logo" src="/bgmlogo.png" alt="Bangumi" />
          <div>
            <h3>Bangumi</h3>
            <span class="provider-desc">同步收藏 / 评分 / 短评</span>
          </div>
        </div>
        <span class="state-chip" :style="{ background: stateTone.color + '1a', color: stateTone.color }">
          <span class="state-dot" :style="{ background: stateTone.color }"></span>{{ stateTone.label }}
        </span>
      </div>

      <div class="bind-card-body">
        <!-- 已绑定 -->
        <div v-if="isBound" class="bound-info">
          <img v-if="avatar" :src="avatar" class="bgm-avatar" alt="" />
          <div class="bgm-info">
            <div class="bgm-nickname">{{ status.bangumiNickname || status.bangumiUsername || 'Bangumi 用户' }}</div>
            <div class="bgm-username">
              <template v-if="status.bangumiUsername">@{{ status.bangumiUsername }}</template>
              <template v-if="status.bangumiUserId"> · UID {{ status.bangumiUserId }}</template>
              <a v-if="status.profile?.url" :href="status.profile.url" target="_blank" rel="noopener">
                <i class="mdi mdi-open-in-new"></i> 查看主页
              </a>
            </div>
            <p v-if="displayedStatusMessage" class="bgm-status">{{ displayedStatusMessage }}</p>
          </div>
          <div class="bgm-actions">
            <button
              class="btn btn-ghost"
              :disabled="verifying || statusLoading"
              @click="verifyTokenNow()"
            >
              <i class="mdi" :class="verifying ? 'mdi-loading mdi-spin' : 'mdi-shield-check-outline'"></i>
              {{ verifying ? '验证中...' : '验证 Token 有效期' }}
            </button>
            <button class="btn btn-danger" :disabled="unbinding" @click="unbind">
              <i class="mdi mdi-link-off"></i> {{ unbinding ? '解除中...' : '解除绑定' }}
            </button>
          </div>
        </div>

        <!-- 未绑定 -->
        <div v-else class="unbound-info">
          <p class="unbound-tip">
            绑定 Bangumi 账号后，可同步你的追番收藏，并在这部动画详情页同步评分与短评。
          </p>
          <div class="token-row">
            <input
              v-model="tokenInput"
              type="password"
              placeholder="输入 Bangumi Access Token"
              @keyup.enter="bindToken"
            />
            <button class="btn btn-primary" :disabled="binding" @click="bindToken">
              <i class="mdi mdi-link-variant"></i> {{ binding ? '绑定中...' : '绑定' }}
            </button>
          </div>
          <p class="token-hint">
            还没有 Token？
            <a :href="BANGUMI_ACCESS_TOKEN_URL" target="_blank" rel="noopener noreferrer">
              前往 Bangumi 创建 Access Token<i class="mdi mdi-open-in-new"></i>
            </a>
            ，登录后按页面提示生成并粘贴到上方输入框即可完成绑定。
          </p>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.binding-page { animation: in 0.35s ease-out; }
@keyframes in { from { opacity: 0; transform: translateY(6px); } to { opacity: 1; transform: translateY(0); } }

.bind-card {
  background: var(--al-bg); border: 1px solid var(--al-border-panel); border-radius: 16px;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.04), 0 6px 24px rgba(0, 0, 0, 0.05);
  overflow: hidden; max-width: 640px;
}
.avatar-card { margin-bottom: 18px; }
.avatar-provider-icon {
  display: flex; align-items: center; justify-content: center;
  font-size: 24px; color: var(--anime-accent-red); padding: 0;
}
.avatar-source-chip { background: rgba(var(--al-accent-rgb), 0.12); color: var(--anime-accent-red); }
.avatar-body { display: flex; align-items: flex-start; gap: 18px; flex-wrap: wrap; }
.avatar-preview {
  width: 88px; height: 88px; border-radius: 50%; flex-shrink: 0;
  overflow: hidden; display: flex; align-items: center; justify-content: center;
  font-size: 34px; font-weight: 700; color: var(--anime-accent-red);
  background: linear-gradient(135deg, rgba(var(--al-accent-rgb), 0.2), rgba(var(--al-accent-brown-rgb), 0.3));
  border: 2px solid rgba(var(--al-accent-rgb), 0.2);
}
.avatar-preview img { width: 100%; height: 100%; object-fit: cover; display: block; }
.avatar-controls { flex: 1; min-width: 240px; display: flex; flex-direction: column; gap: 10px; }
.avatar-actions { display: flex; flex-wrap: wrap; gap: 8px; }
.avatar-file-input { display: none; }
.qq-row { display: flex; gap: 8px; flex-wrap: wrap; }
.qq-row input {
  flex: 1; min-width: 150px; border: 1.5px solid var(--al-border-input); border-radius: 10px;
  padding: 9px 12px; font-size: 13px; outline: none; font-family: inherit;
  background: transparent; color: var(--anime-text-main);
}
.qq-row input:focus { border-color: var(--anime-accent-red); box-shadow: 0 0 0 4px rgba(var(--al-accent-rgb), 0.12); }
.avatar-hint { margin: 0; font-size: 12px; line-height: 1.6; color: var(--anime-text-secondary); opacity: 0.9; }
.bind-card-head {
  display: flex; align-items: center; justify-content: space-between; gap: 12px;
  padding: 18px 22px; border-bottom: 1px solid var(--al-border-neutral); flex-wrap: wrap;
}
.provider { display: flex; align-items: center; gap: 12px; }
.provider-logo { width: 40px; height: 40px; border-radius: 10px; background: var(--al-border-neutral); object-fit: contain; padding: 4px; }
.provider h3 { margin: 0; font-size: 16px; color: var(--anime-text-main); }
.provider-desc { font-size: 12px; color: var(--anime-text-secondary); }

.state-chip {
  display: inline-flex; align-items: center; gap: 6px;
  font-size: 12px; font-weight: 600; padding: 5px 12px; border-radius: 999px;
}
.state-dot { width: 7px; height: 7px; border-radius: 50%; }

.bind-card-body { padding: 22px; }
.bound-info { display: flex; align-items: center; gap: 16px; flex-wrap: wrap; }
.bgm-avatar { width: 72px; height: 72px; border-radius: 16px; object-fit: cover; background: var(--al-border-neutral); border: 1px solid var(--al-border-panel); }
.bgm-info { flex: 1; min-width: 200px; }
.bgm-nickname { font-size: 1.1rem; font-weight: 700; color: var(--anime-text-main); }
.bgm-username { font-size: 13px; color: var(--anime-text-secondary); margin-top: 2px; }
.bgm-username a { color: var(--anime-accent-red); text-decoration: none; margin-left: 6px; }
.bgm-username a:hover { text-decoration: underline; }
.bgm-status { margin: 6px 0 0; font-size: 12px; color: var(--anime-text-secondary); }
.bgm-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }

.unbound-tip { margin: 0 0 16px; font-size: 13px; color: var(--anime-text-secondary); line-height: 1.6; }
.token-row { display: flex; gap: 10px; }
.token-row input {
  flex: 1; border: 1.5px solid var(--al-border-input); border-radius: 10px;
  padding: 10px 14px; font-size: 13px; outline: none; font-family: inherit;
}
.token-row input:focus { border-color: var(--anime-accent-red); box-shadow: 0 0 0 4px rgba(var(--al-accent-rgb), 0.12); }
.token-hint { margin: 12px 0 0; font-size: 12px; color: var(--anime-text-secondary); opacity: 0.9; line-height: 1.7; }
.token-hint a {
  display: inline-flex; align-items: center; gap: 4px;
  color: var(--anime-accent-red); font-weight: 600; text-decoration: none;
  margin: 0 2px;
}
.token-hint a:hover { text-decoration: underline; }
</style>
