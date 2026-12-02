import {api, esc, icon, money, dateTime, routeHref} from './core.js';

function categoryTone(category) {
  const value = String(category || '');
  if (/学习|辅导|课|论文|简历|答疑/.test(value)) return 'learn';
  if (/设计|制作|PPT|海报|排版/.test(value)) return 'design';
  if (/摄影|修图|照片|约拍/.test(value)) return 'photo';
  if (/跑腿|生活|代取|快递|互助|借用/.test(value)) return 'life';
  return 'other';
}

function listingLink(item, fallback) {
  return item.id == null ? routeHref(fallback) : routeHref(fallback === 'community' ? 'post' : 'trade', item.id);
}

function deadline(item) {
  return item.deadline ? dateTime(item.deadline) + ' 截止' : '';
}

function relTime(value) {
  if (!value) return '';
  const ms = Date.now() - new Date(value).getTime();
  if (Number.isNaN(ms) || ms < 0) return dateTime(value);
  const minutes = Math.floor(ms / 6e4);
  if (minutes < 1) return '刚刚';
  if (minutes < 60) return minutes + ' 分钟前';
  const hours = Math.floor(minutes / 60);
  if (hours < 24) return hours + ' 小时前';
  const days = Math.floor(hours / 24);
  if (days < 7) return days + ' 天前';
  return dateTime(value);
}

function dueInfo(value) {
  if (!value) return null;
  const ms = new Date(value).getTime() - Date.now();
  if (Number.isNaN(ms)) return null;
  if (ms <= 0) return {label:'已截止', urgent:false, expired:true};
  const hours = ms / 36e5;
  const days = Math.floor(hours / 24);
  let label;
  if (hours < 1) label = Math.max(1, Math.round(ms / 6e4)) + ' 分钟后截止';
  else if (hours < 24) label = Math.ceil(hours) + ' 小时后截止';
  else if (days === 1) label = '明天截止';
  else label = days + ' 天后截止';
  return {label, urgent: hours < 24, expired:false};
}

function sectionList(kind, result) {
  const community = kind === 'community';
  const name = community ? '社区' : '技能服务';
  const items = result.items.slice(0,3);
  const entries = items.map(item => {
    const title = community ? item.content : item.title;
    const line = String(title ?? '').trim().split(/\r?\n/,1)[0];
    const meta = community
      ? [item.authorNickname || '校园同学',item.createdAt ? relTime(item.createdAt) : ''].filter(Boolean).join(' · ')
      : item.category;
    const tail = community
      ? icon('right',15)
      : '<strong>'+money(item.price)+'</strong>';
    const avatar = community
      ? '<span class="mini-avatar" aria-hidden="true">'+esc(Array.from(item.authorNickname || '同')[0])+'</span>'
      : '';
    return `<a class="quick-item" data-tone="${categoryTone(item.category)}" href="${listingLink(item,kind)}">${avatar}<span><b>${esc(line)}</b><small>${esc(meta)}</small></span>${tail}</a>`;
  }).join('');
  return `<section class="quick-section" aria-labelledby="home-${kind}"><div class="aside-head"><h2 id="home-${kind}">${name}</h2><a class="more-link" aria-label="查看更多${name}" href="${routeHref(kind)}">查看更多${icon('right',14)}</a></div><div>${entries || `<p class="home-empty">${result.failed ? '暂时无法加载，请稍后查看。' : '暂时还没有发布内容。'}</p>`}</div></section>`;
}

function boardRows(items) {
  return items.slice(0,3).map(item => {
    const due = dueInfo(item.deadline);
    let dueChip = '';
    if (due) {
      dueChip = due.urgent
        ? `<em class="due-chip is-urgent">${esc(due.label)}</em>`
        : `<span class="due-text">${esc(due.label)}</span>`;
    }
    const chips = [
      `<em class="cat-chip" data-tone="${categoryTone(item.category)}">${esc(item.category || '其他')}</em>`,
      dueChip,
    ].join('');
    return `<a class="bounty-row is-rich" href="${listingLink(item,'bounties')}"><span class="row-details"><b>${esc(item.title)}</b><span class="row-chips">${chips}</span></span><span class="row-money"><strong>${money(item.price)}</strong></span>${icon('right',17)}</a>`;
  }).join('');
}


const homeStatuses = {
  PENDING:'待接单', IN_PROGRESS:'进行中', CONFIRMING:'待确认', REFUNDING:'退款协商中', DISPUTED:'争议中',
  COMPLETED:'已完成', CANCELLED:'已取消', EXPIRED:'已截止', AFTER_SALE:'售后中', RECLAIMING:'退款申诉中', REFUNDED:'已退款',
};
const statusTones = {
  PENDING:'is-wait', IN_PROGRESS:'is-progress', CONFIRMING:'is-wait', REFUNDING:'is-wait',
  DISPUTED:'is-dispute', AFTER_SALE:'is-dispute', RECLAIMING:'is-dispute', COMPLETED:'is-done',
  CANCELLED:'is-done', EXPIRED:'is-done', REFUNDED:'is-done',
};

function greeting() {
  const hour = new Date().getHours();
  return hour < 6 ? '夜深了' : hour < 11 ? '早上好' : hour < 14 ? '中午好' : hour < 18 ? '下午好' : '晚上好';
}

function tradeRows(orders, posts) {
  const byPost = new Map(posts.map(post => [post.id, post]));
  return orders.slice(0, 3).map(order => {
    const post = byPost.get(order.postId);
    const title = post?.title || `订单 #${order.id}`;
    const status = homeStatuses[order.status] || order.status;
    return `<a class="bounty-row trades-row" href="#/order/${order.id}">
      <span class="row-details"><b>${esc(title)}</b><small>订单 #${esc(order.id)} · ${esc(relTime(order.createdAt))}</small></span>
      <span class="row-money"><strong>${money(order.amount)}</strong><small><span class="badge ${statusTones[order.status] || ''}">${esc(status)}</span></small></span>
      ${icon('right', 17)}
    </a>`;
  }).join('');
}

export async function renderHome(ctx) {
  if (!ctx.user) return renderGuestHome(ctx);
  const datasets = await Promise.all([
    '/api/trade/posts?type=BOUNTY','/api/trade/posts?type=SERVICE','/api/community/posts',
  ].map(async path => {
    try {
      const items = await api(path, {signal:ctx.signal});
      return {items:Array.isArray(items) ? items : []};
    } catch (error) {
      if (error.name === 'AbortError' || error.status === 401) throw error;
      return {items:[],failed:true};
    }
  }));
  const orders = await api('/api/trade/orders/mine', {signal: ctx.signal})
    .catch(error => {
      if (error.name === 'AbortError' || error.status === 401) throw error;
      return {published:[], asBuyer:[], asSeller:[]};
    });
  const [bounties,services,posts] = datasets;
  const categories = Array.from(new Set(bounties.items.map(item => item.category).filter(Boolean))).slice(0,5);
  const boardEmpty = bounties.failed ? '暂时无法加载悬赏，请稍后查看。' : '暂无待接单悬赏。';
  const name = ctx.user.nickname || ctx.user.username || '同学';
  const byPost = new Map((orders.published || []).map(post => [post.id, post]));
  const myTrades = tradeRows(orders.asBuyer || [], orders.published || []);
  const count = bounties.items.length;
  const liveOrders = [...(orders.asBuyer || []), ...(orders.asSeller || [])];
  const disputes = liveOrders.filter(order => ['DISPUTED', 'AFTER_SALE', 'RECLAIMING'].includes(order.status)).length;
  const actionable = liveOrders
    .filter(order => ['CONFIRMING', 'DISPUTED', 'AFTER_SALE'].includes(order.status))
    .sort((a, b) => ['DISPUTED','AFTER_SALE'].includes(b.status) - ['DISPUTED','AFTER_SALE'].includes(a.status));
  const weekCard = (() => {
    const weekStart = Date.now() - 7 * 864e5;
    const week = liveOrders.filter(order => order.createdAt && new Date(order.createdAt).getTime() >= weekStart);
    const volume = week.reduce((sum, order) => sum + (Number(order.amount) || 0), 0);
    const active = liveOrders.filter(order => ['PENDING', 'IN_PROGRESS', 'CONFIRMING', 'REFUNDING'].includes(order.status)).length;
    const body = liveOrders.length
      ? `<div class="week-grid"><div><small>成交</small><strong>${week.length} 笔</strong></div><div><small>交易额</small><strong>${money(volume)}</strong></div><div><small>进行中</small><strong>${active}</strong></div></div>`
      : `<p class="week-empty">最近 7 天还没有成交，去大厅看看有没有适合你的悬赏。</p>`;
    return `<section class="week-card" aria-labelledby="week-title"><div class="aside-head"><h2 id="week-title">最近 7 天</h2><a class="more-link" href="#/orders/buyer">全部交易${icon('right',14)}</a></div>${body}<p class="week-foot">赏金由平台托管，验收后才结算给同学</p></section>`;
  })();
  const disputeLinks = actionable.slice(0, 2).map(order => {
    const title = byPost.get(order.postId)?.title || `订单 #${order.id}`;
    return `<a class="todo-link" href="#/order/${order.id}">${esc(title)}${icon('right',13)}</a>`;
  }).join('');
  const statusLine = disputes ? ''
    : count ? '大厅里有新悬赏，赏金先托管、验收后结算。' : '大厅暂时没有新悬赏，逛逛社区或挂个技能？';
  const tradesCount = liveOrders.length;
  if (!await ctx.show(`<div class="home">
    <header class="home-head" aria-labelledby="intro-title">
      <div class="hh-greet">
        <h1 id="intro-title">${greeting()}，${esc(name)}</h1>
        ${statusLine ? `<p>${esc(statusLine)}</p>` : ''}
      </div>
      <nav class="hh-stats" aria-label="账户概览">
        <a href="#/orders/buyer"><small>待处理</small><strong>${disputes}</strong></a>
        <a href="#/bounties"><small>待接悬赏</small><strong>${count}</strong></a>
        <a href="#/services"><small>在售技能</small><strong>${services.items.length}</strong></a>
      </nav>
      <div class="hh-actions">
        <a class="button" href="${disputes ? '#/orders/buyer' : '#/publish-bounty'}">${disputes ? '处理交易' : icon('plus', 17) + '发布悬赏'}</a>
        <a class="button secondary" href="#/bounties">浏览大厅</a>
      </div>
    </header>
    ${disputeLinks ? `<div class="todo-strip" role="status"><span class="todo-strip-label">需要你处理</span>${disputeLinks}<span class="todo-strip-note">争议期间暂停结算</span></div>` : ''}
    <div class="home-grid">
      <div class="home-main">
        <section aria-labelledby="market-title">
          <div class="section-heading"><h2 id="market-title">悬赏大厅</h2><div class="section-actions">${bounties.failed ? '' : `<span>${count} 条待接单</span>`}<a class="more-link" aria-label="查看更多悬赏大厅" href="#/bounties">全部悬赏${icon('right',14)}</a></div></div>
          <div class="filter-row" aria-label="筛选悬赏分类"><button type="button" data-category="" aria-pressed="true">全部</button>${categories.map(category=>`<button type="button" data-category="${esc(category)}" aria-pressed="false">${esc(category)}</button>`).join('')}</div>
          <div class="bounty-list">${boardRows(bounties.items) || `<p class="home-empty">${boardEmpty}</p>`}</div>
        </section>
        <section class="section-flex" aria-labelledby="trade-title">
          <div class="section-heading"><h2 id="trade-title">我的交易</h2><div class="section-actions"><a class="more-link" href="#/orders/buyer">全部交易${icon('right',14)}</a></div></div>
          <div class="bounty-list trades-list">${myTrades || `<div class="trades-empty"><p>还没有交易记录</p><a class="button secondary" href="#/bounties">去大厅接第一单</a></div>`}<div class="list-foot"><span>共 ${tradesCount} 笔交易</span><a class="more-link" href="#/orders/buyer">查看全部${icon('right',13)}</a></div></div>
        </section>
      </div>
      <aside class="nearby" aria-label="技能与社区">${sectionList('services',services)}${sectionList('community',posts)}${weekCard}</aside>
    </div>
    <footer class="home-foot" aria-label="页脚"><span>校园悬赏 · 同学之间的事，一起解决</span><nav aria-label="页脚导航"><a href="#/bounties">悬赏大厅</a><a href="#/services">技能服务</a><a href="#/community">社区</a></nav></footer>
  </div>`)) return;
  ctx.main.querySelector('.filter-row').addEventListener('click', event => {
    const button = event.target.closest('[data-category]');
    if (!button) return;
    ctx.main.querySelectorAll('[data-category]').forEach(filter => filter.setAttribute('aria-pressed',filter===button));
    const category = button.dataset.category;
    ctx.main.querySelector('.bounty-list').innerHTML = boardRows(bounties.items.filter(item => !category || item.category === category)) || `<p class="home-empty">${boardEmpty}</p>`;
  });
}

export async function renderGuestHome(ctx) {
  if (!await ctx.show(`<div class="guest-home">
<section class="hero" aria-labelledby="hero-title">
<div class="pitch">
<h1 id="hero-title">在校园，<br>找同学搭把手。</h1>
<p>发悬赏找人帮忙，分享你的技能，也能在社区找搭子。</p>
<form class="hero-search" role="search" aria-label="搜索悬赏与服务">
<input type="search" maxlength="80" placeholder="搜搜需要什么帮忙，比如「代取快递」" aria-label="搜索悬赏与服务">
<button type="submit">搜一搜</button>
</form>
<p class="hero-proof" data-hero-proof hidden></p>
<div class="hero-actions">
<a class="action primary" href="/#/login">登录进入平台<svg aria-hidden="true" width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M4 12h15m-6-6 6 6-6 6"/></svg></a>
<a class="action secondary" href="/#/register">注册账号</a>
</div></div>
<aside class="hero-preview" aria-label="真实悬赏示例">
<p class="hero-preview-label">同学正在找</p>
<div class="hero-preview-card" data-hero-preview hidden>
<p class="hp-meta"><em>待接单</em><span data-hp-due></span></p>
<strong data-hp-title>同学发布的真实悬赏</strong>
<div class="hp-foot"><strong data-hp-price>¥ —</strong><span>赏金托管 · 验收后结算</span></div>
</div>
</aside>
</section>
<section class="features" aria-labelledby="features-title">
<h2 id="features-title">在这里可以做什么？</h2>
<div class="grid">
<article class="card"><span class="tile"><svg width="23" height="23" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 8V6h18v2a4 4 0 0 0 0 8v2H3v-2a4 4 0 0 0 0-8ZM15 6v3m0 3v1m0 2v3"/></svg></span><div><h3>发悬赏</h3><p>把需要帮忙的事发出来，等有空的同学接单。</p></div></article>
<article class="card"><span class="tile"><svg width="23" height="23" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" aria-hidden="true"><path d="M12 2.5 14.5 9.5 21.5 12 14.5 14.5 12 21.5 9.5 14.5 2.5 12 9.5 9.5Z"/></svg></span><div><h3>找技能</h3><p>找辅导、摄影、设计的同学，也能挂牌技能。</p></div></article>
<article class="card"><span class="tile"><svg width="23" height="23" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M20.8 11.3c0 4.3-3.9 7.8-8.8 7.8a10 10 0 0 1-3.6-.7L4 20l1.3-3.7a7.2 7.2 0 0 1-2.1-5c0-4.3 3.9-7.8 8.8-7.8s8.8 3.5 8.8 7.8Zm-13 0h.01m4.1 0h.01m4 0h.01"/></svg></span><div><h3>逛社区</h3><p>分享校园日常，找一起运动或自习的搭子。</p></div></article>
</div>
</section>
<section class="guest-cats" aria-labelledby="cats-title">
<h2 id="cats-title">按分类看看同学们在找什么</h2>
<div class="cat-row">
<a href="/#/login">校园跑腿<svg aria-hidden="true" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="m9 6 6 6-6 6"/></svg></a>
<a href="/#/login">学习辅导<svg aria-hidden="true" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="m9 6 6 6-6 6"/></svg></a>
<a href="/#/login">设计制作<svg aria-hidden="true" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="m9 6 6 6-6 6"/></svg></a>
<a href="/#/login">生活互助<svg aria-hidden="true" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="m9 6 6 6-6 6"/></svg></a>
<a href="/#/login">物品借用<svg aria-hidden="true" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="m9 6 6 6-6 6"/></svg></a>
</div>
</section>
<section class="bounty-strip" aria-labelledby="strip-title">
  <div class="strip-head"><h2 id="strip-title">现在正待接单的悬赏</h2></div>
  <p class="strip-status" role="status">正在读取悬赏大厅…</p>
  <div class="strip-lane" id="bounty-title-lane" hidden>
    <div class="strip-track"><ul class="strip-group"></ul><ul class="strip-group strip-copy" aria-hidden="true"></ul></div>
  </div>
</section>
<footer class="guest-footer" aria-label="页脚">
  <div class="footer-inner">
    <div class="footer-brand"><span class="brand-mark"><svg aria-hidden="true" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M3 8V6h18v2a4 4 0 0 0 0 8v2H3v-2a4 4 0 0 0 0-8Z"/><path d="M15 6v3m0 3v1m0 2v3"/></svg></span><strong>校园悬赏</strong><span>同学之间的事，一起解决。</span></div>
    <nav class="footer-links" aria-label="页脚导航"><a href="/#/login">悬赏大厅</a><a href="/#/login">技能服务</a><a href="/#/login">社区</a><a href="/#/login">登录</a><a href="/#/register">注册</a></nav>
    <p class="footer-note">校园悬赏 · 学生互助平台 · 赏金托管，验收后结算</p>
  </div>
</footer>
</div>`)) return;

  const strip = ctx.main.querySelector('.bounty-strip');
  const status = strip.querySelector('.strip-status');
  const lane = strip.querySelector('.strip-lane');
  const primary = strip.querySelector('.strip-group');
  const heroSearch = ctx.main.querySelector('.hero-search');
  heroSearch?.addEventListener('submit', event => {
    event.preventDefault();
    // 游客态搜索先引导登录，登录后回跳搜索页
    location.href = '/#/login';
  });

  try {
    const data = await api('/api/public/bounty-titles', {signal:ctx.signal});
    if (ctx.signal.aborted) return;
    if (!Array.isArray(data)) throw new Error('悬赏标题格式无效');
    // 兼容两种响应：旧版只返回标题字符串，新版返回 {title, price, deadline}
    const items = data
      .map(item => typeof item === 'string' ? {title: item} : item)
      .filter(item => item && typeof item.title === 'string' && item.title.trim());
    if (!items.length) {
      status.textContent = '暂时没有可展示的待接单悬赏。';
      return;
    }

    for (const item of items.slice(0, 6)) {
      const card = document.createElement('li');
      card.className = 'strip-card';
      const label = document.createElement('span');
      label.className = 'strip-card-title';
      label.textContent = item.title.trim();
      label.title = item.title;
      const foot = document.createElement('span');
      foot.className = 'strip-card-foot';
      const tag = document.createElement('em');
      tag.textContent = '待接单';
      foot.append(tag);
      if (item.deadline) {
        const due = document.createElement('small');
        due.textContent = dateTime(item.deadline) + ' 截止';
        foot.append(due);
      }
      card.append(label, foot);
      if (item.price != null) {
        const price = document.createElement('strong');
        price.className = 'strip-card-price';
        price.textContent = money(item.price);
        card.append(price);
      }
      card.addEventListener('click', () => { location.href = '/#/login'; });
      primary.append(card);
    }
    if (items.length) {
      const more = document.createElement('a');
      more.className = 'strip-all';
      more.href = '/#/login';
      more.innerHTML = '登录后查看全部悬赏与赏金<svg aria-hidden="true" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M4 12h15m-6-6 6 6-6 6"/></svg>';
      lane.after(more);
    }
    status.hidden = true;
    lane.hidden = false;
    lane.classList.add('is-still');
    lane.tabIndex = 0;
    // 真实数据背书：条数来自公开接口，不做任何夸大
    const proof = document.querySelector('[data-hero-proof]');
    if (proof && !ctx.signal.aborted) {
      proof.textContent = items.length >= 3
        ? '现在有 ' + items.length + ' 条悬赏正等着同学接单'
        : '现在有 ' + items.length + ' 条悬赏正在等待接单';
      proof.hidden = false;
    }
    // hero 里直接放进一条真实悬赏，让游客第一眼看到「产品里的货」
    const preview = document.querySelector('[data-hero-preview]');
    const sample = items[0];
    if (preview && sample && !ctx.signal.aborted) {
      preview.querySelector('[data-hp-title]').textContent = sample.title.trim();
      preview.querySelector('[data-hp-due]').textContent = sample.deadline ? dateTime(sample.deadline) + ' 截止' : '长期有效';
      preview.querySelector('[data-hp-price]').textContent = sample.price != null ? money(sample.price) : '¥ —';
      preview.hidden = false;
      preview.addEventListener('click', () => { location.href = '/#/login'; });
    }
  } catch {
    if (ctx.signal.aborted) return;
    status.textContent = '暂时无法加载悬赏。';
    const retry = document.createElement('button');
    retry.className = 'strip-retry';
    retry.type = 'button';
    retry.textContent = '重试';
    retry.addEventListener('click', ctx.refresh, {signal:ctx.signal});
    status.after(retry);
  }
}
