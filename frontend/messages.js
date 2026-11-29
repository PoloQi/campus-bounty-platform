import { api, esc, icon, routeHref, sessionToken, toast, errorText } from './core.js';
import { peerNames, peerLabel, peerAvatar } from './chat-names.js';

/**
 * 一对一私信。
 *
 * <p>S7 之前「切一个人」等于「重建整页」：`App.vue` 的 `watch(route.fullPath)` 会
 * 重新 `render()`，`<main>` 被替换，WebSocket 与已加载的会话列表全部丢弃，
 * 于是每切一次就多一次 `/api/chat/conversations`、多一次握手、多一次「加载中…」。
 *
 * <p>现在这个页面注册了一个**页内软导航**：同路由、仅参数变化的 hash 更新由
 * {@link switchPeer} 就地处理，`<main>` 不换、socket 不重建、输入框里的字不丢。
 * 其他页面不注册 handler，行为完全不变。
 */

const idOf = value => /^[1-9]\d*$/.test(String(value)) && Number.isSafeInteger(Number(value)) ? Number(value) : null;
const ownerId = ctx => idOf(ctx.user?.id ?? ctx.user?.userId);
const path = (name, ...args) => esc(routeHref(name, ...args));

const status = message => '<div class="empty comm-empty" role="status">' + message + '</div>';

function heading(title, text) {
  return '<header class="page-head comm-heading"><div><h1>' + title + '</h1>' +
    (text ? '<p>' + text + '</p>' : '') + '</div></header>';
}

const dateLabel = item => {
  if (!item.createdAt) return '';
  const date = new Date(item.createdAt);
  if (Number.isNaN(date.getTime())) return '';
  const diff = Date.now() - date.getTime();
  const minute = 60000, day = 86400000;
  if (diff < minute) return '刚刚';
  if (diff < 60 * minute) return Math.floor(diff / minute) + ' 分钟前';
  if (diff < day) return Math.floor(diff / (60 * minute)) + ' 小时前';
  if (diff < 7 * day) return Math.floor(diff / day) + ' 天前';
  return date.getFullYear() === new Date().getFullYear()
    ? (date.getMonth() + 1) + '月' + date.getDate() + '日'
    : date.getFullYear() + '年' + (date.getMonth() + 1) + '月' + date.getDate() + '日';
};

const convTime = value => {
  if (!value) return '';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '';
  const now = new Date();
  const pad = number => String(number).padStart(2, '0');
  const sameDay = date.getFullYear() === now.getFullYear()
    && date.getMonth() === now.getMonth() && date.getDate() === now.getDate();
  return sameDay ? pad(date.getHours()) + ':' + pad(date.getMinutes())
    : pad(date.getMonth() + 1) + '-' + pad(date.getDate());
};

function chatPanel(peer) {
  if (!peer) {
    return '<section class="panel comm-chat-empty">' + icon('chat', 28) +
      '<h2>从帖子或交易发起私信</h2><p class="muted">在左侧搜索同学昵称，或从帖子、交易详情发起私信。</p>' +
      '<div class="toolbar">' + '<a class="button" href="' + path('community') + '">去社区</a>' +
      '<a class="button secondary" href="' + path('orders', 'buyer') + '">查看我的交易</a></div></section>';
  }
  return '<section class="panel comm-chat-window"><header class="comm-chat-head"><div class="comm-byline"><span data-peer-avatar>' +
    peerAvatar(peerLabel(peer), null) + '</span>' +
    '<div><h2 data-peer-name>' + esc(peerLabel(peer)) + '</h2><span class="muted" data-chat-status role="status">正在连接…</span></div></div>' +
    '<button type="button" class="button quiet" data-chat-refresh title="更新聊天记录">' + icon('clock', 16) + '刷新记录</button></header>' +
    '<div class="comm-chat-history" data-history role="log" aria-label="聊天记录">' + status('正在加载历史消息…') + '</div>' +
    '<form class="fields comm-chat-send"><label class="field">消息 <textarea name="message" rows="2" maxlength="1000" required placeholder="输入消息"></textarea></label>' +
    '<p class="form-error" role="alert" hidden></p><div class="comm-actions"><button type="submit" class="button" disabled>发送</button>' +
    '<button type="button" class="button secondary" data-reconnect hidden>重新连接</button></div></form></section>';
}

function shell(peer) {
  return heading('一对一私信', '和同学确认交付细节，聊天记录会保留。') +
    '<div class="comm-layout comm-chat"><aside class="panel comm-chat-sidebar">' +
    '<form class="fields comm-peer-search" role="search" data-peer-search>' +
    '<label class="field"><span>搜索同学</span><input type="search" name="keyword" maxlength="30" autocomplete="off" placeholder="输入昵称查找同学" aria-controls="peer-results"></label>' +
    '<div class="comm-peer-results" id="peer-results" data-peer-results aria-live="polite" hidden></div>' +
    '</form>' +
    '<nav aria-label="最近会话"><h2>最近会话</h2><div data-peers></div></nav>' +
    '</aside><div data-chat-host>' + chatPanel(peer) + '</div></div>';
}

/** 从路由参数里取对端：自己不能和自己聊 */
function peerFromArgs(page, self) {
  const requested = idOf(page?.args?.[0]);
  return requested && requested !== self ? requested : null;
}

export async function renderMessages(ctx) {
  const self = ownerId(ctx);
  const state = {peer: peerFromArgs(ctx, self), historySeq: 0};
  const recent = new Map();
  const buckets = new Map();
  /** 验收用埋点：连切 N 人后 conversations 应为 1、sockets 应为 1 */
  const debug = {conversations: 0, sockets: 0, renders: 0, switches: 0};
  window.__chatDebug = debug;

  let conversationsPromise = null;
  let conversationStatus = '正在加载最近会话…';
  let searchTimer;
  let searchController;
  let searchKeyword = '';
  let socket = null;
  let pending = null;
  let httpSending = false;
  let requestSequence = 0;

  if (!await ctx.show(shell(state.peer))) return;
  debug.renders++;

  const host = ctx.main.querySelector('[data-chat-host]');
  const peerLinks = ctx.main.querySelector('[data-peers]');
  const searchForm = ctx.main.querySelector('[data-peer-search]');
  const searchResults = ctx.main.querySelector('[data-peer-results]');
  const live = () => !ctx.signal.aborted;
  const connected = () => socket?.readyState === WebSocket.OPEN;
  const connectionLabel = () => connected() ? '实时连接已建立'
    : socket?.readyState === WebSocket.CONNECTING ? '正在连接…' : '连接已断开';

  // ---------------------------------------------------------------- 数据桶

  function bucketFor(peerId) {
    if (!buckets.has(peerId)) {
      buckets.set(peerId, {items: new Map(), loaded: false, controller: null});
    }
    return buckets.get(peerId);
  }

  function rememberProfile(id, patch) {
    if (!id || id === self) return;
    recent.set(id, {...recent.get(id), ...patch});
  }

  function rememberPeer(id, lastMessageId, patch = {}) {
    if (!id || id === self || !lastMessageId) return false;
    const current = recent.get(id);
    if (current && lastMessageId <= current.lastMessageId) return false;
    recent.set(id, {...current, ...patch, lastMessageId});
    return true;
  }

  // ---------------------------------------------------------------- 渲染

  function renderPeers() {
    if (!peerLinks) return;
    const known = [...recent.keys()].filter(id => recent.get(id).lastMessageId > 0)
      .sort((a, b) => recent.get(b).lastMessageId - recent.get(a).lastMessageId);
    const visible = state.peer && !known.includes(state.peer) ? [state.peer, ...known] : known;
    peerLinks.innerHTML = visible.length ? visible.map(id => {
      const conversation = recent.get(id) || {};
      const label = peerLabel(id);
      const preview = conversation.preview
        ? (conversation.fromId === self ? '我：' : '') + conversation.preview : '还没有消息';
      return '<a class="comm-conv" data-peer-id="' + id + '" href="' + path('messages', id) + '"' +
        (id === state.peer ? ' aria-current="page"' : '') + '>' + peerAvatar(label, conversation.avatar) +
        '<span class="comm-conv-copy"><span class="comm-conv-top"><strong>' + esc(label) + '</strong>' +
        '<time>' + esc(convTime(conversation.at)) + '</time></span>' +
        '<span class="comm-conv-preview">' + esc(preview) + '</span></span></a>';
    }).join('') : '<p class="muted">' + conversationStatus + '</p>';
  }

  function renderPeerHeader() {
    if (!state.peer) return;
    const name = host.querySelector('[data-peer-name]');
    const avatarSlot = host.querySelector('[data-peer-avatar]');
    if (name) name.textContent = peerLabel(state.peer);
    if (avatarSlot) avatarSlot.innerHTML = peerAvatar(peerLabel(state.peer), recent.get(state.peer)?.avatar);
  }

  function showHistory(peerId) {
    if (state.peer !== peerId) return;
    const history = host.querySelector('[data-history]');
    if (!history) return;
    const bucket = bucketFor(peerId);
    const list = [...bucket.items.values()].sort((a, b) => a.id - b.id);
    history.innerHTML = list.length ? list.map(item => {
      const own = idOf(item.fromId) === self;
      return '<article class="comm-message' + (own ? ' comm-message-own' : '') + '"><span class="muted">' +
        (own ? '你' : esc(peerLabel(idOf(item.fromId)))) + ' · ' + dateLabel(item) + '</span><p class="comm-copy">' +
        esc(item.content) + '</p></article>';
    }).join('') : status('这段会话还没有消息。');
    // 只让聊天区滚到底：软切换不该把整页滚回顶部
    history.scrollTop = history.scrollHeight;
  }

  function showSavedMessage(peerId, frame) {
    const messageId = idOf(frame.id);
    if (!messageId) return;
    const bucket = bucketFor(peerId);
    if (bucket.items.has(messageId)) return;
    bucket.items.set(messageId, frame);
    if (state.peer === peerId) showHistory(peerId);
  }

  // ---------------------------------------------------------------- 发送状态

  function setState(label, offerReconnect = false) {
    const form = host.querySelector('.comm-chat-send');
    if (!form || !live()) return;
    const statusText = host.querySelector('[data-chat-status]');
    const send = form.querySelector('[type="submit"]');
    const reconnect = form.querySelector('[data-reconnect]');
    if (statusText) statusText.textContent = label;
    if (send) send.disabled = Boolean(pending) || httpSending;
    if (reconnect) reconnect.hidden = !offerReconnect;
  }

  function fail(error) {
    if (!live() || error?.name === 'AbortError') return;
    const errorNode = host.querySelector('.comm-chat-send .form-error');
    if (!errorNode) return;
    // 本地校验错误（如「请输入消息内容」）不是 ApiError，直接用它自己的文案，
    // 否则会被 errorText 统一成「操作未完成，请重试」，等于什么都没说
    errorNode.textContent = error?.name === 'ApiError' || !error?.message
      ? errorText(error) : error.message;
    errorNode.hidden = false;
  }

  function clearPending() {
    if (!pending) return;
    clearTimeout(pending.timer);
    pending = null;
  }

  function finishSend(error) {
    clearPending();
    setState(connectionLabel(), !connected());
    if (error) fail(error);
  }

  // ---------------------------------------------------------------- 历史与会话

  async function loadHistory(peerId, {force = false} = {}) {
    if (!peerId) return;
    const bucket = bucketFor(peerId);
    if (bucket.loaded && !force) {
      showHistory(peerId);
      return;
    }
    bucket.controller?.abort();
    const controller = new AbortController();
    bucket.controller = controller;
    // 只让「最后一次切换」的结果生效：连续点三个人时，先回来的响应必须被丢弃
    const seq = ++state.historySeq;
    try {
      const list = await api('/api/chat/history?withUserId=' + peerId, {signal: controller.signal});
      if (!live() || seq !== state.historySeq) return;
      for (const item of list) bucket.items.set(idOf(item.id), item);
      bucket.loaded = true;
      const last = list.at(-1);
      if (last && rememberPeer(peerId, idOf(last.id),
        {preview: last.content, at: last.createdAt, fromId: idOf(last.fromId)})) renderPeers();
      if (state.peer === peerId) {
        showHistory(peerId);
        if (!connected()) setState('消息已同步');
      }
    } catch (error) {
      if (controller.signal.aborted || !live()) return;
      if (state.peer === peerId) {
        const node = host.querySelector('[data-history]');
        if (node && !bucket.loaded) node.innerHTML = status('聊天记录加载失败，请点击刷新记录重试。');
        fail(error);
      }
    }
  }

  /**
   * 会话列表单飞：初始化与 socket.onopen 都会要它，但只发一次请求。
   * 失败时把 promise 清空，重连才有机会重试。
   */
  function loadConversations() {
    if (conversationsPromise) return conversationsPromise;
    debug.conversations++;
    conversationsPromise = (async () => {
      try {
        const conversations = await api('/api/chat/conversations', {signal: ctx.signal});
        if (!live()) return;
        for (const conversation of conversations) {
          const id = idOf(conversation.peerId);
          if (!id) continue;
          if (conversation.nickname) peerNames.set(id, conversation.nickname);
          rememberProfile(id, {nickname: conversation.nickname, avatar: conversation.avatar});
          rememberPeer(id, idOf(conversation.lastMessageId), {
            preview: conversation.lastMessage, at: conversation.lastMessageAt,
            fromId: idOf(conversation.lastMessageFromId),
          });
        }
        conversationStatus = '还没有最近会话。';
      } catch {
        if (!live()) return;
        conversationStatus = '最近会话加载失败，请重新打开私信。';
        conversationsPromise = null;
      }
      renderPeers();
      renderPeerHeader();
      if (!state.peer && live()) {
        const latest = [...recent.keys()].filter(id => recent.get(id).lastMessageId > 0)
          .sort((a, b) => recent.get(b).lastMessageId - recent.get(a).lastMessageId)[0];
        // 走 router 而不是直接改 state：地址栏必须和当前会话一致，刷新才能回到同一段对话
        if (latest) ctx.go('messages', latest);
      }
    })();
    return conversationsPromise;
  }

  function ensurePeerProfile(peerId) {
    if (!peerId || recent.get(peerId)?.nickname || peerNames.has(peerId)) return;
    api('/api/users/' + peerId + '/summary', {signal: ctx.signal}).then(summary => {
      if (!live()) return;
      if (summary?.nickname) peerNames.set(peerId, summary.nickname);
      rememberProfile(peerId, {nickname: summary?.nickname, avatar: summary?.avatar});
      renderPeers();
      if (state.peer === peerId) renderPeerHeader();
    }).catch(() => { /* 拿不到昵称就先用「同学 #id」 */ });
  }

  // ---------------------------------------------------------------- 软切换

  /**
   * 页内换人：只换聊天区内容。
   *
   * <p>已有聊天窗口时<b>不整块替换</b>：那样会把用户正在输入的文字连同光标一起丢掉，
   * 而这正是「切人」最不该有的副作用。
   */
  function switchPeer(next, {focus = true} = {}) {
    if (next === state.peer) return;
    state.historySeq++;
    state.peer = next;
    debug.switches++;

    const windowNode = host.querySelector('.comm-chat-window');
    if (!next || !windowNode) {
      host.innerHTML = chatPanel(next);
      bindChatWindow();
    } else {
      renderPeerHeader();
      const history = host.querySelector('[data-history]');
      if (history) history.innerHTML = status('正在加载历史消息…');
    }
    renderPeers();
    if (!next) return;
    ensurePeerProfile(next);
    void loadHistory(next);
    if (focus) host.querySelector('.comm-chat-send textarea')?.focus();
  }

  // ---------------------------------------------------------------- 搜索

  function closeSearch() {
    if (!searchResults) return;
    searchResults.hidden = true;
    searchResults.innerHTML = '';
  }

  function renderSearchResults(items, keyword) {
    if (!searchResults || !live() || keyword !== searchKeyword) return;
    if (!items.length) {
      searchResults.hidden = false;
      searchResults.innerHTML = '<p class="muted">没有找到昵称匹配的同学。</p>';
      return;
    }
    searchResults.hidden = false;
    searchResults.innerHTML = items.map(item => {
      const id = idOf(item.id);
      if (!id) return '';
      const name = item.nickname || '同学 #' + id;
      return '<a class="comm-peer-result" data-peer-id="' + id + '" href="' + path('messages', id) + '">' +
        peerAvatar(name, item.avatar) +
        '<span class="comm-peer-copy"><strong>' + esc(name) + '</strong><small>' +
        esc(item.bio || '这位同学还没有填写简介') + '</small></span></a>';
    }).join('');
  }

  function runSearch(keyword) {
    searchKeyword = keyword;
    if (!keyword) {
      closeSearch();
      return;
    }
    searchController?.abort();
    searchController = new AbortController();
    const controller = searchController;
    searchResults.hidden = false;
    searchResults.innerHTML = '<p class="muted">正在搜索…</p>';
    api('/api/users/search?keyword=' + encodeURIComponent(keyword), {signal: controller.signal})
      .then(items => renderSearchResults(Array.isArray(items) ? items : [], keyword))
      .catch(error => {
        if (controller.signal.aborted || !live() || keyword !== searchKeyword) return;
        searchResults.hidden = false;
        searchResults.innerHTML = '<p class="muted">' + esc(errorText(error)) + '</p>';
      });
  }

  if (searchForm) {
    searchForm.elements.keyword.addEventListener('input', event => {
      const keyword = event.currentTarget.value.trim();
      clearTimeout(searchTimer);
      if (!keyword) {
        searchKeyword = '';
        closeSearch();
        return;
      }
      searchTimer = setTimeout(() => runSearch(keyword), 280);
    });
    searchForm.addEventListener('submit', event => {
      event.preventDefault();
      searchResults?.querySelector('a.comm-peer-result')?.click();
    });
    searchForm.addEventListener('keydown', event => {
      if (event.key === 'Escape') closeSearch();
    });
  }

  // 侧栏与搜索结果都走 router：地址栏同步，watcher 再把控制权交回这里
  ctx.main.addEventListener('click', event => {
    const link = event.target.closest('a[data-peer-id]');
    if (!link) return;
    event.preventDefault();
    const id = idOf(link.dataset.peerId);
    if (!id || id === state.peer) return;
    closeSearch();
    ctx.go('messages', id);
  });

  // ---------------------------------------------------------------- 发送

  async function sendByHttp(text, peerId) {
    if (!peerId) return;
    httpSending = true;
    setState('正在发送…');
    try {
      const saved = await api('/api/chat/messages', {method: 'POST', body: {toId: peerId, content: text}});
      if (!live()) return;
      const messageId = idOf(saved?.id);
      if (messageId) {
        bucketFor(peerId).items.set(messageId, saved);
        if (state.peer === peerId) showHistory(peerId);
        if (rememberPeer(peerId, messageId,
          {preview: saved.content, at: saved.createdAt, fromId: self})) renderPeers();
      }
      const form = host.querySelector('.comm-chat-send');
      if (form && form.elements.message.value.trim() === text) form.reset();
      setState(connectionLabel());
    } catch (error) {
      fail(error);
      setState(connectionLabel(), !connected());
    } finally {
      httpSending = false;
      const form = host.querySelector('.comm-chat-send');
      const send = form?.querySelector('[type="submit"]');
      if (send) send.disabled = Boolean(pending);
    }
  }

  function bindChatWindow() {
    const form = host.querySelector('.comm-chat-send');
    if (!form) return;
    const send = form.querySelector('[type="submit"]');
    const reconnect = form.querySelector('[data-reconnect]');
    const refresh = host.querySelector('[data-chat-refresh]');

    refresh.onclick = () => {
      if (!state.peer) return;
      const errorNode = form.querySelector('.form-error');
      if (errorNode) errorNode.hidden = true;
      const history = host.querySelector('[data-history]');
      if (history) history.innerHTML = status('正在加载历史消息…');
      void loadHistory(state.peer, {force: true});
    };
    reconnect.onclick = connect;
    form.onsubmit = event => {
      event.preventDefault();
      if (pending || httpSending) return;
      const text = form.elements.message.value.trim();
      const errorNode = form.querySelector('.form-error');
      if (errorNode) errorNode.hidden = true;
      if (!text) {
        fail(new Error('请输入消息内容。'));
        return;
      }
      const target = state.peer;
      if (!target) return;
      if (!connected()) {
        void sendByHttp(text, target);
        return;
      }
      const requestId = String(++requestSequence);
      pending = {
        requestId, text, peerId: target,
        timer: setTimeout(() => finishSend(new Error('暂未确认消息已保存。请先刷新聊天记录再重试。')), 10000),
      };
      setState('正在发送…');
      try {
        socket.send(JSON.stringify({toId: target, content: text, requestId}));
      } catch (error) {
        finishSend(error);
      }
    };
    if (send) send.disabled = Boolean(pending) || httpSending;
    if (reconnect) reconnect.hidden = !(socket && socket.readyState !== WebSocket.OPEN);
  }

  function connect() {
    if (!live() || socket?.readyState === WebSocket.CONNECTING || connected()) return;
    const token = sessionToken();
    if (!token) {
      void loadConversations();
      if (state.peer) void loadHistory(state.peer);
      return;
    }
    const url = new URL('/ws/chat', location.origin);
    url.protocol = location.protocol === 'https:' ? 'wss:' : 'ws:';
    url.searchParams.set('token', token);
    setState('正在连接…');
    try {
      socket = new WebSocket(url);
      debug.sockets++;
    } catch (error) {
      setState('连接失败', true);
      fail(error);
      void loadConversations();
      if (state.peer) void loadHistory(state.peer);
      return;
    }
    socket.onopen = () => {
      setState('实时连接已建立');
      // 单飞：这里再要一次会话列表不会多发请求，只是把 promise 复用起来
      void loadConversations();
      if (state.peer) void loadHistory(state.peer);
    };
    socket.onclose = () => {
      const uncertain = pending && new Error('连接已断开。请刷新记录确认消息是否已保存。');
      finishSend(uncertain);
      void loadConversations();
    };
    socket.onmessage = event => {
      if (!live()) return;
      let frame;
      try {
        frame = JSON.parse(event.data);
      } catch {
        return;
      }
      if (!frame || typeof frame !== 'object') return;
      const messageId = idOf(frame.id);
      if (frame.action === 'ACK') {
        const toId = idOf(frame.toId);
        if (idOf(frame.fromId) !== self || !toId || !messageId) return;
        if (rememberPeer(toId, messageId, {preview: frame.content, at: frame.createdAt, fromId: self})) {
          renderPeers();
        }
        showSavedMessage(toId, frame);
        if (pending?.requestId === frame.requestId) {
          const form = host.querySelector('.comm-chat-send');
          if (form && form.elements.message.value.trim() === pending.text) form.reset();
          finishSend();
        }
        return;
      }
      if (frame.error) {
        if (pending && pending.requestId === frame.requestId) finishSend(new Error(String(frame.error)));
        return;
      }
      const sender = idOf(frame.fromId);
      const receiver = idOf(frame.toId);
      const other = sender === self ? receiver : receiver === self ? sender : null;
      if (!other || other === self || !messageId) return;
      if (rememberPeer(other, messageId, {preview: frame.content, at: frame.createdAt, fromId: sender})) {
        renderPeers();
      }
      if (other === state.peer) showSavedMessage(other, frame);
      else if (sender !== self) toast('收到' + peerLabel(sender) + '的私信');
    };
  }

  // ---------------------------------------------------------------- 生命周期

  /** 页内软导航：同路由、只换人时不重建 <main>、不断 socket、不回顶部 */
  ctx.setSoftNavigator?.(destination => {
    const next = peerFromArgs(destination, self);
    if (next === state.peer) return true;
    try {
      switchPeer(next);
    } catch (error) {
      console.error(error);
      return false;
    }
    return true;
  });

  ctx.signal.addEventListener('abort', () => {
    clearTimeout(searchTimer);
    searchController?.abort();
    buckets.forEach(bucket => bucket.controller?.abort());
    clearPending();
    if (!socket) return;
    socket.onopen = socket.onclose = socket.onmessage = null;
    try {
      socket.close();
    } catch { /* 已经断开 */ }
    socket = null;
  }, {once: true});

  bindChatWindow();
  renderPeers();
  void loadConversations();
  if (state.peer) {
    ensurePeerProfile(state.peer);
    void loadHistory(state.peer);
  }
  connect();
}
