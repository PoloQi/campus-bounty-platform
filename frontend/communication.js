import { api, ApiError, esc, icon, dateTime, imageUrl, uploadImage, toast, errorText, routeHref, sessionToken } from './core.js';

const peerNames = new Map();
const peerLabel = id => peerNames.get(id) || '同学 #' + id;

const partnerTags = ['考研', '运动', '组队', '拼车'];
const noticeTypes = {
  ORDER_CREATED: '服务收到新订单', ORDER_ACCEPTED: '悬赏已被接单',
  BOUNTY_EXPIRED: '悬赏已过接单截止时间',
  ORDER_DELIVERED: '订单已交付', ORDER_COMPLETED: '订单已完成', ORDER_CANCELLED: '订单已取消',
  APPEAL_CREATED: '订单发起申诉', APPEAL_WITHDRAWN: '订单申诉已撤回',
  APPEAL_RESOLVED: '申诉已处理', ORDER_ARBITRATED: '订单仲裁结果', REPORT_HANDLED: '举报处理结果',
  BOUNTY_INVITE: '收到定向悬赏邀请',
  JURY_INVITE: '评审邀请',
  BOUNTY_MATCH: '有新悬赏符合订阅',
  BOUNTY_MATCH_DIGEST: '今日订阅汇总',
  INVITE_REJECTED: '邀请被拒绝',
  INVITE_EXPIRED: '邀请已过期',
  INVITE_WITHDRAWN: '邀请已撤回',
};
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
const displayName = (record) => record.authorNickname || '用户 ' + record.authorId;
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
const convTime = value => {
  if (!value) return '';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '';
  const now = new Date();
  const pad = number => String(number).padStart(2,'0');
  const sameDay = date.getFullYear() === now.getFullYear()
    && date.getMonth() === now.getMonth() && date.getDate() === now.getDate();
  return sameDay ? pad(date.getHours()) + ':' + pad(date.getMinutes())
    : pad(date.getMonth() + 1) + '-' + pad(date.getDate());
};
function peerAvatar(name, avatarValue) {
  const label = String(name || '同学');
  const src = imageUrl(avatarValue);
  return '<span class="comm-avatar" aria-hidden="true"><span>' + esc(Array.from(label)[0] || '同') + '</span>' +
    (src ? '<img src="' + esc(src) + '" alt="" loading="lazy">' : '') + '</span>';
}
const inputError = message => new ApiError(message,400);
const path = (name, ...args) => esc(routeHref(name, ...args));
const feedLink = (view = '', tag = '') => {
  const query = new URLSearchParams();
  if (view) query.set('view', view);
  if (tag) query.set('tag', tag);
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
  const snippets = tags.map(tag => '<a class="comm-tag" href="' + feedLink(view === 'partners' ? view : '', tag) + '"># ' + esc(tag) + '</a>');
  const originalContent = String(post.content ?? '');
  const content = detail || originalContent.length <= 250 ? originalContent : originalContent.slice(0,250) + '…';
  const body = '<p class="comm-copy">' + esc(content) + '</p>';
  const media = imgs.length ? '<div class="comm-images">' + imgs.map((url, index) =>
    '<a href="' + esc(url) + '" target="_blank" rel="noopener noreferrer" aria-label="查看帖子图片 ' + (index + 1) +
    '"><img src="' + esc(url) + '" alt="帖子图片 ' + (index + 1) + '" loading="lazy"></a>').join('') + '</div>' : '';
  const actions = '<div class="comm-actions comm-post-actions">' +
    '<button class="button quiet" type="button" data-like aria-label="点赞或取消点赞，当前 ' + badgeText(post.likeCount) +
    ' 个赞">' + icon('heart',17) + '<span data-like-count>' + badgeText(post.likeCount) + '</span></button>' +
    (detail ? '<a class="button quiet" href="' + href + '" data-comments-link>' + icon('chat',17) + '<span data-comment-count>' +
     badgeText(post.commentCount) + '</span> 条评论</a>' : '<a class="button quiet" href="' + href + '">' +
     icon('chat',17) + badgeText(post.commentCount) + ' 条评论</a>') +
    (mine ? '<a class="button quiet" href="' + path('edit-post',id) + '">编辑</a><button class="button quiet comm-danger-text" data-delete type="button">删除</button>' :
      (author ? '<a class="button quiet comm-secondary" href="' + path('messages',author) + '">私信</a>' : '') +
      '<button class="button quiet comm-secondary" data-report type="button">举报</button>') + '</div>';
  const authorName = esc(displayName(post));
  const authorLabel = detail && author && !mine ? '<a href="' + path('reviews', author) + '">' + authorName + '</a>' : authorName;
  return '<article class="panel comm-post" data-post-id="' + id + '"><header class="comm-byline">' + avatar(post) +
    '<div><strong>' + authorLabel + '</strong><p class="muted">' + dateLabel(post) + '</p></div>' +
    (visible ? '' : '<span class="badge comm-deleted">已删除</span>') + '</header>' + body + media +
    (snippets.length ? '<div class="comm-post-tags">' + snippets.join('') + '</div>' : '') + (visible ? actions : '') + '</article>';
}

function bindPostActions(ctx, region, afterDelete) {
  region.addEventListener('click', event => {
    const card = event.target.closest('[data-post-id]');
    if (card && region.matches('[data-feed]') && !event.target.closest('a,button')) {
      ctx.go('post', card.dataset.postId);
      return;
    }
    const button = event.target.closest('button');
    const id = idOf(button?.closest('[data-post-id]')?.dataset.postId);
    if (!id) return;
    if (button.hasAttribute('data-like')) {
      submit(button, async () => {
        const count = await api('/api/community/posts/' + id + '/like', {method:'POST', signal:ctx.signal});
        button.querySelector('[data-like-count]').textContent = String(count);
        button.setAttribute('aria-label', '点赞或取消点赞，当前 ' + count + ' 个赞');
      });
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

function renderSideExtra(element, posts) {
  const tags = new Map();
  const authors = new Map();
  for (const post of posts) {
    for (const tag of tokens(post.tags)) tags.set(tag, (tags.get(tag) || 0) + 1);
    const name = displayName(post);
    authors.set(name, (authors.get(name) || 0) + 1);
  }
  const topTags = [...tags].sort((a, b) => b[1] - a[1]).slice(0, 6);
  const topAuthors = [...authors].sort((a, b) => b[1] - a[1]).slice(0, 3);
  if (!topTags.length && !topAuthors.length) return;
  element.hidden = false;
  element.innerHTML =
    (topTags.length ? '<section><h3>热门话题</h3><div class="comm-side-tags">' +
      topTags.map(([tag]) => '<a class="comm-tag" href="' + feedLink('', tag) + '"># ' + esc(tag) + '</a>').join('') +
      '</div></section>' : '') +
    (topAuthors.length ? '<section><h3>活跃同学</h3><div class="comm-side-people">' +
      topAuthors.map(([name, count]) => '<div class="comm-side-person"><span class="comm-avatar" aria-hidden="true">' +
        esc(Array.from(name)[0] || '同') + '</span><span>' + esc(name) + '</span><span>' + count + ' 条</span></div>').join('') +
      '</div></section>' : '');
}

function tabs(view, activeTag) {
  const entries = [
    ['', '最新动态'],
    ['partners', '找搭子'],
    ['mine', '我的帖子'],
  ];
  return '<nav aria-label="社区动态" class="comm-tabs">' + entries.map(([key,label]) =>
    '<a href="' + feedLink(key) + '"' + (key === view && !activeTag ? ' aria-current="page"' : '') + '>' + label + '</a>').join('') + '</nav>';
}

async function community(ctx) {
  const view = ['partners','mine'].includes(ctx.query.get('view')) ? ctx.query.get('view') : '';
  const tag = (ctx.query.get('tag') ?? '').slice(0,200).trim();
  const mine = view === 'mine';
  const partner = view === 'partners';
  const endpoint = '/api/community/posts' + (mine ? '/mine' : tag ? '?tag=' + encodeURIComponent(tag) : '');
  const title = mine ? '我的帖子' : partner ? '搭子动态' : '全部动态';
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
    tabs(view, tag) + '<div class="comm-layout"><section class="comm-feed" aria-labelledby="feed-title">' +
    '<a class="comm-compose" href="' + composeURL + '"><span class="comm-avatar" aria-hidden="true">' +
      esc(Array.from(ctx.user?.nickname || '我')[0]) + '</span><span>分享今天的校园日常…</span>' +
      '<span class="button secondary">发帖</span></a>' +
    '<div class="comm-section"><h2 id="feed-title">' + title + '</h2>' +
    (tag && !partner ? '<a class="comm-tag" href="' + feedLink(view) + '"># ' + esc(tag) + ' · 清除筛选</a>' : '') +
    '</div>' + filters + '<div class="comm-card-list" data-feed>' + status('正在加载帖子…') + '</div></section>' + sidebar + '</div>')) return;
  const region = ctx.main.querySelector('[data-feed]');
  const raw = await api(endpoint, { signal:ctx.signal });
  if (ctx.signal.aborted) return;
  const posts = raw.filter(post => {
    const labels = tokens(post.tags);
    return tag ? labels.includes(tag) : !partner || labels.some(label => partnerTags.includes(label));
  });
  region.innerHTML = posts.length ? posts.map(post => postCard(ctx,post,{ view })).join('') +
      '<p class="comm-end">已经看到全部 ' + posts.length + ' 条动态</p>' :
    status(mine ? '你还没有发布帖子。' : partner || tag ? '暂时没有符合筛选条件的帖子。' : '还没有社区动态，欢迎发布第一条。');
  const sideExtra = ctx.main.querySelector('[data-side-extra]');
  if (sideExtra) renderSideExtra(sideExtra, posts);
  bindPostActions(ctx,region,() => ctx.refresh());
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
  // The community API exposes a feed and comments, but has no individual GET post endpoint.
  const posts = await api('/api/community/posts', { signal:ctx.signal });
  if (ctx.signal.aborted) return;
  const post = posts.find(item => idOf(item.id) === id);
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

function chatPanel(peer) {
  if (!peer) return '<section class="panel comm-chat-empty">' + icon('chat',28) +
    '<h2>从帖子或交易发起私信</h2><p class="muted">在左侧搜索同学昵称，或从帖子、交易详情发起私信。</p>' +
    '<div class="toolbar"><a class="button" href="' + path('community') + '">去社区</a>' +
    '<a class="button secondary" href="' + path('orders','buyer') + '">查看我的交易</a></div></section>';
  return '<section class="panel comm-chat-window"><header class="comm-chat-head"><div class="comm-byline"><span data-peer-avatar>' + peerAvatar(peerLabel(peer),null) + '</span>' +
    '<div><h2 data-peer-name>' + esc(peerLabel(peer)) + '</h2><span class="muted" data-chat-status role="status">正在连接…</span></div></div>' +
    '<button type="button" class="button quiet" data-chat-refresh title="更新聊天记录">' + icon('clock',16) + '刷新记录</button></header>' +
    '<div class="comm-chat-history" data-history role="log" aria-label="聊天记录">' + status('正在加载历史消息…') + '</div>' +
    '<form class="fields comm-chat-send"><label class="field">消息 <textarea name="message" rows="2" maxlength="1000" required placeholder="输入消息"></textarea></label>' +
    '<p class="form-error" role="alert" hidden></p><div class="comm-actions"><button type="submit" class="button" disabled>发送</button>' +
    '<button type="button" class="button secondary" data-reconnect hidden>重新连接</button></div></form></section>';
}

async function messages(ctx) {
  const self = ownerId(ctx);
  const requested = idOf(ctx.args[0]);
  const peer = requested !== self ? requested : null;
  const live = () => !ctx.signal.aborted;
  const recent = new Map();
  let conversationStatus = '正在加载最近会话…';
  let conversationsRequested = false;
  let searchTimer;
  let searchController;
  let searchKeyword = '';
  if (!await ctx.show(heading('一对一私信','和同学确认交付细节，聊天记录会保留。') +
    '<div class="comm-layout comm-chat"><aside class="panel comm-chat-sidebar">' +
    '<form class="fields comm-peer-search" role="search" data-peer-search>' +
    '<label class="field"><span>搜索同学</span><input type="search" name="keyword" maxlength="30" autocomplete="off" placeholder="输入昵称查找同学" aria-controls="peer-results"></label>' +
    '<div class="comm-peer-results" id="peer-results" data-peer-results aria-live="polite" hidden></div>' +
    '</form>' +
    '<nav aria-label="最近会话"><h2>最近会话</h2><div data-peers></div></nav>' +
    '</aside>' + chatPanel(peer) + '</div>')) return;
  const peerLinks = ctx.main.querySelector('[data-peers]');
  const searchForm = ctx.main.querySelector('[data-peer-search]');
  const searchResults = ctx.main.querySelector('[data-peer-results]');
  function renderPeerHeader() {
    if (!peer) return;
    const name = ctx.main.querySelector('[data-peer-name]');
    const avatarSlot = ctx.main.querySelector('[data-peer-avatar]');
    if (name) name.textContent = peerLabel(peer);
    if (avatarSlot) avatarSlot.innerHTML = peerAvatar(peerLabel(peer),recent.get(peer)?.avatar);
  }
  function renderPeers() {
    const known = [...recent.keys()].filter(id => recent.get(id).lastMessageId > 0)
      .sort((a,b) => recent.get(b).lastMessageId - recent.get(a).lastMessageId);
    const visible = peer && !known.includes(peer) ? [peer,...known] : known;
    peerLinks.innerHTML = visible.length ? visible.map(id => {
      const conversation = recent.get(id) || {};
      const label = peerLabel(id);
      const preview = conversation.preview
        ? (conversation.fromId === self ? '我：' : '') + conversation.preview : '还没有消息';
      return '<a class="comm-conv" href="' + path('messages',id) + '"' +
        (id === peer ? ' aria-current="page"' : '') + '>' + peerAvatar(label,conversation.avatar) +
        '<span class="comm-conv-copy"><span class="comm-conv-top"><strong>' + esc(label) + '</strong>' +
        '<time>' + esc(convTime(conversation.at)) + '</time></span>' +
        '<span class="comm-conv-preview">' + esc(preview) + '</span></span></a>';
    }).join('') : '<p class="muted">' + conversationStatus + '</p>';
  }
  function rememberProfile(id, patch) {
    if (!id || id === self) return;
    recent.set(id,{...recent.get(id),...patch});
  }
  function rememberPeer(id, lastMessageId, patch = {}) {
    if (!id || id === self || !lastMessageId) return false;
    const current = recent.get(id);
    if (current && lastMessageId <= current.lastMessageId) return false;
    recent.set(id,{...current,...patch,lastMessageId});
    return true;
  }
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
      return '<a class="comm-peer-result" href="' + path('messages',id) + '">' + peerAvatar(name,item.avatar) +
        '<span class="comm-peer-copy"><strong>' + esc(name) + '</strong><small>' +
        esc(item.bio || '这位同学还没有填写简介') + '</small></span></a>';
    }).join('');
  }
  function runSearch(keyword) {
    searchKeyword = keyword;
    if (!keyword) { closeSearch(); return; }
    searchController?.abort();
    searchController = new AbortController();
    const controller = searchController;
    searchResults.hidden = false;
    searchResults.innerHTML = '<p class="muted">正在搜索…</p>';
    api('/api/users/search?keyword=' + encodeURIComponent(keyword),{signal:controller.signal})
      .then(items => renderSearchResults(Array.isArray(items) ? items : [],keyword))
      .catch(err => {
        if (controller.signal.aborted || !live() || keyword !== searchKeyword) return;
        searchResults.hidden = false;
        searchResults.innerHTML = '<p class="muted">' + esc(errorText(err)) + '</p>';
      });
  }
  if (searchForm) {
    searchForm.elements.keyword.addEventListener('input', event => {
      const keyword = event.currentTarget.value.trim();
      clearTimeout(searchTimer);
      if (!keyword) { searchKeyword = ''; closeSearch(); return; }
      searchTimer = setTimeout(() => runSearch(keyword),280);
    });
    searchForm.addEventListener('submit', event => {
      event.preventDefault();
      searchResults?.querySelector('a.comm-peer-result')?.click();
    });
    searchForm.addEventListener('keydown', event => {
      if (event.key === 'Escape') closeSearch();
    });
  }
  async function loadConversations() {
    conversationsRequested = true;
    try {
      const conversations = await api('/api/chat/conversations',{signal:ctx.signal});
      if (!live()) return;
      for (const conversation of conversations) {
        const id = idOf(conversation.peerId);
        if (!id) continue;
        if (conversation.nickname) peerNames.set(id,conversation.nickname);
        rememberProfile(id,{nickname:conversation.nickname,avatar:conversation.avatar});
        rememberPeer(id,idOf(conversation.lastMessageId),{
          preview:conversation.lastMessage,at:conversation.lastMessageAt,
          fromId:idOf(conversation.lastMessageFromId),
        });
      }
      conversationStatus = '还没有最近会话。';
    } catch {
      if (!live()) return;
      conversationStatus = '最近会话加载失败，请重新打开私信。';
    }
    renderPeers();
    renderPeerHeader();
    if (!peer && live()) {
      const latest = [...recent.keys()].filter(id => recent.get(id).lastMessageId > 0)
        .sort((a, b) => recent.get(b).lastMessageId - recent.get(a).lastMessageId)[0];
      if (latest) { ctx.go('messages', latest); return; }
    }
  }
  renderPeers();

  const form = ctx.main.querySelector('.comm-chat-send');
  const send = form?.querySelector('[type="submit"]');
  const reconnect = form?.querySelector('[data-reconnect]');
  const error = form?.querySelector('.form-error');
  const statusText = ctx.main.querySelector('[data-chat-status]');
  const history = ctx.main.querySelector('[data-history]');
  const refresh = ctx.main.querySelector('[data-chat-refresh]');
  const savedMessages = new Map();
  let socket;
  let pending;
  let httpSending = false;
  let requestSequence = 0;
  let historyLoaded = false;
  const connected = () => socket?.readyState === WebSocket.OPEN;
  const connectionLabel = () => connected() ? '实时连接已建立'
    : socket?.readyState === WebSocket.CONNECTING ? '正在连接…' : '连接已断开';
  function setState(label, offerReconnect = false) {
    if (!form || !live()) return;
    statusText.textContent = label;
    send.disabled = Boolean(pending) || httpSending;
    reconnect.hidden = !offerReconnect;
  }
  function showHistory() {
    historyLoaded = true;
    const list = [...savedMessages.values()].sort((a,b) => a.id - b.id);
    history.innerHTML = list.length ? list.map(item => {
      const own = idOf(item.fromId) === self;
      return '<article class="comm-message' + (own ? ' comm-message-own' : '') + '"><span class="muted">' +
        (own ? '你' : esc(peerLabel(idOf(item.fromId)))) + ' · ' + dateLabel(item) + '</span><p class="comm-copy">' +
        esc(item.content) + '</p></article>';
    }).join('') : status('这段会话还没有消息。');
    history.scrollTop = history.scrollHeight;
  }
  async function loadHistory() {
    const list = await api('/api/chat/history?withUserId=' + peer,{signal:ctx.signal});
    if (!live()) return;
    const last = list.at(-1);
    if (rememberPeer(peer,idOf(last?.id),{preview:last?.content,at:last?.createdAt,fromId:idOf(last?.fromId)})) renderPeers();
    for (const item of list) savedMessages.set(idOf(item.id),item);
    showHistory();
    if (!connected()) setState('消息已同步');
  }
  function showSavedMessage(frame) {
    const messageId = idOf(frame.id);
    if (!messageId || savedMessages.has(messageId)) return;
    savedMessages.set(messageId,frame);
    showHistory();
  }
  function onFailure(err) {
    if (!live() || err?.name === 'AbortError') return;
    if (error) failure(error,err);
  }
  function showHistoryError(err) {
    onFailure(err);
    if (live() && !historyLoaded) history.innerHTML = status('聊天记录加载失败，请点击刷新记录重试。');
  }
  function clearPending() {
    if (!pending) return;
    clearTimeout(pending.timer);
    pending = null;
  }
  function finishSend(err) {
    clearPending();
    setState(connected() ? '实时连接已建立' : '连接已断开',!connected());
    if (err) onFailure(err);
  }
  async function sendByHttp(text) {
    if (!peer) return;
    httpSending = true;
    setState('正在发送…');
    try {
      const saved = await api('/api/chat/messages',{method:'POST',body:{toId:peer,content:text}});
      if (!live()) return;
      const messageId = idOf(saved?.id);
      if (messageId) {
        savedMessages.set(messageId,saved);
        showHistory();
        if (rememberPeer(peer,messageId,{preview:saved.content,at:saved.createdAt,fromId:self})) renderPeers();
      }
      if (form.elements.message.value.trim() === text) form.reset();
      setState(connectionLabel());
    } catch (err) {
      onFailure(err);
      setState(connectionLabel(),!connected());
    } finally {
      httpSending = false;
      if (form) send.disabled = Boolean(pending);
    }
  }
  function connect() {
    if (!live() || socket?.readyState === WebSocket.CONNECTING || connected()) return;
    const token = sessionToken();
    if (!token) {
      void loadConversations();
      if (peer) loadHistory().catch(showHistoryError);
      return;
    }
    const url = new URL('/ws/chat',location.origin);
    url.protocol = location.protocol === 'https:' ? 'wss:' : 'ws:';
    url.searchParams.set('token',token);
    setState('正在连接…');
    try {
      socket = new WebSocket(url);
    } catch (err) {
      setState('连接失败',true);
      onFailure(err);
      if (!conversationsRequested) void loadConversations();
      if (peer && !historyLoaded) loadHistory().catch(showHistoryError);
      return;
    }
    socket.onopen = () => {
      setState('实时连接已建立');
      void loadConversations();
      if (peer) loadHistory().catch(showHistoryError);
    };
    socket.onclose = () => {
      const uncertain = pending && inputError('连接已断开。请刷新记录确认消息是否已保存。');
      finishSend(uncertain);
      if (!conversationsRequested) void loadConversations();
      if (peer && !historyLoaded) loadHistory().catch(showHistoryError);
    };
    socket.onmessage = event => {
      if (!live()) return;
      let frame;
      try { frame = JSON.parse(event.data); } catch { return; }
      if (!frame || typeof frame !== 'object') return;
      if (frame.action === 'ACK') {
        const messageId = idOf(frame.id);
        if (idOf(frame.fromId) !== self || idOf(frame.toId) !== peer || !messageId) return;
        if (rememberPeer(peer,messageId,{preview:frame.content,at:frame.createdAt,fromId:self})) renderPeers();
        showSavedMessage(frame);
        if (pending?.requestId === frame.requestId) {
          if (form.elements.message.value.trim() === pending.text) form.reset();
          finishSend();
        }
        return;
      }
      if (frame.error) {
        if (pending && pending.requestId === frame.requestId) finishSend(inputError(String(frame.error)));
        return;
      }
      const sender = idOf(frame.fromId);
      const receiver = idOf(frame.toId);
      const other = sender === self ? receiver : receiver === self ? sender : null;
      const messageId = idOf(frame.id);
      if (!other || other === self || !messageId) return;
      if (rememberPeer(other,messageId,{preview:frame.content,at:frame.createdAt,fromId:sender})) renderPeers();
      if (other === peer) showSavedMessage(frame);
      else if (sender !== self) toast('收到' + peerLabel(sender) + '的私信');
    };
  }
  ctx.signal.addEventListener('abort',() => {
    clearPending();
    clearTimeout(searchTimer);
    searchController?.abort();
    if (!socket) return;
    socket.onopen = socket.onclose = socket.onmessage = null;
    socket.close();
  },{once:true});
  if (form) {
    refresh.onclick = () => {
      error.hidden = true;
      submit(refresh,loadHistory,showHistoryError);
    };
    reconnect.onclick = connect;
    form.onsubmit = event => {
      event.preventDefault();
      if (pending || httpSending) return;
      const text = form.elements.message.value.trim();
      if (!text) {
        onFailure(inputError('请输入消息内容。'));
        return;
      }
      error.hidden = true;
      if (!connected()) {
        void sendByHttp(text);
        return;
      }
      const requestId = String(++requestSequence);
      pending = {
        requestId,text,
        timer:setTimeout(() => finishSend(inputError('暂未确认消息已保存。请先刷新聊天记录再重试。')),10000),
      };
      error.hidden = true;
      setState('正在发送…');
      try {
        socket.send(JSON.stringify({toId:peer,content:text,requestId}));
      } catch (err) {
        finishSend(err);
      }
    };
  }
  if (peer && !recent.get(peer)?.nickname && !peerNames.has(peer)) {
    api('/api/users/' + peer + '/summary',{signal:ctx.signal}).then(summary => {
      if (!live()) return;
      if (summary?.nickname) peerNames.set(peer,summary.nickname);
      rememberProfile(peer,{nickname:summary?.nickname,avatar:summary?.avatar});
      renderPeers();
      renderPeerHeader();
    }).catch(() => {});
  }
  void loadConversations();
  if (peer) loadHistory().catch(showHistoryError);
  connect();
}

const pages = {
  community, post:postDetail, 'publish-post':postEditor, 'edit-post':postEditor, messages, notifications,
};

export async function renderCommunication(ctx) {
  await pages[ctx.route]?.(ctx);
}
