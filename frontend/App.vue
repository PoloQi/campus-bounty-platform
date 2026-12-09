<script setup>
import { computed, createStaticVNode, nextTick, onBeforeUnmount, onMounted, reactive, ref, shallowRef, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElButton } from 'element-plus';
import { api, connectNotifySocket, currentUser, sessionToken, storeSession, esc, icon, imageUrl, errorText, routeHref, toast } from './core.js';
import { loginHref, readPage, redirectFor } from './page-route.js';
import { installSelectControls } from './select-control.js';
import { renderHome } from './home.js';
import AuthView from './AuthView.vue';
import LegalView from './LegalView.vue';
import SearchView from './SearchView.vue';
import AssistantWidget from './AssistantWidget.vue';

const navItems = [['home','首页'],['bounties','交易广场'],['takers','达人榜'],['community','社区'],['jury','评审小法庭'],['personal','我的']];
const accountRoutes = new Set(['personal','profile','wallet','reviews']);
const marketRoutes = new Set(['bounties','services','trade','order','orders','publish-bounty','publish-service','provider','store']);
const providerRoutes = new Set(['provider','store']);
const disputeRoutes = new Set(['case','disputes','jury']);
const creditRoutes = new Set(['credit']);
const takerRoutes = new Set(['takers','invites']);
const subscriptionRoutes = new Set(['subscriptions']);
const communicationRoutes = new Set(['community','post','publish-post','edit-post','messages','notifications']);
const titles = {home:'首页',bounties:'交易广场',takers:'悬赏达人榜',invites:'收到的邀请',services:'技能服务',community:'社区',trade:'交易详情',order:'订单详情',orders:'我的交易',case:'争议案件',disputes:'我的争议',jury:'评审小法庭',credit:'同学信用',personal:'我的主页',profile:'个人资料',wallet:'我的钱包',reviews:'同学评价',search:'全站搜索',messages:'私信',notifications:'通知',subscriptions:'新单订阅',admin:'管理端',login:'登录',register:'注册', terms:'用户服务协议', privacy:'隐私政策', 'publish-bounty':'发布悬赏','publish-service':'挂牌服务','publish-post':'发帖','edit-post':'编辑帖子',post:'帖子详情',provider:'服务者中心',store:'服务者店铺'};

const router = useRouter();
const route = useRoute();
const view = shallowRef(null);
const context = shallowRef(null);
const main = ref(null);
const userMenu = ref(null);
const headerUser = computed(currentUser);
const unread = ref(0);
const admin = computed(() => view.value?.route === 'admin');
const guestHome = computed(() => !headerUser.value && view.value?.route === 'home');
const accountBarRoutes = new Set(['personal','profile','wallet','reviews','orders','messages','notifications','disputes']);
const accountPage = computed(() => accountBarRoutes.has(view.value?.route));
const accountTabs = [['personal','概览'],['orders','交易'],['disputes','争议'],['wallet','钱包'],['reviews','评价'],['messages','私信'],['profile','资料']];
const displayName = computed(() => headerUser.value?.nickname || headerUser.value?.username || headerUser.value?.displayName || '用户');
/**
 * 智能助手入口：只给登录的学生看，登录/注册页与管理员端不出。
 *
 * <p>组件挂在 `<main>` 之外，因为它必须在 hash 换页时活下来——
 * 放进 `<main>` 会随着每次整页重建被销毁，聊到一半的对话就没了。
 */
const assistantVisible = computed(() => headerUser.value?.role === 'STUDENT'
  && !['login', 'register', 'admin'].includes(view.value?.route));
const avatarSrc = computed(() => {
  const user = headerUser.value;
  if (!user) return '';
  return imageUrl(Object.hasOwn(user, 'avatar') ? user.avatar : user.avatarUrl);
});
const nativeView = computed(() => ({ search: SearchView, login: AuthView, register: AuthView, terms: LegalView, privacy: LegalView })[view.value?.route]);
const listeners = new AbortController();

let activeController;
let lastNotificationRequest = 0;
let notificationVersion = 0;
let pageId = 0;
let notificationTimer;
/**
 * 当前页面的「页内导航」处理器。
 *
 * <p>只有明确登记过的页面（目前只有私信）在同路由换参数时才走软路径：
 * 不重建 `<main>`、不重跑 render、不把页面滚回顶部。
 * 其他页面一律维持「换页即重建」，行为与 S7 之前完全一致。
 */
let softNavigator = null;

function Glyph({ name, size }) {
  return createStaticVNode(icon(name, size), 1);
}
Glyph.props = ['name', 'size'];

function sectionFor(name) {
  if (navItems.some(([key]) => key === name)) return name;
  if (['post','publish-post','edit-post'].includes(name)) return 'community';
  // 技能服务不再是独立板块：它与悬赏是同一条交易链路的两面，
  // 导航上合并成「交易广场」，旧 hash 仍然可用，高亮落在交易广场上
  if (['services','publish-service','provider','store','trade'].includes(name)) return 'bounties';
  if (name === 'publish-bounty') return 'bounties';
  if (name === 'invites') return 'takers';
  if (name === 'subscriptions') return 'bounties';
  if (name === 'case' || name === 'disputes') return 'personal';
  if (['profile','wallet','reviews','orders','messages','notifications','credit'].includes(name)) return 'personal';
  return '';
}

function go(name, ...args) {
  const hash = routeHref(name, ...args);
  if (location.hash === hash || (!location.hash && hash === '#/')) void render();
  else void router.push(location.pathname + location.search + hash);
}

let stopNotifySocket = null;

/**
 * 实时通道只负责让红点立刻亮起来，未读数的权威来源仍是 /api/notify。
 * 收到推送后把轮询节流清零，紧接着的那次拉取会把列表真正对齐——
 * 这样即使推送帧丢失或重复，显示也不会长期偏离真实值。
 */
function startNotifySocket() {
  stopNotifySocket?.();
  stopNotifySocket = connectNotifySocket({
    onNotify: (frame) => {
      lastNotificationRequest = 0;
      void refreshNotifications();
      window.dispatchEvent(new CustomEvent('notification', {detail: frame}));
    },
  });
}

function updateUnreadCount(list) {
  unread.value = Array.isArray(list) ? list.filter(item => !item.read).length : 0;
}

async function refreshNotifications() {
  const token = sessionToken();
  if (!token || currentUser()?.role === 'ADMIN' || Date.now() - lastNotificationRequest < 30000) return;
  const version = ++notificationVersion;
  lastNotificationRequest = Date.now();
  try {
    const list = await api('/api/notify');
    if (version === notificationVersion && token === sessionToken()) {
      updateUnreadCount(list);
      if (Array.isArray(list)) window.dispatchEvent(new CustomEvent('notifications-refresh', {detail:list}));
    }
  } catch { /* The notification page displays its own request status. */ }
}

function setSession(token, user) {
  unread.value = 0;
  lastNotificationRequest = 0;
  notificationVersion++;
  storeSession(token, user);
  // 必须重建连接：旧 socket 是以身份 A 建立的，换号后继续收 A 的推送会串号
  startNotifySocket();
}

function signOut() {
  setSession('', null);
  if (admin.value) location.replace('/#/');
  else go('home');
}

async function render({ focus = true } = {}) {
  activeController?.abort();
  // 每次整页重建前清空：旧页面的处理器不能接管新页面的导航
  softNavigator = null;
  const controller = new AbortController();
  activeController = controller;
  const { signal } = controller;
  const destination = readPage(route);
  const { route: name, args, query, hash } = destination;
  const user = currentUser();
  const token = sessionToken();
  const redirect = redirectFor(destination, user);
  if (redirect) {
    void router.replace(redirect);
    return;
  }

  const page = reactive({
    id: ++pageId, route: name, hash, section: sectionFor(name), busy: true,
    html: '<p class="empty" role="status">加载中…</p>',
  });
  const ctx = {
    route: name, args, query, user, signal, go,
    ready() { if (!signal.aborted) page.busy = false; },
    async show(html) {
      if (signal.aborted) return false;
      page.html = html;
      page.busy = false;
      await nextTick();
      return !signal.aborted;
    },
    refresh: () => render({focus:false}),
    setSession, signOut,
    syncNotifications(list) {
      if (signal.aborted || !token || token !== sessionToken()) return;
      // The notification page has fresh data, so ignore any poll still in flight.
      notificationVersion++;
      lastNotificationRequest = Date.now();
      updateUnreadCount(list);
    },
    setSection(section) { if (!signal.aborted) page.section = section; },
    /** 登记页内处理器；页面被 abort 时自动注销，避免旧页面继续响应导航 */
    setSoftNavigator(handler) {
      if (signal.aborted) return;
      softNavigator = handler;
      signal.addEventListener('abort', () => {
        if (softNavigator === handler) softNavigator = null;
      }, {once: true});
    },
    updateUser(profile) {
      if (signal.aborted || !token || token !== sessionToken()) return;
      storeSession(token, {...currentUser(), ...profile});
    },
  };

  document.title = (titles[name] || '页面') + ' · 校园悬赏';
  if (userMenu.value?.open) userMenu.value.open = false;
  context.value = ctx;
  view.value = page;
  await nextTick();
  if (signal.aborted) return;
  ctx.main = main.value;
  if (focus) ctx.main.focus({preventScroll:true});
  if (user && name !== 'notifications') void refreshNotifications();
  if (nativeView.value) return;

  try {
    if (name === 'home') await renderHome(ctx);
    else if (name === 'admin') await (await import('./admin.js')).renderAdmin(ctx);
    else if (accountRoutes.has(name)) await (await import('./student.js')).renderStudent(ctx);
    else if (providerRoutes.has(name)) await (await import('./provider.js')).renderProvider(ctx);
    else if (marketRoutes.has(name)) await (await import('./marketplace.js')).renderMarketplace(ctx);
    else if (disputeRoutes.has(name)) await (await import('./dispute.js')).renderDispute(ctx);
    else if (creditRoutes.has(name)) await (await import('./credit.js')).renderCredit(ctx);
    else if (takerRoutes.has(name)) await (await import('./takers.js')).renderTakers(ctx);
    else if (subscriptionRoutes.has(name)) await (await import('./subscriptions.js')).renderSubscriptions(ctx);
    else if (communicationRoutes.has(name)) await (await import('./communication.js')).renderCommunication(ctx);
    else await ctx.show('<div class="empty"><h1>找不到这个页面</h1><a class="button" href="#/">回到首页</a></div>');
  } catch (error) {
    if (signal.aborted || error.name === 'AbortError') return;
    if (!error.status) console.error(error);
    if (await ctx.show(`<div class="empty"><h1>暂时无法打开页面</h1><p>${esc(errorText(error))}</p><button class="button secondary" type="button" data-retry>重试</button></div>`)) {
      ctx.main.querySelector('[data-retry]')?.addEventListener('click', ctx.refresh);
    }
  }
}

watch(() => route.fullPath, async () => {
  const destination = readPage(route);
  // 同路由、仅参数变化 + 该页登记了处理器 → 就地切换，不重建 <main>
  if (softNavigator && view.value && destination.route === view.value.route
      && !redirectFor(destination, currentUser())) {
    try {
      if (await softNavigator(destination)) {
        // 只同步「当前在哪一页」这类元信息，不触发任何重新渲染
        view.value.hash = destination.hash;
        view.value.args = destination.args;
        if (context.value) {
          context.value.hash = destination.hash;
          context.value.args = destination.args;
        }
        return;
      }
    } catch (error) {
      console.error(error);
    }
  }
  window.scrollTo(0, 0);
  void render();
});

watch(sessionToken, (token, _, onCleanup) => {
  const user = currentUser();
  if (!token || user?.role === 'ADMIN') return;
  const request = new AbortController();
  onCleanup(() => request.abort());
  api('/api/users/me', {signal: request.signal}).then(profile => {
    // A profile save replaces the session user while this request can still be in flight.
    if (!profile || request.signal.aborted || token !== sessionToken() || user !== currentUser()) return;
    storeSession(token, {...user, ...profile});
  }).catch(() => { /* The profile page handles errors when it loads. */ });
}, {immediate:true});

onMounted(() => {
  const { signal } = listeners;
  // 先接管下拉框，再渲染第一页：页面里所有 select 都由它统一换成自定义弹层
  installSelectControls();
  document.querySelector('.skip').addEventListener('click', event => {
    event.preventDefault();
    main.value?.focus();
  }, {signal});
  window.addEventListener('session-expired', () => {
    unread.value = 0;
    void render({focus: !['home','login','register'].includes(readPage(route).route)});
    toast('登录已失效，请重新登录。');
  }, {signal});
  window.addEventListener('focus', refreshNotifications, {signal});
  notificationTimer = window.setInterval(() => {
    if (!document.hidden) refreshNotifications();
  }, 45000);
  startNotifySocket();
  document.addEventListener('click', event => {
    const menu = userMenu.value;
    if (menu?.open && (!menu.contains(event.target) || event.target.closest('a'))) menu.open = false;
  }, {signal});
  document.addEventListener('keydown', event => {
    const menu = userMenu.value;
    if (event.key === 'Escape' && menu?.open && menu.contains(document.activeElement)) {
      menu.open = false;
      menu.querySelector('summary').focus();
    }
  }, {signal});

  void render({focus:false});
});

onBeforeUnmount(() => {
  stopNotifySocket?.();
  activeController?.abort();
  listeners.abort();
  window.clearInterval(notificationTimer);
});
</script>

<template>
  <template v-if="view">
    <header class="site-header" :class="{'is-guest-home': guestHome, 'is-auth': view.route === 'login' || view.route === 'register'}">
      <div class="frame top-inner">
        <a class="brand" :href="admin ? '/admin' : '#/'"><span class="brand-mark"><Glyph name="ticket" :size="24" /></span>校园悬赏<small v-if="admin">管理端</small></a>
        <nav v-if="!admin" class="main-nav" aria-label="主导航">
          <a v-for="[key, label] in navItems" :key="key"
            :data-nav="key" :href="routeHref(key)" :aria-current="view.section === key ? 'page' : null">{{ label }}</a>
        </nav>
        <div v-if="guestHome" class="header-actions guest-actions">
          <a class="account-login" :href="loginHref(view.hash)">登录</a>
          <a class="button" href="#/register">注册</a>
        </div>
        <div v-else class="header-actions">
          <a v-if="!admin" class="icon-button" href="#/search" aria-label="全站搜索" :aria-current="view.route === 'search' ? 'page' : null"><Glyph name="search" :size="21" /></a>
          <a v-if="!admin" class="icon-button" href="#/messages" aria-label="私信" :aria-current="view.route === 'messages' ? 'page' : null"><Glyph name="chat" :size="21" /></a>
          <a v-if="!admin" class="icon-button" data-notification-link href="#/notifications"
            :aria-label="unread ? `通知，${unread} 条未读` : '通知'" :aria-current="view.route === 'notifications' ? 'page' : null"><Glyph name="bell" :size="21" /><span class="unread-indicator" aria-hidden="true" :hidden="unread === 0">{{ unread > 9 ? '9+' : unread }}</span></a>
          <div class="account-slot">
            <a v-if="!headerUser" class="account-login" :href="loginHref(view.hash)">登录</a>
            <template v-else-if="admin">
              <span class="avatar" aria-hidden="true"><img v-if="avatarSrc" alt="" :src="avatarSrc"><template v-else>{{ Array.from(displayName)[0] }}</template></span>
              <ElButton class="button secondary" data-signout native-type="button" @click="signOut">退出登录</ElButton>
            </template>
            <details v-else ref="userMenu" class="user-menu">
              <summary aria-label="打开用户菜单"><span class="avatar" aria-hidden="true"><img v-if="avatarSrc" alt="" :src="avatarSrc"><template v-else>{{ Array.from(displayName)[0] }}</template></span><span class="user-name">{{ displayName }}</span><Glyph name="chevron" :size="15" /></summary>
              <div class="user-dropdown">
                <div class="menu-identity"><strong>{{ displayName }}</strong><small>学生账户</small></div>
                <a href="#/personal"><Glyph name="home" :size="17" />个人中心</a>
                <a href="#/profile"><Glyph name="users" :size="17" />个人资料</a>
                <a href="#/wallet"><Glyph name="wallet" :size="17" />我的钱包</a>
                <a href="#/orders/buyer"><Glyph name="ticket" :size="17" />我的交易</a>
                <a href="#/disputes"><Glyph name="note" :size="17" />我的争议</a>
                <a href="#/provider"><Glyph name="spark" :size="17" />服务者中心</a>
                <a href="#/subscriptions"><Glyph name="bell" :size="17" />新单订阅</a>
                <a href="#/jury/mine"><Glyph name="users" :size="17" />我的评审</a>
                <a href="#/messages"><Glyph name="chat" :size="17" />私信</a>
                <button type="button" data-signout @click="signOut"><Glyph name="arrow" :size="17" />退出登录</button>
              </div>
            </details>
          </div>
        </div>
      </div>
    </header>

    <nav v-if="!admin && accountPage" class="account-bar" aria-label="我的账户">
      <div class="frame account-bar-inner">
        <a v-for="[key, label] in accountTabs" :key="key" :href="routeHref(key)"
          :aria-current="view.route === key || (key === 'orders' && view.route === 'orders') ? 'page' : null">{{ label }}</a>
      </div>
    </nav>

    <main v-if="nativeView" :key="view.id" ref="main" class="frame page" id="main" tabindex="-1" :aria-busy="view.busy">
      <component :is="nativeView" :context="context" />
    </main>
    <!-- Presenters retain the existing page markup and bind their controls after Vue renders it. -->
    <main v-else :key="-view.id" ref="main" class="frame page" id="main" tabindex="-1" :aria-busy="view.busy" v-html="view.html"></main>

    <!-- 必须放在 <main> 之外：换页会重建 <main>，放进去等于每翻一页就清空一次对话 -->
    <AssistantWidget v-if="assistantVisible" />
  </template>
</template>
