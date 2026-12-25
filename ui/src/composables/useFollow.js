import { ref } from 'vue'
import { showAppMessage, showAppNotice } from '../utils/ui-feedback'
import { followStatusLabel } from '../utils/followStatus'
import { useAuth } from './useAuth'
import {
  getFollowStatus,
  setFollowStatus as apiSetFollowStatus,
  createFollow,
  removeFollow,
} from '../api/follows'

/**
 * 追番状态管理。
 * 此前 checkFollowStatus/setFollowStatus/toggleFollow/upgradeFollowWishToWatching
 * 在 Player.vue 与 AnimeDetail.vue 中几乎逐字重复，统一收敛到这里。
 */
export function useFollow() {
  const { token } = useAuth()

  // 请求序号，防过期响应覆盖
  let checkSeq = 0

  const isFollowing = ref(false)
  const followStatus = ref('watching')
  const followLoading = ref(false)

  const maybeShowAutoFillNotice = async (res) => {
    if (!res?.data?.autoFillTriggered) return false
    await showAppNotice({
      title: '已为你启动资源补全',
      message: res.data.autoFillMessage || '检测到当前资源有缺漏，后台已开始自动补全缺失剧集。',
      confirmText: '知道了'
    })
    return true
  }

  const checkFollowStatus = async (animeId) => {
    if (!token.value || !animeId) {
      isFollowing.value = false
      followStatus.value = 'wish'
      return
    }

    // 请求序号，避免快速切换番剧时旧响应覆盖新状态
    const seq = ++checkSeq
    try {
      const body = await getFollowStatus(animeId)
      if (seq !== checkSeq) return
      if (body?.code === 200 && body.data) {
        isFollowing.value = true
        followStatus.value = body.data.status || 'watching'
      } else {
        isFollowing.value = false
        followStatus.value = 'wish'
      }
    } catch (e) {
      if (seq !== checkSeq) return
      console.error('检查追番状态失败:', e)
      isFollowing.value = false
      followStatus.value = 'wish'
    }
  }

  const setFollowStatus = async (animeId, status, animeData) => {
    if (!token.value) {
      showAppMessage('请先登录', 'warning')
      return false
    }
    if (!animeId || !animeData) {
      showAppMessage('请等待数据加载完成', 'warning')
      return false
    }

    followLoading.value = true
    try {
      let noticeShown = false
      if (isFollowing.value) {
        const res = await apiSetFollowStatus(animeId, status)
        noticeShown = await maybeShowAutoFillNotice(res)
      } else {
        const res = await createFollow({
          animeId: Number(animeId),
          animeTitle: animeData.titles?.[0]?.title || '未知',
          imageUrl: animeData.imageUrl || '',
          status
        })
        noticeShown = await maybeShowAutoFillNotice(res)
      }
      isFollowing.value = true
      followStatus.value = status
      if (!noticeShown) {
        showAppMessage(`已标记为「${followStatusLabel(status)}」`, 'success')
      }
      return true
    } catch (error) {
      console.error('更新追番状态失败:', error)
      showAppMessage('操作失败，请重试', 'error')
      return false
    } finally {
      followLoading.value = false
    }
  }

  const toggleFollow = async (animeId, animeData) => {
    if (!token.value) {
      showAppMessage('请先登录', 'warning')
      return
    }
    if (!animeId || !animeData) {
      showAppMessage('番剧数据未就绪，请稍后重试', 'warning')
      return
    }

    followLoading.value = true
    try {
      if (isFollowing.value) {
        await removeFollow(animeId)
        isFollowing.value = false
        showAppMessage('已取消追番', 'success')
      } else {
        const res = await createFollow({
          animeId: Number(animeId),
          animeTitle: animeData?.titles?.[0]?.title || '未知',
          imageUrl: animeData?.imageUrl || ''
        })
        isFollowing.value = true
        if (!(await maybeShowAutoFillNotice(res))) {
          showAppMessage('追番成功', 'success')
        }
      }
    } catch (e) {
      console.error('切换追番状态失败:', e)
      showAppMessage('操作失败，请重试', 'error')
    } finally {
      followLoading.value = false
    }
  }

  const upgradeFollowWishToWatching = async (animeId) => {
    if (!token.value || !isFollowing.value || followStatus.value !== 'wish' || !animeId) return
    try {
      await apiSetFollowStatus(animeId, 'watching')
      followStatus.value = 'watching'
    } catch (e) {
      console.debug('追番自动升级失败:', e)
    }
  }

  return {
    isFollowing,
    followStatus,
    followLoading,
    checkFollowStatus,
    setFollowStatus,
    toggleFollow,
    upgradeFollowWishToWatching
  }
}
