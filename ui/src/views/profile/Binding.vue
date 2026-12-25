<script setup>
import { ref, onMounted, computed } from 'vue'
import { askAppConfirm, showAppMessage } from '../../utils/ui-feedback'
import { getBangumiAccountStatus, bindBangumiAccount, unbindBangumiAccount } from '../../api/bangumi'
import { getCurrentUser, useBangumiAvatar, useQqAvatar, uploadAvatar, resetAvatar } from '../../api/auth'
import { useAuth } from '../../composables/useAuth'
import { BANGUMI_ACCESS_TOKEN_URL } from '../../utils/constants'

const { userInfo, setUserInfo } = useAuth()
const loading = ref(false)
const binding = ref(false)
const unbinding = ref(false)
const tokenInput = ref('')
const qqInput = ref('')
const avatarBusy = ref(false)
const avatarBroken = ref(false)
const fileInput = ref(null)
const status = ref({
  bound: false,
  tokenValid: false,
  tokenExpired: false,
  bangumiUserId: null,
  bangumiUsername: '',
  bangumiNickname: '',
  profile: null,
  statusMessage: '未绑定 Bangumi 账号'
})

const avatar = computed(() => {
  const p = status.value.profile
  return p?.avatar?.large || p?.avatar?.medium || p?.avatar?.small || ''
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
  if (!status.value.bound) {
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

const stateTone = computed(() => {
  if (!status.value.bound) return { label: '未绑定', color: '#6b7280' }
  if (status.value.tokenValid) return { label: '已绑定 · Token 有效', color: '#16a34a' }
  if (status.value.tokenExpired) return { label: '已绑定 · Token 过期', color: '#d97706' }
  return { label: '已绑定', color: '#6b7280' }
})

const fetchStatus = async () => {
  loading.value = true
  try {
    const res = await getBangumiAccountStatus()
    if (res?.code === 200 && res?.data) {
      status.value = res.data
    } else showAppMessage(res?.msg || '获取绑定状态失败', 'error')
  } catch (e) { showAppMessage(e.response?.data?.msg || '获取绑定状态失败', 'error') }
  finally { loading.value = false }
}

const bindToken = async () => {
  const token = tokenInput.value.trim()
  if (!token) { showAppMessage('请输入 Bangumi Access Token', 'warning'); return }
  binding.value = true
  try {
    const res = await bindBangumiAccount({ accessToken: token })
    if (res?.code === 200 && res?.data) {
      status.value = res.data
      tokenInput.value = ''
      showAppMessage('Bangumi 账号绑定成功', 'success')
      await refreshCurrentUser()
    } else showAppMessage(res?.msg || '绑定失败', 'error')
  } catch (e) { showAppMessage(e.response?.data?.msg || '绑定失败', 'error') }
  finally { binding.value = false }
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
      status.value = {
        bound: false, tokenValid: false, tokenExpired: false,
        bangumiUserId: null, bangumiUsername: '', bangumiNickname: '',
        profile: null, statusMessage: '未绑定 Bangumi 账号'
      }
      showAppMessage('已解除 Bangumi 绑定', 'success')
    } else showAppMessage(res?.msg || '解除绑定失败', 'error')
  } catch (e) { showAppMessage('解除绑定失败', 'error') }
  finally { unbinding.value = false }
}

onMounted(() => {
  fetchStatus()
  refreshCurrentUser()
})
</script>

<template>
  <div class="binding-page">
    <div class="page-head">
      <h2><i class="mdi mdi-link-variant"></i> 账号绑定</h2>
    </div>

    <div v-if="!loading" class="bind-card avatar-card">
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
              :disabled="avatarBusy || !status.bound"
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

    <div v-if="loading" class="bind-skeleton"></div>

    <!-- Bangumi 绑定 -->
    <div v-else class="bind-card">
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
        <div v-if="status.bound" class="bound-info">
          <img v-if="avatar" :src="avatar" class="bgm-avatar" alt="" />
          <div class="bgm-info">
            <div class="bgm-nickname">{{ status.bangumiNickname || status.bangumiUsername }}</div>
            <div class="bgm-username">
              @{{ status.bangumiUsername }} · UID {{ status.bangumiUserId }}
              <a v-if="status.profile?.url" :href="status.profile.url" target="_blank" rel="noopener">
                <i class="mdi mdi-open-in-new"></i> 查看主页
              </a>
            </div>
            <p v-if="status.statusMessage" class="bgm-status">{{ status.statusMessage }}</p>
          </div>
          <button class="btn btn-danger" :disabled="unbinding" @click="unbind">
            <i class="mdi mdi-link-off"></i> {{ unbinding ? '解除中...' : '解除绑定' }}
          </button>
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

.bind-skeleton {
  height: 240px; border-radius: 16px;
  background: linear-gradient(135deg, var(--anime-bg-beige) 25%, var(--al-bg-beige-7) 50%, var(--anime-bg-beige) 75%);
  background-size: 200% 100%;
  animation: br-shim 1.4s ease-in-out infinite;
}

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
