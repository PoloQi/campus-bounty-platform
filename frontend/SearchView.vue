<script setup>
import {createStaticVNode, nextTick, onMounted, ref, shallowRef} from 'vue';
import {api, errorText, icon, money, routeHref} from './core.js';
import {billingModeLabel} from './service-billing.js';

const {context} = defineProps({context: {type: Object, required: true}});
const keyword = (context.query.get('q') ?? '').trim().slice(0, 80);
const sort = context.query.get('sort') === 'time' ? 'time' : 'relevance';
const cursorPosts = context.query.get('pc') ?? '';
const cursorTradePosts = context.query.get('tc') ?? '';
const draft = ref(keyword);
const input = ref(null);
const result = shallowRef(null);
const failure = shallowRef(null);
const emptyKeyword = ref(!keyword);

function SearchIcon({name, size}) {
  return createStaticVNode(icon(name, size), 1);
}
SearchIcon.props = ['name', 'size'];

/** 两组各自翻页：游标互不影响，少的组到底了不影响另一组 */
function href(overrides = {}) {
  const params = new URLSearchParams({q: keyword});
  if (sort === 'time') params.set('sort', 'time');
  const pc = 'pc' in overrides ? overrides.pc : cursorPosts;
  const tc = 'tc' in overrides ? overrides.tc : cursorTradePosts;
  if (pc) params.set('pc', pc);
  if (tc) params.set('tc', tc);
  return '#/search?' + params.toString();
}

/** 换排序必须丢掉游标：相关度序与时间序的档位含义不同，复用会漏行 */
function sortHref(next) {
  const params = new URLSearchParams({q: keyword});
  if (next === 'time') params.set('sort', 'time');
  return '#/search?' + params.toString();
}

function submitSearch(event) {
  const q = String(new FormData(event.currentTarget).get('q') ?? '').trim();
  if (!q) {
    input.value.focus();
    return;
  }

  const target = '#/search?' + new URLSearchParams({q});
  if (location.hash === target) context.refresh();
  else location.hash = target;
}

function editKeyword() {
  input.value.focus();
  input.value.select();
}

function group(source) {
  return source ?? {items: [], nextCursor: null, hasMore: false};
}

/** 搜索结果里也要标出成交方式：按小时计价的 price 不是总价 */
function tradeKind(item) {
  if (item.type !== 'SERVICE') return '悬赏';
  const mode = item.billingMode;
  return mode === 'DIRECT' || mode === 'HOURLY_SLOT'
    ? `技能服务 · ${billingModeLabel(mode)}`
    : '技能服务';
}

onMounted(async () => {
  context.ready();
  if (!keyword) {
    emptyKeyword.value = true;
    await nextTick();
    if (!context.signal.aborted) input.value?.focus({preventScroll: true});
    return;
  }
  emptyKeyword.value = false;

  try {
    const query = new URLSearchParams({keyword, sort, size: '20'});
    if (cursorPosts) query.set('cursorPosts', cursorPosts);
    if (cursorTradePosts) query.set('cursorTradePosts', cursorTradePosts);
    const data = await api('/api/search?' + query, {signal: context.signal});
    if (context.signal.aborted) return;
    result.value = {
      trade: group(data?.tradePosts),
      posts: group(data?.posts),
      empty: Boolean(data?.empty),
    };
  } catch (error) {
    if (context.signal.aborted || error.name === 'AbortError') return;
    if (!error.status) console.error(error);
    failure.value = error;
  }
});
</script>

<template>
  <div v-if="failure" class="empty">
    <h1>暂时无法打开页面</h1>
    <p>{{ errorText(failure) }}</p>
    <button class="button secondary" type="button" data-retry @click="context.refresh()">重试</button>
  </div>
  <template v-else>
    <header class="page-head"><div><h1>全站搜索</h1><p>查找悬赏、技能服务和社区帖子。</p></div></header>
    <form class="panel toolbar global-search" role="search" @submit.prevent="submitSearch">
      <label class="field" for="search-keyword">关键词<input
        id="search-keyword" ref="input" v-model="draft" name="q" maxlength="80" required
        placeholder="例如：快递、证件照、自习"
      ></label>
      <button class="button" type="submit"><SearchIcon name="search" :size="18" />搜索</button>
    </form>
    <div id="search-results" class="search-groups" aria-live="polite">
      <p v-if="emptyKeyword" class="empty" role="status">输入关键词查看结果。</p>
      <p v-else-if="result === null" class="empty" role="status">搜索中…</p>
      <section v-else-if="result.empty" class="panel empty">
        <h2>请输入关键词</h2>
        <p>空关键词不会返回全部内容——请写下你想找的东西。</p>
      </section>
      <template v-else>
        <div class="toolbar search-sort" role="group" aria-label="排序方式">
          <a class="button quiet" :href="sortHref('relevance')" :aria-current="sort === 'relevance' ? 'page' : null">相关度</a>
          <a class="button quiet" :href="sortHref('time')" :aria-current="sort === 'time' ? 'page' : null">最新发布</a>
        </div>

        <section class="panel">
          <div class="toolbar">
            <h2><SearchIcon name="ticket" :size="19" /> 悬赏与技能服务</h2>
            <span class="badge">{{ result.trade.items.length }} 条</span>
          </div>
          <a v-for="item in result.trade.items" :key="item.id" class="list-row" :href="routeHref('trade', item.id)">
            <span><strong>{{ item.title }}</strong><small class="muted">{{ tradeKind(item) }} · {{ item.category }} · {{ money(item.price) }}{{ item.billingMode === 'HOURLY_SLOT' ? '/小时' : '' }}</small></span><SearchIcon name="right" :size="16" />
          </a>
          <p v-if="!result.trade.items.length" class="empty">没有匹配的悬赏或服务。</p>
          <a v-if="result.trade.hasMore" class="button quiet" :href="href({tc: result.trade.nextCursor})">继续看悬赏与服务<SearchIcon name="right" :size="15" /></a>
          <a class="button quiet" :href="routeHref('bounties')">浏览悬赏大厅<SearchIcon name="right" :size="15" /></a>
        </section>

        <section class="panel">
          <div class="toolbar">
            <h2><SearchIcon name="chat" :size="19" /> 社区动态</h2>
            <span class="badge">{{ result.posts.items.length }} 条</span>
          </div>
          <a v-for="item in result.posts.items" :key="item.id" class="list-row" :href="routeHref('post', item.id)">
            <span><strong>{{ item.content }}</strong></span><SearchIcon name="right" :size="16" />
          </a>
          <p v-if="!result.posts.items.length" class="empty">没有匹配的社区帖子。</p>
          <a v-if="result.posts.hasMore" class="button quiet" :href="href({pc: result.posts.nextCursor})">继续看社区动态<SearchIcon name="right" :size="15" /></a>
        </section>

        <section v-if="!result.trade.items.length && !result.posts.items.length" class="panel empty">
          <h2>未找到「{{ keyword }}」</h2>
          <p>可以缩短关键词，或试试「快递」「自习」这类常用词。</p>
          <button class="button secondary" type="button" @click="editKeyword">修改关键词</button>
        </section>
      </template>
    </div>
  </template>
</template>
