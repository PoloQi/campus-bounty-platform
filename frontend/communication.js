import { api, ApiError, esc, icon, dateTime, imageUrl, uploadImage, toast, errorText, routeHref, sessionToken } from './core.js';
import { peerNames, peerLabel, peerAvatar } from './chat-names.js';
import { renderMessages } from './messages.js';

const partnerTags = ['考研', '运动', '组队', '拼车'];
// 标签的栏目色：颜色不是装饰，是扫读线索——一眼分辨这条是求助、二手还是树洞。
// 未收录的标签走默认描边样式，不强行归类。
const tagCategories = {
  '考研': 'sky', '学习': 'sky', '四六级': 'sky', '考试': 'sky', '失物': 'sky',
  '运动': 'jade', '健身': 'jade', '兼职': 'jade', '健康': 'jade',
  '组队': 'amber', '活动': 'amber', '比赛': 'amber', '二手': 'amber', '美食': 'amber',
  '拼车': 'plum', '出行': 'plum', '树洞': 'plum', '情感': 'plum',
  '求助': 'accent',
};
const tagClass = tag => 'cat-' + (tagCategories[tag] || 'plain');
// 列表卡片的「标题」：内容够长才拆，首行里第一个 6–60 字的完整句子。
// 没有标点就硬切 42 字——两行摘要 clamp 会兜住剩下的部分，不会撑破卡片。
function splitLead(text) {
  const flat = String(text ?? '').trim();
  if (flat.length <= 48) return null;
  const firstLine = flat.split('\n').find(line => line.trim()) || flat;
  const match = firstLine.match(/^([\s\S]{6,60}?[。！？!?~～…])/);
  if (match && flat.slice(match[1].length).trim()) {
    return { title: match[1], rest: flat.slice(match[1].length).trim() };
  }
  if (flat.length > 42) {
    const rest = flat.slice(42).trim();
    if (rest) return { title: flat.slice(0, 42), rest };
  }
  return null;
}
const noticeTypes = {
  ORDER_CREATED: '服务收到新订单', ORDER_ACCEPTED: '悬赏已被接单',
  BOUNTY_EXPIRED: '悬赏已过接单截止时间',
  ORDER_DELIVERED: '订单已交付', ORDER_COMPLETED: '订单已完成', ORDER_CANCELLED: '订单已取消',
  REFUND_CLAIM_CREATED: '收到退款申请', REFUND_CLAIM_AGREED: '退款申请已同意',
  REFUND_CLAIM_REJECTED: '退款申请被拒绝', REFUND_AUTO_REFUNDED: '超时未答复，已自动退款',
  REFUND_CLAIM_WITHDRAWN: '退款申请已撤回', REFUND_CLAIM_ESCALATED: '对方已申请平台介入',
  SELLER_RECLAIM_OPENED: '接单者申诉退款', SELLER_RECLAIM_HANDLED: '退款申诉已处理',
  APPEAL_CREATED: '订单发起申诉', APPEAL_WITHDRAWN: '订单申诉已撤回',
  APPEAL_RESOLVED: '申诉已处理', ORDER_ARBITRATED: '订单仲裁结果', REPORT_HANDLED: '举报处理结果',
  BOUNTY_INVITE: '收到定向悬赏邀请',
  JURY_INVITE: '评审邀请',
  BOUNTY_MATCH: '有新悬赏符合订阅',
  BOUNTY_MATCH_DIGEST: '今日订阅汇总',
  INVITE_REJECTED: '邀请被拒绝',
  INVITE_EXPIRED: '邀请已过期',
  INVITE_WITHDRAWN: '邀请已撤回',
  // 争议全流程：以前这些类型没有登记，卡片标题只会显示「站内通知」，
  // 而且 noticeTarget 认不出它，当事人收到通知却点不动——等于没有入口
  DISPUTE_OPENED: '收到交易争议', AFTER_SALE_OPENED: '收到售后追索',
  SELLER_RECLAIM_OPENED: '对方不服自动退款',
  DISPUTE_EVIDENCE: '争议有新证据', DISPUTE_WITHDRAWN: '争议已撤回',
  DISPUTE_CHALLENGE: '对方申请更换裁判者', DISPUTE_ESCALATED: '争议转管理员处理',
  REFUND_CLAIM_ESCALATED: '协商升级为平台介入',
};
// 争议通知的 refId 都是订单号：案件页要用 caseId，前端拿不到，所以落到订单页，
// 订单页顶部的争议横幅再一步进案件
const disputeNotices = new Set(['DISPUTE_OPENED', 'AFTER_SALE_OPENED', 'SELLER_RECLAIM_OPENED',
  'DISPUTE_EVIDENCE', 'DISPUTE_WITHDRAWN', 'DISPUTE_CHALLENGE', 'DISPUTE_ESCALATED',
  'REFUND_CLAIM_ESCALATED']);
// 邀请通知的 refId 指向帖子而不是订单：被邀请人接单前还不是订单参与方
const nonOrderNotices = new Set(['REPORT_HANDLED', 'BOUNTY_INVITE', 'JURY_INVITE',
  'BOUNTY_MATCH', 'BOUNTY_MATCH_DIGEST',
  'INVITE_REJECTED', 'INVITE_EXPIRED', 'INVITE_WITHDRAWN']);
const orderNotices = new Set(Object.keys(noticeTypes).filter(type => !nonOrderNotices.has(type)));
const inviteNotices = new Set(['BOUNTY_INVITE']);
// 评审邀请的 refId 指向案件；收到邀请不等于有席位，也不产生任何信用后果
const juryNotices = new Set(['JURY_INVITE']);
// 订阅命中的 refId 指向帖子，汇总通知没有 refId
const matchNotices = new Set(['BOUNTY_MATCH']);
// 邀请的终局（被拒/过期/撤回）对发布者有意义，落到「我发出的」那一栏
const inviteStateNotices = new Set(['INVITE_REJECTED', 'INVITE_EXPIRED', 'INVITE_WITHDRAWN']);
const idOf = (value) => /^[1-9]\d*$/.test(String(value)) && Number.isSafeInteger(Number(value)) ? Number(value) : null;
const ownerId = (ctx) => idOf(ctx.user?.id ?? ctx.user?.userId);
const tokens = (value) => (Array.isArray(value) ? value : String(value ?? '').split(/[,，\n]/)).map(item => String(item).trim()).filter(Boolean);
const badgeText = (value) => esc(String(Math.max(0, Number(value) || 0)));
const displayName = (record) => record.authorNickname || '同学 #' + record.authorId;
const dateLabel = (item) => {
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
const inputError = message => new ApiError(message,400);
const path = (name, ...args) => esc(routeHref(name, ...args));
const feedLink = (view = '', tag = '', sort = '') => {
  const query = new URLSearchParams();
  if (view) query.set('view', view);
  if (tag) query.set('tag', tag);
  if (sort) query.set('sort', sort);
  const suffix = query.toString();
  return esc(routeHref('community') + (suffix ? '?' + suffix : ''));
};

function heading(title, text, action = '') {
  return '<header class="page-head comm-heading"><div><h1>' + title + '</h1>' +
    (text ? '<p>' + text + '</p>' : '') + '</div>' + action + '</header>';
}

function status(message) {
  return '<div class="empty comm-empty" role="status">' + message + '</div>';
}

function failure(element, error) {
  element.textContent = errorText(error);
  element.hidden = false;
}

async function submit(button, action, onError = err => toast(errorText(err))) {
  if (button.disabled) return;
  button.disabled = true;
  try {
    await action();
  } catch (err) {
    if (err?.name !== 'AbortError') onError(err);
  } finally {
    if (button.isConnected) button.disabled = false;
  }
}

function confirmDialog(title, content, label, onSubmit, danger = false) {
  const dialog = document.createElement('dialog');
  dialog.className = 'comm-dialog';
  dialog.setAttribute('aria-label', title);
  dialog.innerHTML = '<form class="fields"><h2>' + title + '</h2>' + content +
    '<p class="form-error" role="alert" hidden></p><div class="comm-actions">' +
    '<button class="button secondary" type="button" data-close>取消</button><button type="submit" class="button' +
    (danger ? ' comm-danger' : '') + '">' + label + '</button></div></form>';
  document.body.append(dialog);
  const form = dialog.querySelector('form');
  dialog.querySelector('[data-close]').onclick = () => dialog.close();
  dialog.addEventListener('close', () => dialog.remove(), {once:true});
  form.onsubmit = event => {
    event.preventDefault();
    submit(form.querySelector('[type="submit"]'), async () => {
      await onSubmit(form);
      dialog.close();
    }, error => failure(form.querySelector('.form-error'), error));
  };
  dialog.showModal();
}

export function openReport(targetType, targetId) {
  targetId = idOf(targetId);
  const typeLabel = { POST: '社区帖子', TRADE_POST: '交易帖子', USER: '用户' }[targetType];
  if (!typeLabel || !targetId) return;
  confirmDialog('举报' + typeLabel,
    '<label class="field">举报原因<textarea name="reason" rows="4" maxlength="200" required placeholder="说明你遇到的问题"></textarea></label>',
    '提交举报', async form => {
      const reason = form.elements.reason.value.trim();
      if (!reason) throw inputError('请输入举报原因。');
      await api('/api/reports', { method:'POST', body:{ targetType,targetId,reason } });
      toast('举报已提交');
    });
}

// 头像加载失败时退回首字，而不是留下浏览器默认的破图图标。
document.addEventListener('error', event => {
  if (event.target instanceof HTMLImageElement && event.target.closest('.comm-avatar')) event.target.remove();
}, true);

function avatar(record) {
  const name = displayName(record);
  return peerAvatar(name, record.authorAvatar);
}

function postCard(ctx, post, { detail = false, view = '' } = {}) {
  const id = idOf(post.id);
  const author = idOf(post.authorId);
  if (author && post.authorNickname) peerNames.set(author, post.authorNickname);
  const mine = author === ownerId(ctx);
  const visible = post.status === 'VISIBLE';
  const href = path('post', id);
  const imgs = tokens(post.images).map(imageUrl).filter(Boolean);
  const tags = tokens(post.tags);
  const snippets = tags.map(tag => '<a class="comm-tag ' + tagClass(tag) + '" href="' + feedLink(view === 'partners' ? view : '', tag) + '"># ' + esc(tag) + '</a>');
  const originalContent = String(post.content ?? '');
  /*
   * 卡片的两种形态。有图：封面是这条帖子的第一视觉锚点，置顶 16:10；
   * 无图：正文首句升为标题，剩下两行灰色摘要。整页同构的 14px 正文
   * 是「看起来像后台列表」的根源，节奏必须由卡片自己制造。
   */
  const lead = detail ? null : splitLead(originalContent);
  const body = lead
    ? '<h3 class="comm-title">' + esc(lead.title) + '</h3><p class="comm-copy comm-excerpt">' + esc(lead.rest) + '</p>'
    : '<p class="comm-copy">' + esc(originalContent) + '</p>';
  const cover = !detail && imgs.length ? '<button type="button" class="comm-cover" data-lightbox="0" aria-label="查看帖子图片，共 ' + imgs.length + ' 张">' +
    '<img src="' + esc(imgs[0]) + '" alt="" loading="lazy">' +
    (imgs.length > 1 ? '<span class="comm-cover-more">' + imgs.length + ' 张</span>' : '') + '</button>' : '';
  // 详情页陈列全部图片；列表页只出封面，其余交给灯箱翻页
  const media = detail && imgs.length ? '<div class="comm-images">' + imgs.map((url, index) =>
    '<button type="button" class="comm-img-btn" data-lightbox="' + index + '" aria-label="查看帖子图片 ' + (index + 1) +
    '，共 ' + imgs.length + ' 张"><img src="' + esc(url) + '" alt="帖子图片 ' + (index + 1) + '" loading="lazy"></button>').join('') + '</div>' : '';
  const actions = '<div class="comm-actions comm-post-actions">' +
    '<button class="button quiet comm-action' + (post.liked ? ' is-on' : '') +
    '" type="button" data-like aria-pressed="' + (post.liked ? 'true' : 'false') +
    '" aria-label="点赞，当前 ' + badgeText(post.likeCount) +
    ' 个赞">' + icon('heart',17) + '<span data-like-count>' + badgeText(post.likeCount) + '</span></button>' +
    (detail ? '<a class="button quiet" href="' + href + '" data-comments-link>' + icon('chat',17) + '<span data-comment-count>' +
     badgeText(post.commentCount) + '</span> 条评论</a>' : '<a class="button quiet" href="' + href + '">' +
     icon('chat',17) + badgeText(post.commentCount) + ' 条评论</a>') +
    '<button class="button quiet comm-action' + (post.favorited ? ' is-on' : '') +
    '" type="button" data-favorite aria-pressed="' + (post.favorited ? 'true' : 'false') +
    '" aria-label="收藏，当前 ' + badgeText(post.favoriteCount) +
    ' 次收藏">' + icon('bookmark',17) + '<span data-fav-count>' + badgeText(post.favoriteCount) + '</span></button>' +
    (mine ? '<a class="button quiet comm-push" href="' + path('edit-post',id) + '">编辑</a><button class="button quiet comm-danger-text" data-delete type="button">删除</button>' :
      (author ? '<a class="button quiet comm-secondary comm-push" href="' + path('messages',author) + '">私信</a>' : '') +
      '<button class="button quiet comm-secondary" data-report type="button">举报</button>') + '</div>';
  const authorName = esc(displayName(post));
  const authorLabel = detail && author && !mine ? '<a href="' + path('reviews', author) + '">' + authorName + '</a>' : authorName;
  // data-images 供灯箱取全量图源：原始路径入库，展示时再走 imageUrl 换算
  return '<article class="panel comm-post" data-post-id="' + id + '" data-images="' + esc(post.images ?? '') + '">' + cover +
    '<header class="comm-byline">' + avatar(post) +
    '<div><strong>' + authorLabel + '</strong><p class="muted">' + dateLabel(post) + '</p></div>' +
    (visible ? '' : '<span class="badge comm-deleted">已删除</span>') + '</header>' + body + media +
    (snippets.length ? '<div class="comm-post-tags">' + snippets.join('') + '</div>' : '') + (visible ? actions : '') + '</article>';
}

/**
 * 图片灯箱。
 *
 * <p>原先点图片是新开标签页看原图：离开应用、没有顺序、手机上体验尤其差。
 * 灯箱给三样最基本的东西——原地看大图、多图能翻、想走随时能走（Esc / 点背景 / 右上角叉）。
 * 用原生 dialog 是有意为之：焦点圈定和 Esc 都由浏览器保证，不必自己管。
 */
function openLightbox(urls, start = 0) {
  if (!urls.length) return;
  const dialog = document.createElement('dialog');
  dialog.className = 'comm-lightbox';
  dialog.setAttribute('aria-label', '查看帖子图片');
  const many = urls.length > 1;
  dialog.innerHTML = '<figure>' +
    '<img alt="帖子大图">' +
    (many ? '<button type="button" class="lb-nav lb-prev" aria-label="上一张">' + icon('right',22) + '</button>' +
      '<button type="button" class="lb-nav lb-next" aria-label="下一张">' + icon('right',22) + '</button>' +
      '<span class="lb-count" aria-live="polite"></span>' : '') +
    '<button type="button" class="lb-close" aria-label="关闭图片查看">' + icon('close',20) + '</button></figure>';
  const img = dialog.querySelector('img');
  const count = dialog.querySelector('.lb-count');
  let index = Math.min(Math.max(0, start), urls.length - 1);
  const show = step => {
    index = (index + step + urls.length) % urls.length;
    img.src = urls[index];
    if (count) count.textContent = (index + 1) + ' / ' + urls.length;
  };
  show(0);
  dialog.querySelector('.lb-close').onclick = () => dialog.close();
  if (many) {
    dialog.querySelector('.lb-prev').onclick = () => show(-1);
    dialog.querySelector('.lb-next').onclick = () => show(1);
    dialog.addEventListener('keydown', event => {
      if (event.key === 'ArrowLeft') show(-1);
      if (event.key === 'ArrowRight') show(1);
    });
  }
  // 点图片本身不关（用户可能想放大细看），点周围的黑场才关
  dialog.addEventListener('click', event => { if (event.target === dialog) dialog.close(); });
  dialog.addEventListener('close', () => dialog.remove(), {once:true});
  // 灯箱挂在 body 上，SPA 的 hash 导航不会卸载它——页面切了灯箱还罩在上面。
  // 路由一变就关，和用户「返回」的意图一致。
  window.addEventListener('hashchange', () => dialog.close(), {once:true});
  document.body.append(dialog);
  dialog.showModal();
}

function bindPostActions(ctx, region, afterDelete) {
  region.addEventListener('click', event => {
    const card = event.target.closest('[data-post-id]');
    if (card && region.matches('[data-feed]') && !event.target.closest('a,button')) {
      ctx.go('post', card.dataset.postId);
      return;
    }
    const button = event.target.closest('button');
    // 灯箱按钮：图源从卡片上的 data-images 取，起点就是被点的那一张
    if (button?.hasAttribute('data-lightbox')) {
      const urls = tokens(card?.dataset.images).map(imageUrl).filter(Boolean);
      openLightbox(urls, Number(button.dataset.lightbox) || 0);
      return;
    }
    const id = idOf(button?.closest('[data-post-id]')?.dataset.postId);
    if (!id) return;
    if (button.hasAttribute('data-like') || button.hasAttribute('data-favorite')) {
      const favorite = button.hasAttribute('data-favorite');
      const counter = button.querySelector(favorite ? '[data-fav-count]' : '[data-like-count]');
      submit(button, async () => {
        const count = await api('/api/community/posts/' + id + '/' + (favorite ? 'favorite' : 'like'),
          {method:'POST', signal:ctx.signal});
        // 接口只回计数，态由本地翻面：乐观切换比再多一次请求划算，失败时下面会回滚
        const on = !button.classList.contains('is-on');
        button.classList.toggle('is-on', on);
        button.setAttribute('aria-pressed', on ? 'true' : 'false');
        if (counter) counter.textContent = String(count);
        button.setAttribute('aria-label', (favorite ? '收藏，当前 ' : '点赞，当前 ') + count +
          (favorite ? ' 次收藏' : ' 个赞'));
        if (on) {
          button.classList.remove('comm-pulse');
          void button.offsetWidth;
          button.classList.add('comm-pulse');
        }
      }, err => {
        // 失败时不改样式，只提示；计数保持服务端上次的值
        toast(errorText(err));
      });
      return;
    }
    if (button.hasAttribute('data-report')) openReport('POST',id);
    if (button.hasAttribute('data-delete')) confirmDialog('删除帖子',
      '<p>删除后，其他同学将无法查看这条帖子。</p>', '确认删除', async () => {
        await api('/api/community/posts/' + id, { method:'DELETE' });
        toast('帖子已删除');
        if (!ctx.signal.aborted) afterDelete();
      }, true);
  });
}

/**
 * 侧栏：热门话题与活跃同学。
 *
 * <p>原先是拿「当前这一页已经加载进来的帖子」现算，翻到第二页数字就变一次，
 * 本质是假数据——而且用户翻得越多，「热门话题」越失真。
 * 现在单独取一页热度序的帖子来聚合，标题上直接写明口径。
 */
async function renderTrends(element, ctx) {
  let posts = [];
  try {
    const page = await api('/api/community/feed?sort=hot&size=20', { signal:ctx.signal });
    posts = Array.isArray(page?.items) ? page.items : [];
  } catch (err) {
    if (err?.name === 'AbortError') return;
  }
  if (ctx.signal.aborted) return;
  const tags = new Map();
  const authors = new Map();
  for (const post of posts) {
    for (const tag of tokens(post.tags)) tags.set(tag, (tags.get(tag) || 0) + 1);
    const author = idOf(post.authorId);
    if (!author) continue;
    const entry = authors.get(author);
    authors.set(author, {
      name: displayName(post),
      avatar: post.authorAvatar,
      count: (entry?.count || 0) + 1,
    });
  }
  const topTags = [...tags].sort((a, b) => b[1] - a[1]).slice(0, 6);
  const topAuthors = [...authors.values()].sort((a, b) => b.count - a.count).slice(0, 3);
  if (!topTags.length && !topAuthors.length) return;
  element.hidden = false;
  element.innerHTML =
    (topTags.length ? '<section><h3>热门话题</h3><p class="comm-side-note">按互动热度聚合近 20 条</p>' +
      '<div class="comm-side-tags">' +
      topTags.map(([tag]) => '<a class="comm-tag ' + tagClass(tag) + '" href="' + feedLink('', tag) + '"># ' + esc(tag) + '</a>').join('') +
      '</div></section>' : '') +
    (topAuthors.length ? '<section><h3>活跃同学</h3>' +
      '<div class="comm-side-people">' +
      topAuthors.map(person => '<div class="comm-side-person">' + peerAvatar(person.name, person.avatar) +
        '<span>' + esc(person.name) + '</span><span>' + person.count + ' 条</span></div>').join('') +
      '</div></section>' : '');
}

function tabs(view, activeTag, sort = 'latest') {
  const entries = [
    ['', 'latest', '最新'],
    ['', 'hot', '热门'],
    ['partners', 'latest', '找搭子'],
    ['mine', 'latest', '我的帖子'],
    ['favorites', 'latest', '我的收藏'],
  ];
  return '<nav aria-label="社区动态" class="comm-tabs">' + entries.map(([key, order, label]) => {
    const active = key === view && order === sort && !activeTag;
    return '<a href="' + feedLink(key, '', order) + '"' + (active ? ' aria-current="page"' : '') + '>' + label + '</a>';
  }).join('') + '</nav>';
}

const FEED_PAGE_SIZE = 10;

/** 加载态：骨架比「正在加载帖子…」那行灰字更能说明「这里将会出现什么」 */
function feedSkeleton(count = 3) {
  return Array.from({ length: count }, () =>
    '<article class="comm-skeleton" aria-hidden="true">' +
    '<div class="sk-head"><span class="sk sk-avatar"></span><span class="sk sk-line sk-w30"></span></div>' +
    '<span class="sk sk-line"></span><span class="sk sk-line sk-w70"></span>' +
    '<div class="sk-media"></div></article>').join('');
}

async function community(ctx) {
  const rawView = ctx.query.get('view');
  const view = ['partners','mine','favorites'].includes(rawView) ? rawView : '';
  const tag = (ctx.query.get('tag') ?? '').slice(0,200).trim();
  // 热门只对公共信息流有意义：「我的帖子」「我的收藏」本身就该按时间排
  const sort = !view && ctx.query.get('sort') === 'hot' ? 'hot' : 'latest';
  const mine = view === 'mine';
  const partner = view === 'partners';
  const favorites = view === 'favorites';
  const title = mine ? '我的帖子' : favorites ? '我的收藏' : partner ? '搭子动态'
    : sort === 'hot' ? '热门动态' : '全部动态';
  const emptyText = mine ? '你还没有发布帖子。'
    : favorites ? '还没有收藏。看到想留住的内容，点一下书签就能存下来。'
    : partner || tag ? '暂时没有符合筛选条件的帖子。'
    : '还没有社区动态，欢迎发布第一条。';
  const filters = partner ? '<nav class="comm-topics comm-topic-bar" aria-label="搭子类型"><a href="' + feedLink('partners') +
    '"' + (!tag ? ' aria-current="page"' : '') + '>全部</a>' +
    partnerTags.map(label => '<a href="' + feedLink('partners',label) + '"' + (tag===label ? ' aria-current="page"' : '') +
      '>' + label + '</a>').join('') + '</nav>' : '';
  const composeURL = path('publish-post') + (partner ? '?tag=' + encodeURIComponent(tag || '组队') : '');
  const sidebar = '<aside class="comm-sidebar">' + (partner ? '' : '<section class="panel comm-topic-panel">' +
    '<span class="comm-section-icon">' + icon('users',22) + '</span><h2>找搭子</h2>' +
    '<p class="muted">按兴趣筛选，找到可以一起行动的同学。</p><div class="comm-topics">' +
    partnerTags.map(label => '<a href="' + feedLink('partners',label) + '"' + (partner && tag===label ? ' aria-current="page"' : '') +
      '>#' + label + '</a>').join('') + '</div></section>') +
    '<section class="panel comm-side-extra" data-side-extra hidden></section>' +
    '<a class="panel comm-inbox-link" href="' + path('messages') + '">' + icon('chat',20) +
    '<span>一对一私信</span>' + icon('right',15) + '</a></aside>';
  if (!await ctx.show(heading('校园社区','分享校园日常，认识一起学习和活动的同学。',
    '<a class="button" href="' + composeURL + '">' + icon('plus',18) + '发布帖子</a>') +
    tabs(view, tag, sort) + '<div class="comm-layout"><section class="comm-feed" aria-labelledby="feed-title">' +
    '<a class="comm-compose" href="' + composeURL + '"><span class="comm-avatar" aria-hidden="true">' +
      esc(Array.from(ctx.user?.nickname || '我')[0]) + '</span><span>分享今天的校园日常…</span>' +
      '<span class="button secondary">发帖</span></a>' +
    '<div class="comm-section"><h2 id="feed-title">' + title + '</h2>' +
    (tag ? '<a class="comm-tag" href="' + feedLink(view, '', sort) + '"># ' + esc(tag) + ' · 清除筛选</a>' : '') +
    '</div>' + filters + '<div class="comm-card-list" data-feed>' + feedSkeleton() + '</div>' +
    '<p class="comm-end" data-feed-end hidden></p></section>' + sidebar + '</div>')) return;

  const region = ctx.main.querySelector('[data-feed]');
  const sentinel = ctx.main.querySelector('[data-feed-end]');
  const sideExtra = ctx.main.querySelector('[data-side-extra]');
  const state = { cursor: '', hasMore: true, loading: false, loaded: 0 };

  const endpoint = cursor => {
    if (mine) return '/api/community/posts/mine';
    const params = new URLSearchParams({ size: String(FEED_PAGE_SIZE) });
    if (cursor) params.set('cursor', cursor);
    if (favorites) return '/api/community/favorites?' + params.toString();
    params.set('sort', sort);
    if (tag) params.set('tag', tag);
    return '/api/community/feed?' + params.toString();
  };

  /** 兼容两种返回：/posts/mine 仍是数组，/feed 与 /favorites 是分页对象 */
  const normalize = payload => Array.isArray(payload)
    ? { items: payload, nextCursor: null, hasMore: false }
    : { items: payload?.items ?? [], nextCursor: payload?.nextCursor ?? null, hasMore: !!payload?.hasMore };

  const markEnd = () => {
    sentinel.hidden = false;
    sentinel.textContent = state.loaded ? '已经看到全部 ' + state.loaded + ' 条动态' : '';
  };

  const load = async () => {
    if (state.loading || !state.hasMore) return;
    state.loading = true;
    try {
      let collected = [];
      // 「找搭子·全部」在后端没有「标签属于任一」的条件，只能取一页再筛。
      // 允许连取 3 页，免得某一页恰好全是非搭子内容时看起来像卡住了。
      for (let attempt = 0; attempt < 3 && state.hasMore; attempt++) {
        const result = normalize(await api(endpoint(state.cursor), { signal:ctx.signal }));
        if (ctx.signal.aborted) return;
        state.cursor = result.nextCursor;
        state.hasMore = result.hasMore;
        const items = partner && !tag
          ? result.items.filter(post => tokens(post.tags).some(label => partnerTags.includes(label)))
          : result.items;
        collected = collected.concat(items);
        if (collected.length) break;
      }
      if (!state.loaded) region.innerHTML = '';
      if (collected.length) {
        region.insertAdjacentHTML('beforeend', collected.map(post => postCard(ctx, post, { view })).join(''));
        state.loaded += collected.length;
      }
      if (!state.loaded && !state.hasMore) region.innerHTML = status(emptyText);
      if (state.hasMore) {
        sentinel.hidden = false;
        sentinel.textContent = '正在加载更多…';
      } else {
        markEnd();
      }
    } catch (err) {
      if (err?.name === 'AbortError' || ctx.signal.aborted) return;
      region.innerHTML = status(esc(errorText(err)));
      sentinel.hidden = true;
    } finally {
      state.loading = false;
    }
  };

  bindPostActions(ctx, region, () => ctx.refresh());
  if (sideExtra) void renderTrends(sideExtra, ctx);

  const observer = new IntersectionObserver(entries => {
    if (entries.some(entry => entry.isIntersecting)) void load();
  }, { rootMargin: '240px 0px' });
  observer.observe(sentinel);
  ctx.signal.addEventListener('abort', () => observer.disconnect(), { once:true });
  await load();
}

async function postDetail(ctx) {
  const id = idOf(ctx.args[0]);
  const back = '<a class="button secondary" href="' + feedLink() + '">返回社区</a>';
  if (!await ctx.show('<div class="comm-reader">' + heading('帖子详情','',back) + '<div class="comm-detail" data-detail>' + status('正在加载帖子…') + '</div></div>')) return;
  const region = ctx.main.querySelector('[data-detail]');
  if (!id) {
    region.innerHTML = status('帖子编号无效。');
    return;
  }
  // 有了 GET /posts/{id} 就不必再拉一遍全量 feed 去找这一条
  let post;
  try {
    post = await api('/api/community/posts/' + id, { signal:ctx.signal });
  } catch (err) {
    if (ctx.signal.aborted) return;
    if (err?.name === 'AbortError') return;
    region.innerHTML = status('这条帖子已删除或不可查看。');
    return;
  }
  if (ctx.signal.aborted) return;
  if (!post) {
    region.innerHTML = status('这条帖子已删除或不可查看。');
    return;
  }
  region.innerHTML = postCard(ctx, post, { detail:true }) +
    '<section class="panel comm-comment-section" aria-labelledby="comments-title" tabindex="-1"><h2 id="comments-title">全部评论</h2><div data-comments>' +
    status('正在加载评论…') + '</div></section>';
  bindPostActions(ctx,region,() => ctx.go('community'));
  const commentsSection = region.querySelector('.comm-comment-section');
  region.querySelector('[data-comments-link]').onclick = event => {
    event.preventDefault();
    commentsSection.focus();
    commentsSection.scrollIntoView({block:'start'});
  };
  const commentRegion = commentsSection.querySelector('[data-comments]');
  const load = async () => {
    const list = await api('/api/community/posts/' + id + '/comments', { signal:ctx.signal });
    if (ctx.signal.aborted) return;
    renderComments(ctx,commentRegion,id,list,load);
    region.querySelector('[data-comment-count]').textContent = String(list.length);
  };
  try { await load(); } catch (err) {
    if (!ctx.signal.aborted) commentRegion.innerHTML = status(esc(errorText(err)));
  }
}

function renderComments(ctx, region, id, comments, reload) {
  const commentMap = new Map(comments.map(item => [idOf(item.id), item]));
  region.innerHTML = '<div class="comm-comments">' + (comments.length ? comments.map(comment => {
    const parent = commentMap.get(idOf(comment.replyToId));
    return '<article class="comm-comment"><header class="comm-byline">' + avatar(comment) +
      '<strong>' + esc(displayName(comment)) + '</strong><span class="muted">' + dateLabel(comment) + '</span></header>' +
      '<p class="comm-copy">' + (parent ? '<strong class="comm-reply-byline">回复 ' + esc(displayName(parent)) + ' </strong>' : '') +
      esc(comment.content) + '</p><button class="button quiet" type="button" data-reply="' + idOf(comment.id) + '">回复</button></article>';
  }).join('') : '<p class="muted">还没有评论。</p>') + '</div><form class="fields comm-comment-form">' +
    '<label class="field"><span data-comment-label>发表评论</span><textarea name="content" maxlength="500" rows="3" required></textarea></label>' +
    '<p class="form-error" role="alert" hidden></p><div class="comm-actions"><button type="submit" class="button">发送评论</button>' +
    '<button type="button" class="button secondary" data-reset-reply hidden>取消回复</button></div></form>';
  const form = region.querySelector('form');
  const label = form.querySelector('[data-comment-label]');
  const cancel = form.querySelector('[data-reset-reply]');
  const error = form.querySelector('.form-error');
  let replyToId = null;
  cancel.onclick = () => {
    replyToId = null;
    label.textContent = '发表评论';
    cancel.hidden = true;
  };
  region.querySelectorAll('[data-reply]').forEach(button => {
    button.onclick = () => {
      replyToId = idOf(button.dataset.reply);
      label.textContent = '回复 ' + displayName(commentMap.get(replyToId));
      cancel.hidden = false;
      form.elements.content.focus();
    };
  });
  form.onsubmit = event => {
    event.preventDefault();
    error.hidden = true;
    submit(form.querySelector('[type="submit"]'), async () => {
      const content = form.elements.content.value.trim();
      if (!content) throw inputError('请输入评论内容。');
      await api('/api/community/posts/' + id + '/comments', {method:'POST',body:{content,replyToId},signal:ctx.signal});
      form.reset();
      cancel.click();
      toast('评论已发布');
      await reload();
    }, err => failure(error,err));
  };
}

async function postEditor(ctx) {
  const editing = ctx.route === 'edit-post';
  const id = idOf(ctx.args[0]);
  const back = '<a href="' + (editing && id ? path('post',id) : feedLink()) + '" class="button secondary">取消</a>';
  const title = editing ? '编辑帖子' : '发布帖子';
  if (!await ctx.show(heading(title,'',back) + '<section class="panel comm-editor" data-editor>' + status('正在加载…') + '</section>')) return;
  const editor = ctx.main.querySelector('[data-editor]');
  let post;
  if (editing) {
    const mine = id ? await api('/api/community/posts/mine',{signal:ctx.signal}) : [];
    if (ctx.signal.aborted) return;
    post = mine.find(item => idOf(item.id) === id && item.status === 'VISIBLE');
    if (!post) {
      editor.innerHTML = status('这条帖子不可编辑。');
      return;
    }
  }
  const tags = post?.tags ?? ctx.query.get('tag')?.slice(0,200) ?? '';
  editor.innerHTML = '<form class="fields comm-editor-form">' +
    '<label class="field">帖子内容<textarea name="content" rows="7" maxlength="2000" required placeholder="分享校园日常，或邀请同学一起行动">' +
    esc(post?.content ?? '') + '</textarea></label>' +
    '<label class="field">标签<input name="tags" maxlength="200" placeholder="例如：运动，组队" value="' + esc(tags) + '"></label>' +
    '<div class="comm-topics" aria-label="添加常用标签">' +
    partnerTags.map(label => '<button type="button" data-add-tag="' + label + '"># ' + label + '</button>').join('') + '</div>' +
    '<label class="field">上传图片<input type="file" name="files" accept=".jpg,.jpeg,.png,.gif,.webp" multiple>' +
    '<small class="muted">每张最多 5 MB，支持 JPG、PNG、GIF、WebP。</small></label>' +
    (post?.images ? '<label class="comm-check"><input type="checkbox" name="keepImages" checked>保留已有图片</label>' : '') +
    '<p class="form-error" role="alert" hidden></p><div class="comm-actions">' +
    '<button class="button" type="submit">' + (editing ? '保存修改' : '发布帖子') + '</button></div></form>';
  const form = editor.querySelector('form');
  const error = form.querySelector('.form-error');
  const fileInput = form.elements.files;
  const uploaded = new Map();
  fileInput.onchange = () => uploaded.clear();
  form.querySelectorAll('[data-add-tag]').forEach(button => {
    button.onclick = () => {
      const input = form.elements.tags;
      const next = [...new Set([...tokens(input.value),button.dataset.addTag])].join(',');
      if (next.length <= input.maxLength) input.value = next;
    };
  });
  form.onsubmit = event => {
    event.preventDefault();
    const button = form.querySelector('[type="submit"]');
    error.hidden = true;
    submit(button, async () => {
      const content = form.elements.content.value.trim();
      if (!content) throw inputError('请输入帖子内容。');
      const files = Array.from(fileInput.files);
      if (files.some(file => file.size === 0 || file.size > 5*1024*1024 || !/\.(jpe?g|png|gif|webp)$/i.test(file.name))) {
        throw inputError('请选择非空且不超过 5 MB 的 JPG、PNG、GIF 或 WebP 图片。');
      }
      const images = form.elements.keepImages?.checked ? tokens(post.images) : [];
      fileInput.disabled = true;
      try {
        for (const [index,file] of files.entries()) {
          if (!uploaded.has(index)) uploaded.set(index,await uploadImage(file,ctx.signal));
          images.push(uploaded.get(index));
        }
      } finally {
        fileInput.disabled = false;
      }
      if (images.join(',').length > 1000) throw inputError('图片太多，请减少图片数量。');
      const saved = await api('/api/community/posts' + (editing ? '/' + id : ''), {
        method:editing ? 'PUT' : 'POST', body:{content,images:images.join(','),tags:tokens(form.elements.tags.value).join(',')},
        signal:ctx.signal,
      });
      if (ctx.signal.aborted) return;
      toast(editing ? '帖子已更新' : '帖子已发布');
      ctx.go('post',idOf(saved.id));
    }, err => failure(error,err));
  };
}

/** 通知的去处与按钮文案：三类 refId 语义不同，集中在一处判断免得各写一遍 */
function noticeTarget(n) {
  // 汇总通知没有 refId，它代表「今天还有几条」，去处只能是大厅
  if (n.type === 'BOUNTY_MATCH_DIGEST') {
    return {href: path('bounties'), route: 'bounties', label: '去悬赏大厅'};
  }
  const ref = idOf(n.refId);
  if (!ref) return null;
  if (disputeNotices.has(n.type)) {
    return {href: path('order', ref), route: 'order/' + ref, label: '去看争议'};
  }
  if (orderNotices.has(n.type)) {
    return {href: path('order', ref), route: 'order/' + ref,
      label: n.type === 'BOUNTY_EXPIRED' ? '处理悬赏' : '查看订单'};
  }
  if (inviteNotices.has(n.type)) return {href: path('trade', ref), route: 'trade/' + ref, label: '查看邀请'};
  if (juryNotices.has(n.type)) {
    return {href: path('jury', 'case', ref), route: 'jury/case/' + ref, label: '去评审'};
  }
  if (matchNotices.has(n.type)) return {href: path('trade', ref), route: 'trade/' + ref, label: '去看看'};
  if (inviteStateNotices.has(n.type)) {
    // 带查询串的地址：落到「我发出的」那一栏，而不是默认的收件箱
    return {href: path('invites') + '?box=sent', route: 'invites', label: '查看发出的邀请'};
  }
  return null;
}

function notificationCard(n) {
  const type = Object.hasOwn(noticeTypes,n.type) ? noticeTypes[n.type] : '站内通知';
  const target = noticeTarget(n);
  return '<article class="panel comm-notification' + (n.read ? '' : ' comm-unread') + '" data-notice-id="' + idOf(n.id) + '">' +
    '<div class="comm-section-icon">' + icon('bell',20) + '</div><div class="comm-notice-copy"><div class="comm-notice-meta"><h2>' + type +
    '</h2><span class="badge ' + (n.read ? 'comm-read-badge' : 'comm-unread-badge') + '">' + (n.read ? '已读' : '未读') +
    '</span><span class="muted">' + dateLabel(n) + '</span></div><p>' + esc(n.content) + '</p>' +
    (target ? '<a href="' + target.href + '" data-notification-target data-notice-route="' + esc(target.route) + '">'
      + target.label + ' ' + icon('arrow',16) + '</a>' : '') + '</div>' +
    (n.read ? '' : '<button type="button" class="button quiet" data-mark-read>标记已读</button>') + '</article>';
}

async function notifications(ctx) {
  const unreadOnly = ctx.query.get('view') === 'unread';
  const base = path('notifications');
  if (!await ctx.show(heading('站内通知','查看交易进度和平台消息。') +
    '<div class="comm-detail"><nav class="comm-tabs" aria-label="通知筛选"><a href="' + base + '"' +
    (unreadOnly ? '' : ' aria-current="page"') + '>全部通知</a><a href="' + base + '?view=unread"' +
    (unreadOnly ? ' aria-current="page"' : '') + '>未读</a></nav><div class="comm-card-list" data-notifications>' +
    status('正在加载通知…') + '</div></div>')) return;
  const list = ctx.main.querySelector('[data-notifications]');
  let items = await api('/api/notify',{signal:ctx.signal});
  if (ctx.signal.aborted) return;
  ctx.syncNotifications(items);
  const marking = new Map();
  const render = () => {
    const filtered = unreadOnly ? items.filter(item => !item.read) : items;
    list.innerHTML = filtered.length ? filtered.map(notificationCard).join('') :
      status(unreadOnly ? '没有未读通知。' : '暂时没有通知。');
  };
  window.addEventListener('notifications-refresh', event => {
    const next = event.detail;
    const newReadStates = new Map(next.map(item => [item.id,item.read]));
    const changed = items.some(item => newReadStates.get(item.id) !== item.read);
    const knownIds = new Set(items.map(item => item.id));
    const arrivals = next.filter(item => !knownIds.has(item.id));
    items = next;
    if (changed) {
      render();
      return;
    }
    const visible = unreadOnly ? arrivals.filter(item => !item.read) : arrivals;
    if (!visible.length) return;
    list.querySelector('.comm-empty')?.remove();
    list.insertAdjacentHTML('afterbegin', visible.map(notificationCard).join(''));
  }, {signal:ctx.signal});
  async function markRead(item) {
    if (item.read) return;
    if (!marking.has(item.id)) {
      marking.set(item.id,api('/api/notify/' + item.id + '/read', { method:'POST',signal:ctx.signal })
        .then(() => {
          const current = items.find(notice => notice.id === item.id);
          if (current) current.read = true;
          ctx.syncNotifications(items);
        })
        .finally(() => marking.delete(item.id)));
    }
    await marking.get(item.id);
  }
  list.onclick = event => {
    const target = event.target.closest('[data-notification-target]');
    const button = event.target.closest('[data-mark-read]');
    const item = items.find(n => idOf(n.id) === idOf((target || button)?.closest('[data-notice-id]')?.dataset.noticeId));
    if (!item) return;
    if (button) {
      submit(button, async () => {
        await markRead(item);
        if (!ctx.signal.aborted) render();
      });
      return;
    }
    if (!target || item.read || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey || event.button !== 0) return;
    event.preventDefault();
    // 直接跟随卡片声明的地址：有的通知要带查询串（例如 ?box=sent），
    // 用「路由名 + 参数」拼不出来，硬拼迟早漏掉某一种
    const destination = target.getAttribute('href');
    markRead(item).catch(error => {
      if (!ctx.signal.aborted) toast(errorText(error));
    }).finally(() => {
      if (!ctx.signal.aborted && destination) location.hash = destination;
    });
  };
  render();
}

const pages = {
  community, post:postDetail, 'publish-post':postEditor, 'edit-post':postEditor,
  messages: renderMessages, notifications,
};

export async function renderCommunication(ctx) {
  await pages[ctx.route]?.(ctx);
}
