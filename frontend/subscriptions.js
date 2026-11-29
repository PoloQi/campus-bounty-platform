import { api, esc, money, toast, errorText } from './core.js';

/**
 * 新单订阅。
 *
 * <p>订阅默认关闭：没有订阅行就完全静默。它不是「看单的门槛」，
 * 只是「省掉每天刷新大厅」的加速器——文案必须把这一点说清楚，
 * 否则用户会以为不订阅就抢不到单。
 */
const CATEGORIES = ['校园跑腿', '设计制作', '物品借用', '学习辅导', '生活互助', '摄影修图', '其他'];

const amount = value => {
  const text = String(value ?? '').trim();
  return /^\d+(\.\d{1,2})?$/.test(text) ? Number(text) : null;
};

function row(item) {
  const conditions = [
    item.keyword ? `关键词「${esc(item.keyword)}」` : '',
    item.category ? `分类「${esc(item.category)}」` : '',
    item.minAmount != null ? `赏金 ≥ ${esc(money(item.minAmount))}` : '',
  ].filter(Boolean).join(' · ') || '未设置条件';
  return `<article class="panel sub-row" data-sub-id="${item.id}">
    <div class="sub-row-main">
      <strong>${conditions}</strong>
      <p class="muted">创建于 ${esc(item.createdAt ? String(item.createdAt).replace('T', ' ').slice(0, 16) : '—')}</p>
    </div>
    <label class="sub-switch">
      <input type="checkbox" data-toggle ${item.enabled ? 'checked' : ''}>
      <span>${item.enabled ? '已开启' : '已暂停'}</span>
    </label>
    <button class="button quiet sub-delete" type="button" data-delete>删除</button>
  </article>`;
}

export async function renderSubscriptions(ctx) {
  const list = await api('/api/subscriptions', {signal: ctx.signal});
  const prefill = {
    keyword: ctx.query.get('keyword') || '',
    category: ctx.query.get('category') || '',
    minAmount: ctx.query.get('minAmount') || '',
  };
  if (!await ctx.show(`
    <section class="market-page sub-page">
      <div class="page-head">
        <div><h1>新单订阅</h1>
          <p class="muted">订阅后，符合条件的新悬赏会推送到你的通知里。默认关闭，不订阅也能正常看单。</p></div>
        <a class="button secondary" href="#/bounties">去悬赏大厅</a>
      </div>
      <section class="panel sub-create">
        <h2>新增订阅</h2>
        <form class="fields sub-form">
          <div class="fields sub-form-row">
            <label class="field"><span>关键词（选填）</span>
              <input name="keyword" maxlength="50" placeholder="例如：快递" value="${esc(prefill.keyword)}"></label>
            <label class="field"><span>分类（选填）</span>
              <input name="category" maxlength="30" list="sub-categories" placeholder="例如：校园跑腿" value="${esc(prefill.category)}"></label>
            <label class="field"><span>最低赏金（选填）</span>
              <input name="minAmount" type="number" min="0" step="0.01" placeholder="例如：10" value="${esc(prefill.minAmount)}"></label>
          </div>
          <datalist id="sub-categories">${CATEGORIES.map(name => `<option value="${esc(name)}"></option>`).join('')}</datalist>
          <p class="muted">关键词、分类、最低赏金至少填一项；三项全空等于订阅整个大厅，会被拒绝。</p>
          <p class="form-error" role="alert" hidden></p>
          <div class="market-actions"><button class="button" type="submit">保存订阅</button></div>
        </form>
      </section>
      <section class="sub-list" data-list>
        ${Array.isArray(list) && list.length ? list.map(row).join('')
          : '<div class="empty">还没有订阅。<a class="button secondary" href="#/bounties">去大厅挑一类</a></div>'}
      </section>
    </section>`)) return;

  const listNode = ctx.main.querySelector('[data-list]');
  const form = ctx.main.querySelector('.sub-form');
  const error = form.querySelector('.form-error');

  form.addEventListener('submit', async event => {
    event.preventDefault();
    error.hidden = true;
    const button = form.querySelector('[type="submit"]');
    button.disabled = true;
    try {
      const data = new FormData(form);
      const keyword = String(data.get('keyword') || '').trim();
      const category = String(data.get('category') || '').trim();
      const minAmount = String(data.get('minAmount') || '').trim();
      if (!keyword && !category && !minAmount) {
        throw new Error('关键词、分类、最低赏金至少填一项。');
      }
      if (minAmount && amount(minAmount) === null) {
        throw new Error('最低赏金请填写不小于 0 的数字，最多两位小数。');
      }
      await api('/api/subscriptions', {
        method: 'POST', signal: ctx.signal,
        body: {keyword: keyword || null, category: category || null, minAmount: minAmount ? amount(minAmount) : null},
      });
      toast('订阅已保存');
      ctx.refresh();
    } catch (failure) {
      if (ctx.signal.aborted) return;
      error.textContent = errorText(failure);
      error.hidden = false;
      button.disabled = false;
    }
  });

  listNode.addEventListener('click', async event => {
    const button = event.target.closest('[data-delete]');
    if (!button) return;
    const id = button.closest('[data-sub-id]')?.dataset.subId;
    if (!id || !window.confirm('删除这条订阅？删除后不再推送。')) return;
    button.disabled = true;
    try {
      await api('/api/subscriptions/' + encodeURIComponent(id), {method: 'DELETE', signal: ctx.signal});
      toast('订阅已删除');
      ctx.refresh();
    } catch (failure) {
      button.disabled = false;
      toast(errorText(failure));
    }
  });

  listNode.addEventListener('change', async event => {
    const input = event.target.closest('[data-toggle]');
    if (!input) return;
    const id = input.closest('[data-sub-id]')?.dataset.subId;
    if (!id) return;
    input.disabled = true;
    try {
      await api('/api/subscriptions/' + encodeURIComponent(id), {
        method: 'PATCH', signal: ctx.signal, body: {enabled: input.checked},
      });
      toast(input.checked ? '已开启订阅' : '已暂停订阅');
      ctx.refresh();
    } catch (failure) {
      input.checked = !input.checked;
      input.disabled = false;
      toast(errorText(failure));
    }
  });
}
