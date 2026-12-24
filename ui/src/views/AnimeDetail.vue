<template>
  <div class="page skeleton-page" v-if="loading">
    <div class="anime-detail-layout">
      <div class="anime-left-column">
        <div class="anime-skeleton-card">
          <div class="sk-img"></div>
          <div class="sk-line" style="width: 72%"></div>
          <div class="sk-line" style="width: 94%"></div>
          <div class="sk-line" style="width: 60%"></div>
        </div>

        <div class="anime-skeleton-card">
          <div class="sk-line" style="width: 40%"></div>
          <div class="sk-line" style="width: 92%"></div>
          <div class="sk-line" style="width: 88%"></div>
          <div class="sk-line" style="width: 90%"></div>
          <div class="sk-line" style="width: 84%"></div>
          <div class="sk-line" style="width: 86%"></div>
        </div>

        <div class="anime-skeleton-card">
          <div class="sk-line" style="width: 40%"></div>
          <div class="sk-line" style="width: 92%"></div>
          <div class="sk-line" style="width: 88%"></div>
        </div>
      </div>

      <div class="anime-sidebar">
        <div class="anime-skeleton-card">
          <div class="sk-line" style="width: 50%"></div>
          <div class="sk-line" style="width: 90%"></div>
          <div class="sk-line" style="width: 84%"></div>
          <div class="sk-line" style="width: 88%"></div>
          <div class="sk-line" style="width: 80%"></div>
        </div>

        <div class="anime-skeleton-card">
          <div class="sk-line" style="width: 40%"></div>
          <div class="sk-img" style="height: 140px"></div>
        </div>
      </div>
    </div>
  </div>
  <div class="page-wrapper" v-else-if="bgmMiss">
    <div class="bgm-miss">
      <i class="mdi mdi-movie-open-off-outline bgm-miss-icon"></i>
      <h3 class="bgm-miss-title">未匹配到对应的弹弹番剧</h3>
      <p class="bgm-miss-hint">
        Bangumi 条目 #{{ bgmMissSubjectId }} 在弹弹play 中暂无对应番剧，可能是弹弹play 未维护与该条目的绑定关系。
      </p>
      <p v-if="canManualBindBgm" class="bgm-miss-hint">可以按名称手动搜索同名番剧并绑定后播放，也可以前往「番剧资料库」查询。</p>
      <p v-else class="bgm-miss-hint">可前往「番剧资料库」按名称查询同题材或同名番剧。</p>
      <div v-if="canManualBindBgm" class="bgm-bind-panel">
        <p class="bgm-bind-tip">如果该条目在弹弹中实际存在，也可以直接搜索并绑定到你当前的追番记录：</p>
        <div class="bgm-bind-search">
          <input
            v-model="bgmBindKeyword"
            type="text"
            :placeholder="bgmFollowTitle ? `搜索「${bgmFollowTitle}」` : '输入番剧名搜索弹弹'"
            @keyup.enter="bgmBindSearch"
          />
          <button class="bgm-miss-btn primary" :disabled="bgmBindSearching" @click="bgmBindSearch">
            {{ bgmBindSearching ? '搜索中...' : '搜索' }}
          </button>
        </div>
        <div v-if="bgmBindResults.length" class="bgm-bind-results">
          <button v-for="a in bgmBindResults" :key="a.animeId" class="bgm-bind-item" @click="bgmBindPick(a)">
            <img v-if="a.imageUrl" :src="a.imageUrl" alt="" loading="lazy" />
            <span class="bgm-bind-item-main">
              <span class="bgm-bind-title">{{ a.animeTitle || a.title }}</span>
              <span class="bgm-bind-id">ID: {{ a.animeId }}</span>
            </span>
          </button>
        </div>
        <p v-else-if="bgmBindSearched && !bgmBindSearching" class="bgm-bind-empty">未找到相关番剧，可尝试更换关键词</p>
      </div>
      <div class="bgm-miss-actions">
        <button class="bgm-miss-btn primary" @click="goDiscoverDatabase">
          <i class="mdi mdi-database-search"></i>前往番剧资料库
        </button>
        <a class="bgm-miss-btn ghost" :href="bgmMissSubjectUrl" target="_blank" rel="noopener noreferrer">
          <i class="mdi mdi-open-in-new"></i>查看 Bangumi 原条目
        </a>
        <button class="bgm-miss-btn ghost" @click="router.back()">
          <i class="mdi mdi-arrow-left"></i>返回
        </button>
      </div>
    </div>
  </div>
  <div class="page-wrapper" v-else-if="error">
    <div class="error">数据加载失败: {{ error }}</div>
  </div>
  <div class="page" v-else>
    <div class="anime-detail-layout">
      <!-- 左侧：头部信息和分集 -->
      <div class="anime-left-column">
        <!-- 头部信息 -->
        <AnimeHeroSection
          :anime-data="animeData"
          :title-info="titleInfo"
          :is-on-air="isOnAir"
          :air-day-text="airDayText"
          :rating-main="ratingMain"
          :rating-bangumi="ratingBangumi"
          :rating-anidb="ratingAnidb"
          :main-episodes="mainEpisodes"
          :total-episodes="totalEpisodes"
          :formatted-summary="formattedSummary"
          :is-summary-expanded="isSummaryExpanded"
          :is-following="isFollowing"
          :follow-status="followStatus"
          :follow-loading="followLoading"
          @update:is-summary-expanded="isSummaryExpanded = $event"
          @toggleFollow="() => toggleFollow(resolvedAnimeId, animeData)"
          @set-follow-status="(s) => setFollowStatus(resolvedAnimeId, s, animeData)"
        />

        <AnimeLastWatchSection
          v-if="showLastWatchSection"
          :loading="resumeLoading"
          :progress="animeResume"
          :episode-line="resumeEpisodeLine"
          :progress-text="resumeProgressText"
          :last-play-text="resumeLastPlayText"
          :continue-disabled="!canResumeContinue"
          :next-disabled="!canWatchNextEpisode"
          @continue="continueFromHistory"
          @next="watchNextEpisode"
        />

        <AnimeDownloadProgress :anime-id="resolvedAnimeId" />

        <!-- 分集/评论切换：仅当评论区可用时展示 -->
        <div v-if="showCommentsTab" class="detail-section-tabs">
          <button
            class="detail-section-tab"
            :class="{ active: activeSection === 'episodes' }"
            @click="activeSection = 'episodes'"
          >分集</button>
          <button
            class="detail-section-tab"
            :class="{ active: activeSection === 'comments' }"
            @click="activeSection = 'comments'"
          >评论区</button>
        </div>

        <!-- 分集区 -->
        <EpisodeListSection
          v-if="activeSection === 'episodes'"
          :episodes="animeData.episodes"
          :main-count="mainEpisodes.length"
          :total-count="animeData.episodes.length"
          :playable-episode-keys="playableEpisodeKeys"
          :watched-episode-numbers="watchedEpisodeNumbers"
          @playEpisode="playEpisode"
        />

        <!-- 评论区内容 -->
        <div v-if="activeSection === 'comments' && bangumiSubjectId" class="detail-comments-section">
          <BangumiCollectionCard
            v-if="showBangumiCollectionCard"
            :subject-id="bangumiSubjectId"
            :subject-url="bangumiSubjectUrl"
            :collection-form="bgmCollectionForm"
            :edit-mode="bgmCollectionEditMode"
            :exists="bgmCollectionExists"
            :loading="bgmCollectionLoading"
            :saving="bgmCollectionSaving"
            @update:edit-mode="bgmCollectionEditMode = $event"
            @update:collection-form="bgmCollectionForm = $event"
            @refresh="fetchBangumiCollection"
            @save="submitBangumiCollection"
            @cancel="cancelBangumiEdit"
          />

          <div v-else-if="showBangumiBindHint" class="bangumi-bind-hint-card">
            已登录。绑定 Bangumi 账号后，可在这里同步评分和短评。
            <router-link to="/profile/binding">前往个人中心绑定</router-link>
          </div>

          <p class="comments-source-hint">
            评论来自
            <a :href="BANGUMI_BASE_URL" target="_blank" rel="noopener noreferrer">{{ BANGUMI_BASE_URL }}</a>
            ，查看原页面：
            <a :href="bangumiSubjectUrl" target="_blank" rel="noopener noreferrer">{{ bangumiSubjectUrl }}</a>
          </p>
          <BangumiComments
            :subject-id="bangumiSubjectId"
            @unavailable="handleCommentsUnavailable"
          />
        </div>

        <!-- 预告片 -->
        <TrailerCarousel :trailers="animeData.trailers" />

        <!-- 外部链接和版权 -->
        <FooterLinks :databases="animeData.onlineDatabases" />
      </div>

      <!-- 右侧边栏 -->
      <div class="anime-sidebar">
        <!-- 制作信息 -->
        <MetadataCard
          :staff-list="staffList"
          :tags="animeData.tags"
        />

        <!-- 相关作品 -->
        <RelatedWorksCarousel :relateds="animeData.relateds" />
      </div>
    </div>

    <ResourceSelectDialog
      :open="showResourceDialog"
      :resources="selectedResources"
      :title="selectedEpisodeTitle"
      @select="selectResource"
      @close="closeResourceDialog"
    />
  </div>
</template>

<script setup>
import { ref, computed, onMounted, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showAppMessage } from '../utils/ui-feedback';
import { getAnimeRawJson, getAnimeRawJsonBySubject, searchDandanAnimes } from '../api/anime';
import { bindFollow } from '../api/follows';
import { getPlayResume } from '../api/playHistory';
import { getCurrentUser } from '../api/auth';
import { getSubjectCollection, saveSubjectCollection } from '../api/bangumi';
import { useAuth } from '../composables/useAuth';
import { useAnimeData } from '../composables/useAnimeData';
import { useAnimeDerived } from '../composables/useAnimeDerived';
import { useBangumiWatched } from '../composables/useBangumiWatched';
import { useFollow } from '../composables/useFollow';
import { useResourceSelection } from '../composables/useResourceSelection';
import { BANGUMI_BASE_URL } from '../utils/constants';
import {
  isFuture,
  filterMainEpisodes,
  filterSpecialEpisodes,
  buildPlayableEpisodeKeys,
  getEpisodeResources,
} from '../utils/episodes';
import { formatDateTime } from '../utils/format';
import AnimeHeroSection from '../components/anime/AnimeHeroSection.vue';
import EpisodeListSection from '../components/anime/EpisodeListSection.vue';
import TrailerCarousel from '../components/anime/TrailerCarousel.vue';
import RelatedWorksCarousel from '../components/anime/RelatedWorksCarousel.vue';
import MetadataCard from '../components/anime/MetadataCard.vue';
import FooterLinks from '../components/anime/FooterLinks.vue';
import BangumiComments from '../components/anime/BangumiComments.vue';
import BangumiCollectionCard from '../components/anime/BangumiCollectionCard.vue';
import AnimeLastWatchSection from '../components/anime/AnimeLastWatchSection.vue';
import AnimeDownloadProgress from '../components/anime/AnimeDownloadProgress.vue';
import ResourceSelectDialog from '../components/anime/ResourceSelectDialog.vue';

// Props
const props = defineProps({
  bgmMode: {
    type: Boolean,
    default: false
  }
});

// State
const isSummaryExpanded = ref(false);
const route = useRoute();
const router = useRouter();
const { token, isLoggedIn, userInfo, setUserInfo } = useAuth();
const { isFollowing, followStatus, followLoading, checkFollowStatus, setFollowStatus, toggleFollow } = useFollow();
const { showResourceDialog, selectedResources, selectedEpisodeTitle, closeResourceDialog, selectResource, playEpisode } =
  useResourceSelection({
    router,
    getAnimeId: () => resolvedAnimeId.value,
    getExistingEpisodes: () => existingEpisodes.value,
  });
const activeSection = ref('episodes'); // 'episodes' | 'comments'
const commentsAvailable = ref(true);
const currentUserInfo = ref(null);
const bgmCollectionLoading = ref(false);
const bgmCollectionSaving = ref(false);
const bgmCollectionEditMode = ref(false);
const bgmCollectionExists = ref(false);
const bgmCollectionForm = ref({
  type: 3,
  rate: 0,
  comment: ''
});

const animeResume = ref(null);
const resumeLoading = ref(false);

// bgmMode 下 animeId 来自 API 响应，否则来自路由参数
const resolvedAnimeId = ref(null);

// ===== bgmMode：弹弹未收录该 Bangumi 条目的引导状态 =====
// 弹弹 bgmtv 未命中时上游仍返回 HTTP 200：{ "bangumi": null, "success": false, "errorCode": 7, ... }，
// 借此识别"该条目在弹弹无数据"，展示专属引导（前往番剧资料库搜索），而不是通用报错。
const bgmMiss = ref(false);
const bgmMissSubjectId = ref(null);
const bgmMissSubjectUrl = computed(() =>
  bgmMissSubjectId.value ? `${BANGUMI_BASE_URL}subject/${bgmMissSubjectId.value}` : BANGUMI_BASE_URL
);

// bgmMode 下从追番页带入的追番记录上下文：
// followId 用于把"仅关联 Bangumi"的追番绑定到弹弹番剧；name 是追番标题，作手动搜索默认词
const bgmFollowId = computed(() =>
  props.bgmMode && route.query.follow ? Number(route.query.follow) || null : null
);
const bgmFollowTitle = computed(() =>
  typeof route.query.name === 'string' && route.query.name.trim() ? route.query.name.trim() : ''
);
// 排行榜/猜你喜欢等入口跳转到本页时随 ?title= 携带的条目标题；
// 弹弹未命中时作为前往「番剧资料库」搜索的默认关键词（追番入口由上面的 ?name= 兜底）
const bgmSearchTitle = computed(() => {
  const t = route.query.title;
  if (typeof t === 'string' && t.trim()) return t.trim();
  return bgmFollowTitle.value;
});
const canManualBindBgm = computed(() => props.bgmMode && !!bgmFollowId.value && !!token.value);

// 手动绑定（bgm 未命中时）：搜索弹弹条目并绑定到对应追番记录
const bgmBindKeyword = ref('');
const bgmBindSearching = ref(false);
const bgmBindSearched = ref(false);
const bgmBindResults = ref([]);

const bgmBindSearch = async () => {
  const kw = bgmBindKeyword.value.trim();
  if (!kw) return;
  bgmBindSearching.value = true;
  bgmBindSearched.value = true;
  try {
    const res = await searchDandanAnimes(kw);
    const raw = res?.data;
    const listRaw = raw?.animes || raw?.data?.animes || [];
    bgmBindResults.value = Array.isArray(listRaw) ? listRaw : [];
  } catch (e) {
    bgmBindResults.value = [];
    showAppMessage('搜索失败，请稍后重试', 'error');
  } finally {
    bgmBindSearching.value = false;
  }
};

const bgmBindPick = async (anime) => {
  const followId = bgmFollowId.value;
  if (!followId) return;
  const title = anime.animeTitle || anime.title;
  try {
    const res = await bindFollow(followId, {
      animeId: anime.animeId,
      animeTitle: title,
      imageUrl: anime.imageUrl,
    });
    if (res?.code !== 200) {
      showAppMessage(res?.msg || '绑定失败', 'error');
      return;
    }
    showAppMessage(`已绑定「${title}」，正在打开详情...`, 'success');
    bgmBindKeyword.value = '';
    bgmBindResults.value = [];
    bgmBindSearched.value = false;
    // 跳到该弹弹番剧的常规详情页继续浏览/播放
    router.replace(`/anime/${anime.animeId}`);
  } catch (e) {
    showAppMessage(e.response?.data?.msg || '绑定失败', 'error');
  }
};

// bgmMode 未命中且带追番上下文时：把追番标题默认填入搜索框并自动搜一次，省去手动输入
watch(
  () => [bgmMiss.value, bgmFollowId.value, token.value],
  () => {
    const want = bgmFollowTitle.value;
    if (bgmMiss.value && bgmFollowId.value && token.value && want && bgmBindKeyword.value !== want) {
      bgmBindKeyword.value = want;
      bgmBindSearch();
    }
  }
);

// bgmMode 查到弹弹数据后，把从追番页带入的未绑定记录自动绑定（等效旧的"自动匹配"，无需用户再点一次）
const tryAutoBindFollow = async () => {
  const followId = bgmFollowId.value;
  const animeId = resolvedAnimeId.value;
  if (!props.bgmMode || !followId || !animeId || !token.value || !animeData.value) return;
  try {
    const payload = { animeId, imageUrl: animeData.value.imageUrl || '' };
    const t = animeData.value.titles?.[0]?.title || animeData.value.title;
    if (t) payload.animeTitle = t;
    const res = await bindFollow(followId, payload);
    if (res?.code === 200) {
      // 绑定后再确认一次追番状态，避免详情页按钮状态滞后
      checkFollowStatus(animeId);
    }
  } catch (e) {
    // 未登录或接口异常不影响浏览，静默处理
  }
};
watch(
  () => resolvedAnimeId.value,
  (id) => {
    if (id) tryAutoBindFollow();
  }
);

// 响应返回后标记是否"弹弹未找到"；上游/网络异常时清空标记并继续按普通错误处理
const markBgmMiss = (subjectId) => (res) => {
  const upstream = res && res.code === 200 ? res.data : null;
  const miss = !!(upstream && upstream.bangumi == null && upstream.success === false);
  bgmMiss.value = miss;
  bgmMissSubjectId.value = miss ? subjectId : null;
  return res;
};
const onBgmFetchError = (e) => {
  bgmMiss.value = false;
  bgmMissSubjectId.value = null;
  throw e;
};
const goDiscoverDatabase = () => {
  // 直达发现页「番剧资料库」Tab（Search 按 ?tab=database 切换）；
  // 携带条目标题作 ?dbq=，由发现页自动填入搜索框并触发搜索
  const query = { tab: 'database' };
  const title = bgmSearchTitle.value;
  if (title) query.dbq = title;
  router.push({ path: '/search', query });
};

// Fetch Data
const { animeData, existingEpisodes, loading, error, fetchAnimeData, fetchSeq } = useAnimeData({
  getAnimeId: () => resolvedAnimeId.value || route.params.animeId,
  fetchAnime: () => {
    if (props.bgmMode && route.params.subjectId) {
      return getAnimeRawJsonBySubject(route.params.subjectId)
        .then(markBgmMiss(route.params.subjectId))
        .catch(onBgmFetchError);
    }
    return getAnimeRawJson(resolvedAnimeId.value || route.params.animeId)
      .then(markBgmMiss(null))
      .catch(onBgmFetchError);
  },
  initialLoading: true,
  onDataLoaded: (animeId) => {
    // bgmMode 下从响应中提取 animeId 用于后续接口调用
    let targetAnimeId = animeId;
    if (props.bgmMode && animeData.value?.animeId) {
      targetAnimeId = animeData.value.animeId;
    }
    resolvedAnimeId.value = targetAnimeId;
    // 检查是否已追番
    checkFollowStatus(targetAnimeId);
    return targetAnimeId;
  },
  onAfterFetch: () => {
    fetchAnimeResume();
  },
});

const fetchAnimeResume = async () => {
  const seq = fetchSeq.value
  if (!token.value) {
    animeResume.value = null;
    resumeLoading.value = false;
    return;
  }
  resumeLoading.value = true;
  try {
    const body = await getPlayResume(resolvedAnimeId.value);
    if (seq !== fetchSeq.value) return
    if (body?.code === 200) {
      animeResume.value = body.data ?? null;
    } else {
      animeResume.value = null;
    }
  } catch (e) {
    if (seq !== fetchSeq.value) return
    animeResume.value = null;
  } finally {
    if (seq === fetchSeq.value) resumeLoading.value = false;
  }
};

onMounted(async () => {
  await refreshCurrentUserInfo();
  fetchAnimeData();
});

// Watch route params
watch(
  () => [props.bgmMode, route.params.animeId, route.params.subjectId],
  () => {
    resolvedAnimeId.value = null;
    bgmMiss.value = false;
    bgmMissSubjectId.value = null;
    bgmBindKeyword.value = '';
    bgmBindResults.value = [];
    bgmBindSearched.value = false;
    closeResourceDialog();
    isSummaryExpanded.value = false;
    activeSection.value = 'episodes';
    commentsAvailable.value = true;
    bgmCollectionEditMode.value = false;
    bgmCollectionExists.value = false;
    bgmCollectionForm.value = { type: 3, rate: 0, comment: '' };
    animeResume.value = null;
    fetchAnimeData();
  }
);

// Computed Properties
const mainEpisodes = computed(() => filterMainEpisodes(animeData.value?.episodes));

const {
  isOnAir,
  ratingMain,
  ratingBangumi,
  ratingAnidb,
  totalEpisodes,
  formattedSummary,
  titleInfo,
  airDayText,
  staffList,
} = useAnimeDerived(animeData);

const playableEpisodeKeys = computed(() => buildPlayableEpisodeKeys(existingEpisodes.value));

const bangumiSubjectId = computed(() => {
  const url = animeData.value?.bangumiUrl;
  if (!url) return null;
  const match = String(url).match(/\/subject\/(\d+)/);
  return match ? match[1] : null;
});

const bangumiSubjectUrl = computed(() => {
  const url = animeData.value?.bangumiUrl;
  if (url && /\/subject\/\d+/.test(String(url))) {
    return String(url);
  }
  return bangumiSubjectId.value ? `${BANGUMI_BASE_URL}subject/${bangumiSubjectId.value}` : BANGUMI_BASE_URL;
});

const showCommentsTab = computed(() => bangumiSubjectId.value !== null && commentsAvailable.value);

const showLastWatchSection = computed(() => {
  if (!isLoggedIn.value || loading.value || error.value) return false;
  return resumeLoading.value || !!animeResume.value;
});

const historyResolvedEpisodeId = computed(() => {
  const h = animeResume.value;
  if (!h) return '';
  if (h.episodeId !== undefined && h.episodeId !== null && String(h.episodeId).trim() !== '') {
    return String(h.episodeId);
  }
  const vid = h.videoId;
  if (!vid) return '';
  const row = existingEpisodes.value.find((r) => String(r.id) === String(vid));
  return row?.episodeId != null ? String(row.episodeId) : '';
});

const nextPlayableEpisodeAfterHistory = computed(() => {
  const eps = animeData.value?.episodes;
  if (!eps?.length || !animeResume.value) return null;
  const curId = historyResolvedEpisodeId.value;
  if (!curId) return null;
  const idx = eps.findIndex((ep) => String(ep.episodeId) === curId);
  if (idx < 0) return null;
  for (let i = idx + 1; i < eps.length; i++) {
    const ep = eps[i];
    if (isFuture(ep)) continue;
    const resources = getEpisodeResources(existingEpisodes.value, ep.episodeId);
    if (resources.length) return ep;
  }
  return null;
});

const canResumeContinue = computed(() => Boolean(animeResume.value?.videoId));
const canWatchNextEpisode = computed(() => nextPlayableEpisodeAfterHistory.value != null);

const resumeProgressText = computed(() => {
  const item = animeResume.value;
  if (!item) return '';
  const progress = Number(item.progressSeconds || 0);
  const duration = Number(item.durationSeconds || 0);
  const percent = Number(item.progressPercentage || 0);
  if (!duration) return `${progress} 秒`;
  return `${progress} 秒 / ${duration} 秒（${Math.min(100, Math.max(0, percent))}%）`;
});

const resumeLastPlayText = computed(() => formatDateTime(animeResume.value?.lastPlayTime, ''));

const resumeEpisodeLine = computed(() => {
  const h = animeResume.value;
  if (!h) return '';
  const epId = historyResolvedEpisodeId.value;
  if (epId) {
    const ep = animeData.value?.episodes?.find((e) => String(e.episodeId) === epId);
    const num = ep?.episodeNumber;
    const title = ep?.episodeTitle;
    if (num && title) return `第${num}话 ${title}`;
    if (title) return title;
    if (num) return `第${num}话`;
  }
  if (h.videoName && String(h.videoName).trim()) return h.videoName;
  if (h.episodeId !== undefined && h.episodeId !== null && String(h.episodeId).trim() !== '') {
    return `第 ${h.episodeId} 话`;
  }
  return h.videoId ? `视频 #${h.videoId}` : '最近播放';
});
const isBangumiBound = computed(() => Boolean(currentUserInfo.value?.bangumiBound));
const showBangumiCollectionCard = computed(() => isLoggedIn.value && isBangumiBound.value && bangumiSubjectId.value !== null);
const showBangumiBindHint = computed(() => isLoggedIn.value && !isBangumiBound.value && bangumiSubjectId.value !== null);

// 已绑定 Bangumi 时拉取"已看过"的剧集，用于选集列表标记
const { watchedEpisodeNumbers } = useBangumiWatched(
  resolvedAnimeId,
  computed(() => isLoggedIn.value && isBangumiBound.value && bangumiSubjectId.value !== null)
);

watch(
  () => [bangumiSubjectId.value, showBangumiCollectionCard.value],
  ([subjectId, visible]) => {
    if (!visible || !subjectId) {
      return;
    }
    fetchBangumiCollection();
  }
);

// Event Handlers
const handleCommentsUnavailable = () => {
  commentsAvailable.value = false;
  activeSection.value = 'episodes';
};

const loadCurrentUserInfo = () => {
  currentUserInfo.value = userInfo.value;
};

const refreshCurrentUserInfo = async () => {
  if (!token.value) {
    currentUserInfo.value = null;
    return;
  }

  try {
    const body = await getCurrentUser();
    if (body?.code === 200 && body?.data) {
      currentUserInfo.value = body.data;
      setUserInfo(body.data);
      return;
    }
  } catch {
    // ignore and fallback to local cache
  }

  loadCurrentUserInfo();
};

let bangumiCollectionSeq = 0
const fetchBangumiCollection = async () => {
  if (!showBangumiCollectionCard.value || !bangumiSubjectId.value) {
    return;
  }

  const seq = ++bangumiCollectionSeq
  const subjectId = bangumiSubjectId.value
  bgmCollectionLoading.value = true;
  try {
    const response = await getSubjectCollection(subjectId);
    if (seq !== bangumiCollectionSeq) return
    if (response?.code === 200 && response?.data) {
      bgmCollectionForm.value = {
        type: Number(response.data.type || 3),
        rate: Number(response.data.rate || 0),
        comment: response.data.comment || ''
      };
      bgmCollectionExists.value = true;
      return;
    }

    if (response?.code === 404) {
      if (seq !== bangumiCollectionSeq) return
      bgmCollectionForm.value = { type: 3, rate: 0, comment: '' };
      bgmCollectionExists.value = false;
      return;
    }

    if (seq !== bangumiCollectionSeq) return
    showAppMessage(response?.msg || '读取 Bangumi 收藏状态失败', 'error');
  } catch (error) {
    if (seq !== bangumiCollectionSeq) return
    if (error.response?.data?.code === 404) {
      bgmCollectionForm.value = { type: 3, rate: 0, comment: '' };
      bgmCollectionExists.value = false;
      return;
    }
    showAppMessage(error.response?.data?.msg || '读取 Bangumi 收藏状态失败', 'error');
  } finally {
    if (seq === bangumiCollectionSeq) bgmCollectionLoading.value = false;
  }
};

const submitBangumiCollection = async () => {
  if (!bangumiSubjectId.value) {
    return;
  }

  bgmCollectionSaving.value = true;
  try {
    const payload = {
      type: Number(bgmCollectionForm.value.type || 3),
      rate: Number(bgmCollectionForm.value.rate || 0),
      comment: bgmCollectionForm.value.comment || ''
    };
    const response = await saveSubjectCollection(bangumiSubjectId.value, payload);
    if (response?.code === 200) {
      showAppMessage('已同步到 Bangumi', 'success');
      bgmCollectionEditMode.value = false;
      bgmCollectionExists.value = true;
      await fetchBangumiCollection();
      return;
    }
    showAppMessage(response?.msg || '提交 Bangumi 评分失败', 'error');
  } catch (error) {
    showAppMessage(error.response?.data?.msg || '提交 Bangumi 评分失败', 'error');
  } finally {
    bgmCollectionSaving.value = false;
  }
};

const cancelBangumiEdit = async () => {
  bgmCollectionEditMode.value = false;
  await fetchBangumiCollection();
};

const continueFromHistory = () => {
  const h = animeResume.value;
  if (!h?.videoId) return;
  router.push({
    name: 'Player',
    params: { videoId: String(h.videoId) },
    query: {
      animeId: String(resolvedAnimeId.value),
      episodeId: String(h.episodeId ?? ''),
    },
  });
};

const watchNextEpisode = () => {
  const ep = nextPlayableEpisodeAfterHistory.value;
  if (ep) playEpisode(ep);
};
</script>

<style scoped>
/* Page Wrapper */
.page-wrapper {
  max-width: 1200px;
  margin: 0 auto;
  background: var(--al-bg);
  border-radius: 32px;
  box-shadow: 0 20px 40px -12px rgba(0, 0, 0, 0.2);
  padding: 32px;
  min-height: 400px;
}

.loading,
.error {
  text-align: center;
  font-size: 1.2rem;
  color: var(--al-text-secondary);
  padding: 60px;
}

.page {
  background: var(--al-bg);
  border-radius: 32px;
  overflow: hidden;
  padding: 32px;
}

.skeleton-page {
  min-height: 520px;
}

.anime-skeleton-card {
  background: var(--al-bg);
  border: 1px solid var(--al-bg-beige-6);
  border-radius: 16px;
  padding: 14px;
  margin-bottom: 16px;
}

.sk-img,
.sk-line {
  background: linear-gradient(90deg, var(--al-bg-beige) 25%, var(--al-bg-beige-7) 50%, var(--al-bg-beige) 75%);
  background-size: 200% 100%;
  animation: anime-sk-shim 1.4s ease-in-out infinite;
  border-radius: 8px;
}
.sk-img {
  height: 200px;
  margin-bottom: 12px;
}
.sk-line {
  height: 15px;
  margin: 10px 0;
}
@keyframes anime-sk-shim {
  0% { background-position: 200% 0; }
  100% { background-position: -200% 0; }
}

/* Detail Layout */
.anime-detail-layout {
  display: flex;
  gap: 28px;
}

.anime-left-column {
  flex: 1;
  min-width: 0;
}

.anime-sidebar {
  width: 280px;
  flex-shrink: 0;
}

/* Section Tabs */
.detail-section-tabs {
  display: flex;
  gap: 4px;
  margin-bottom: 20px;
  border-bottom: 2px solid var(--al-border);
  padding-bottom: 0;
}

.detail-section-tab {
  background: none;
  border: none;
  padding: 8px 20px;
  font-size: 0.95rem;
  font-weight: 600;
  color: var(--al-text-muted);
  cursor: pointer;
  border-bottom: 2px solid transparent;
  margin-bottom: -2px;
  border-radius: 4px 4px 0 0;
  transition: color 0.2s, border-color 0.2s;
}

.detail-section-tab:hover {
  color: var(--al-accent);
}

.detail-section-tab.active {
  color: var(--al-accent);
  border-bottom-color: var(--al-accent);
  background: none;
}

.detail-comments-section {
  background: var(--al-bg);
  border-radius: 16px;
  border: 1px solid var(--al-border);
  padding: 16px 20px;
}

.bangumi-bind-hint-card {
  background: var(--al-bg-watch);
  border: 1px solid var(--al-border-warm-2);
  border-radius: 18px;
  padding: 18px 20px;
  margin: 0;
  color: var(--al-text-secondary);
  font-size: 0.92rem;
  line-height: 1.6;
}

.bangumi-bind-hint-card a {
  color: var(--al-accent);
  text-decoration: none;
}

.bangumi-bind-hint-card a:hover {
  text-decoration: underline;
}

.comments-source-hint {
  margin: 0 0 12px;
  font-size: 0.88rem;
  color: var(--al-text-muted);
}

.comments-source-hint a {
  color: var(--al-accent);
  text-decoration: none;
}

.comments-source-hint a:hover {
  text-decoration: underline;
}

/* ===== bgmMode：弹弹未收录该条目的引导 ===== */
.bgm-miss {
  text-align: center;
  padding: 56px 24px;
  color: var(--al-text-secondary);
}

.bgm-miss-icon {
  font-size: 3.6rem;
  opacity: 0.35;
  color: var(--al-accent);
}

.bgm-miss-title {
  margin: 16px 0 10px;
  font-size: 1.2rem;
  font-weight: 700;
  color: var(--al-text-main, var(--al-text-secondary));
}

.bgm-miss-hint {
  margin: 4px auto 0;
  max-width: 480px;
  font-size: 0.92rem;
  line-height: 1.8;
}

.bgm-miss-actions {
  margin-top: 24px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
  flex-wrap: wrap;
}

.bgm-miss-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  border: 1px solid transparent;
  border-radius: 999px;
  padding: 9px 22px;
  font-size: 0.9rem;
  font-weight: 600;
  font-family: inherit;
  cursor: pointer;
  text-decoration: none;
  transition: filter 0.2s, color 0.2s, border-color 0.2s;
}

.bgm-miss-btn.primary {
  background: var(--al-accent);
  color: var(--al-text-on-accent, #fff);
}

.bgm-miss-btn.primary:hover {
  filter: brightness(1.08);
}

.bgm-miss-btn.ghost {
  background: transparent;
  border-color: var(--al-border);
  color: var(--al-text-secondary);
}

.bgm-miss-btn.ghost:hover {
  color: var(--al-accent);
  border-color: var(--al-accent);
}

/* ===== bgmMode：未命中时的手动搜索绑定 ===== */
.bgm-bind-panel {
  margin: 22px auto 0;
  max-width: 560px;
  text-align: left;
  background: var(--al-bg-soft, var(--al-bg));
  border: 1px dashed var(--al-border, var(--al-border-neutral));
  border-radius: 14px;
  padding: 16px 18px;
}

.bgm-bind-tip {
  margin: 0 0 10px;
  font-size: 0.88rem;
  color: var(--al-text-secondary);
}

.bgm-bind-search {
  display: flex;
  gap: 10px;
}

.bgm-bind-search input {
  flex: 1;
  min-width: 0;
  border: 1.5px solid var(--al-border-input);
  border-radius: 999px;
  padding: 9px 16px;
  font-size: 0.9rem;
  outline: none;
  font-family: inherit;
  color: var(--anime-text-main, var(--al-text-secondary));
  background: var(--al-bg);
}

.bgm-bind-search input:focus {
  border-color: var(--al-accent);
}

.bgm-bind-search .bgm-miss-btn {
  flex-shrink: 0;
}

.bgm-bind-results {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 12px;
  max-height: 260px;
  overflow-y: auto;
}

.bgm-bind-item {
  display: flex;
  align-items: center;
  gap: 10px;
  border: 1px solid var(--al-border-panel, var(--al-border-neutral));
  border-radius: 10px;
  padding: 6px 10px;
  background: var(--al-bg);
  cursor: pointer;
  font-family: inherit;
  text-align: left;
  transition: border-color 0.2s;
}

.bgm-bind-item:hover {
  border-color: var(--al-accent);
}

.bgm-bind-item img {
  width: 36px;
  height: 50px;
  object-fit: cover;
  border-radius: 6px;
  background: var(--al-border-neutral);
  flex-shrink: 0;
}

.bgm-bind-item-main {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.bgm-bind-title {
  font-size: 0.88rem;
  font-weight: 600;
  color: var(--al-text-main, var(--al-text-secondary));
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.bgm-bind-id {
  font-size: 0.75rem;
  color: var(--al-text-secondary);
}

.bgm-bind-empty {
  margin: 12px 0 0;
  font-size: 0.82rem;
  color: var(--al-text-secondary);
}

/* Responsive */
@media (max-width: 799px) {
  .page {
    padding: 20px;
  }

  .anime-detail-layout {
    display: flex;
    flex-direction: column;
    gap: 20px;
    align-items: center;
  }

  .anime-left-column {
    width: 100%;
  }

  .anime-sidebar {
    width: 100%;
  }
}
</style>
