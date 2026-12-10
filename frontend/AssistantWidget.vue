<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { api, currentUser, sessionToken } from './core.js';
import {
  assistantAvailable, canUseAssistant, clampMessage, currentPageKey, CARD_TYPE_LABELS,
  errorMessage, historyForRequest, normalizeCards, normalizeLinks, normalizeWarnings, pageHref,
  renderRich,
} from './assistant.js';

const quickQuestions = [
  '怎么发布悬赏？',
  '退款怎么申请？',
  '小法庭怎么参与？',
  '怎么申请开店铺？',
  '达人榜怎么上？',
  '信用分怎么算？',
];

const status = ref(null);
const ready = ref(false);
const open = ref(false);
const sending = ref(false);
const draft = ref('');
const messages = ref([]);
const logRef = ref(null);
const inputRef = ref(null);
const launcherRef = ref(null);

/** 消息流还有更多内容且没滚到底时，底部做渐隐遮罩提示「下面还有」 */
const logFading = ref(false);

function updateLogFade() {
  const node = logRef.value;
  if (!node) {
    logFading.value = false;
    return;
  }
  const hasOverflow = node.scrollHeight > node.clientHeight + 4;
  const atBottom = node.scrollTop + node.clientHeight >= node.scrollHeight - 12;
  logFading.value = hasOverflow && !atBottom;
}

function onLogScroll() {
  updateLogFade();
}

const copied = ref(-1);
let copiedTimer;

async function copyAnswer(message, index) {
  try {
    await navigator.clipboard.writeText(String(message.content ?? ''));
    copied.value = index;
    clearTimeout(copiedTimer);
    copiedTimer = setTimeout(() => { copied.value = -1; }, 1600);
  } catch { /* 剪贴板不可用时静默：这是锦上添花的操作 */ }
}

const visible = computed(() => ready.value && assistantAvailable(status.value));
const quota = computed(() => {
  const value = status.value;
  if (!value) return '';
  return '今日剩余 ' + Math.max(0, Number(value.remainingToday) || 0) + '/' + (Number(value.dailyLimit) || 0);
});
const quotaLow = computed(() => {
  const value = status.value;
  if (!value) return false;
  const limit = Number(value.dailyLimit) || 0;
  return limit > 0 && (Number(value.remainingToday) || 0) / limit <= 0.2;
});

let alive = true;

async function loadStatus() {
  if (!canUseAssistant(currentUser(), currentPageKey(location.hash))) {
    ready.value = true;
    status.value = null;
    return;
  }
  try {
    const data = await api('/api/assistant/status');
    if (!alive) return;
    // 请求失败或字段缺失都按不可用处理：宁可没有入口，也不要一个点开就报错的悬浮球
    status.value = data && typeof data === 'object' ? data : null;
  } catch {
    if (alive) status.value = null;
  } finally {
    if (alive) ready.value = true;
  }
}

function showPanel() {
  open.value = true;
  void nextTick(() => {
    inputRef.value?.focus();
    scrollToEnd();
  });
}

function closePanel() {
  if (!open.value) return;
  open.value = false;
  void nextTick(() => launcherRef.value?.focus());
}

function scrollToEnd() {
  const node = logRef.value;
  if (node) node.scrollTop = node.scrollHeight;
  updateLogFade();
}

async function send() {
  const text = clampMessage(draft.value);
  if (!text || sending.value) return;
  const historyPayload = historyForRequest(messages.value);
  messages.value.push({ role: 'user', content: text, cards: [], warnings: [], links: [] });
  draft.value = '';
  sending.value = true;
  scrollToEnd();
  try {
    const data = await api('/api/assistant/chat', {
      method: 'POST',
      body: { message: text, history: historyPayload, page: currentPageKey(location.hash) },
    });
    if (!alive) return;
    messages.value.push({
      role: 'assistant',
      content: String(data?.answer ?? '').trim() || '我没拿到有效回答，请再问一次。',
      cards: normalizeCards(data?.cards),
      warnings: normalizeWarnings(data?.warnings),
      links: normalizeLinks(data?.links),
    });
    if (status.value && data) {
      status.value = {
        ...status.value,
        dailyLimit: Number(data.dailyLimit) || status.value.dailyLimit,
        remainingToday: Number.isFinite(Number(data.remainingToday))
          ? Number(data.remainingToday) : status.value.remainingToday,
      };
    }
  } catch (error) {
    if (!alive) return;
    messages.value.push({
      role: 'assistant',
      content: errorMessage(error),
      cards: [],
      warnings: [],
      links: [],
      failed: true,
    });
    if (Number(error?.code) === 40100) status.value = null;
  } finally {
    if (alive) {
      sending.value = false;
      void nextTick(scrollToEnd);
    }
  }
}

function ask(question) {
  draft.value = question;
  void send();
}

function onKeydown(event) {
  if (event.key !== 'Enter' || event.shiftKey || event.isComposing) return;
  event.preventDefault();
  void send();
}

function onPanelKeydown(event) {
  if (event.key === 'Escape') {
    event.stopPropagation();
    closePanel();
  }
}

watch(sessionToken, (token) => {
  if (token) return;
  // 退出登录：会话只在内存里，清空并把入口收起来
  messages.value = [];
  draft.value = '';
  open.value = false;
  status.value = null;
  ready.value = false;
  void loadStatus();
});

function onAssistantOpenEvent() {
  // 供页面内入口（如首页「联系客服」）通过 window 事件唤起面板；已打开时重复触发幂等
  showPanel();
}

onMounted(() => {
  void loadStatus();
  window.addEventListener('assistant:open', onAssistantOpenEvent);
});

onBeforeUnmount(() => {
  alive = false;
  clearTimeout(copiedTimer);
  window.removeEventListener('assistant:open', onAssistantOpenEvent);
});
</script>

<template>
  <div v-if="visible" class="assistant-root">
    <button v-if="!open" ref="launcherRef" class="assistant-launcher" type="button" aria-label="打开智能小助手"
      aria-haspopup="dialog" @click="showPanel">
      <svg aria-hidden="true" width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor"
        stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
        <path d="M20.8 11.3c0 4.3-3.9 7.8-8.8 7.8a10 10 0 0 1-3.6-.7L4 20l1.3-3.7a7.2 7.2 0 0 1-2.1-5c0-4.3 3.9-7.8 8.8-7.8s8.8 3.5 8.8 7.8Z" />
        <path d="M8.4 11h.01M12 11h.01M15.6 11h.01" />
      </svg>
      问小助手
    </button>

    <section v-else class="assistant-panel" role="dialog" aria-modal="false" aria-label="智能小助手"
      @keydown="onPanelKeydown">
      <header class="assistant-head">
        <span class="assistant-avatar" aria-hidden="true">
          <svg width="19" height="19" viewBox="0 0 24 24" fill="none" stroke="currentColor"
            stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M20.8 11.3c0 4.3-3.9 7.8-8.8 7.8a10 10 0 0 1-3.6-.7L4 20l1.3-3.7a7.2 7.2 0 0 1-2.1-5c0-4.3 3.9-7.8 8.8-7.8s8.8 3.5 8.8 7.8Z" />
          </svg>
        </span>
        <div class="assistant-head-text">
          <h2>小助手</h2>
          <small>平台答疑 · 不代操作</small>
        </div>
        <button class="assistant-close" type="button" aria-label="关闭小助手" @click="closePanel">
          <svg aria-hidden="true" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor"
            stroke-width="1.8" stroke-linecap="round"><path d="m6 6 12 12M6 18 18 6" /></svg>
        </button>
      </header>

      <div ref="logRef" :class="['assistant-log', { 'is-fading': logFading }]" role="log" aria-live="polite"
        aria-relevant="additions text" @scroll="onLogScroll">
        <p v-if="messages.length === 0" class="assistant-intro">
          问我平台怎么用、规则是什么，也可以问「我的余额」「我的退款进度」「我能不能开店」。
          数据只查你自己的，也不会替你操作。
        </p>

        <div v-for="(message, index) in messages" :key="index"
          :class="['assistant-msg', message.role, { failed: message.failed }]">
          <span v-if="message.role !== 'user'"
            :class="['assistant-msg-avatar', { 'is-ghost': index > 0 && messages[index - 1].role === 'assistant' }]"
            aria-hidden="true">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor"
              stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round">
              <path d="M20.8 11.3c0 4.3-3.9 7.8-8.8 7.8a10 10 0 0 1-3.6-.7L4 20l1.3-3.7a7.2 7.2 0 0 1-2.1-5c0-4.3 3.9-7.8 8.8-7.8s8.8 3.5 8.8 7.8Z" />
            </svg>
          </span>
          <div class="assistant-body">
            <p v-if="message.role === 'user'" class="assistant-text">{{ message.content }}</p>
            <div v-else class="assistant-text">
              <template v-for="(block, bi) in renderRich(message.content)" :key="bi">
                <p v-if="block.type === 'p'" class="rich-p">{{ block.text }}</p>
                <p v-else-if="block.type === 'h'" class="rich-h">{{ block.text }}</p>
                <ol v-else-if="block.type === 'ol'" class="rich-list">
                  <li v-for="(item, li) in block.items" :key="li">{{ item }}</li>
                </ol>
                <ul v-else class="rich-list">
                  <li v-for="(item, li) in block.items" :key="li">{{ item }}</li>
                </ul>
              </template>
            </div>

            <ul v-if="message.warnings.length" class="assistant-warnings">
              <li v-for="(warning, wi) in message.warnings" :key="wi">{{ warning }}</li>
            </ul>

            <article v-for="(card, ci) in message.cards" :key="ci" :class="['assistant-card', 'tone-' + card.tone]">
              <h3>
                {{ card.title }}<span class="assistant-sr">（{{ CARD_TYPE_LABELS[card.type] || '数据' }}卡片）</span>
              </h3>
              <dl>
                <template v-for="(item, ii) in card.items" :key="ii">
                  <dt>{{ item.label }}</dt>
                  <dd :class="{ 'is-emphasis': item.emphasis }">
                    {{ item.value }}
                    <small v-if="item.hint">{{ item.hint }}</small>
                  </dd>
                </template>
              </dl>
              <div v-if="card.actions.length" class="assistant-card-actions">
                <a v-for="(action, ai) in card.actions" :key="ai" :href="action.href" @click="closePanel">{{ action.label }}</a>
              </div>
            </article>

            <div v-if="message.links.length" class="assistant-links">
              <a v-for="(link, li) in message.links" :key="li" :href="pageHref(link.page, link.args)"
                @click="closePanel">{{ link.label }}</a>
            </div>
            <button v-if="message.role === 'assistant' && !message.failed" class="assistant-copy" type="button"
              @click="copyAnswer(message, index)">{{ copied === index ? '已复制' : '复制' }}</button>
          </div>
        </div>

        <div v-if="sending" class="assistant-msg">
          <span class="assistant-msg-avatar is-ghost" aria-hidden="true">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor"
              stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round">
              <path d="M20.8 11.3c0 4.3-3.9 7.8-8.8 7.8a10 10 0 0 1-3.6-.7L4 20l1.3-3.7a7.2 7.2 0 0 1-2.1-5c0-4.3 3.9-7.8 8.8-7.8s8.8 3.5 8.8 7.8Z" />
            </svg>
          </span>
          <div class="assistant-typing" role="status" aria-label="正在回答">
            <i></i><i></i><i></i>
          </div>
        </div>
      </div>

      <div class="assistant-dock">
        <div class="assistant-quick" role="group" aria-label="快捷问题">
          <button v-for="question in quickQuestions" :key="question" type="button" :disabled="sending"
            @click="ask(question)">{{ question }}</button>
        </div>

        <form class="assistant-form" @submit.prevent="send">
          <textarea ref="inputRef" v-model="draft" rows="1" maxlength="1000" aria-label="输入你的问题"
            placeholder="输入你的问题" @keydown="onKeydown"></textarea>
          <button class="assistant-send" type="submit" :disabled="sending || !draft.trim()" aria-label="发送">
            <svg aria-hidden="true" width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor"
              stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round">
              <path d="M12 19V6" /><path d="m6 11 6-6 6 6" />
            </svg>
          </button>
        </form>
        <p class="assistant-foot">
          <template v-if="quotaLow"><span class="assistant-quota is-low">{{ quota }}</span> · </template>回答由 AI 生成，仅供参考
        </p>
      </div>
    </section>
  </div>
</template>
