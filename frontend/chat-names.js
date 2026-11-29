import { esc, imageUrl } from './core.js';

/**
 * 私信页与社区页共用的「对方是谁」缓存。
 *
 * <p>单独放一个模块，是为了让 `communication.js` 与 `messages.js` 都能引用同一份数据，
 * 而不必互相 import——那会形成循环依赖，循环里任何一处初始化顺序变化都可能读到 undefined。
 */
export const peerNames = new Map();

export const peerLabel = id => peerNames.get(id) || '同学 #' + id;

/** 头像加载失败时退回首字，而不是留下浏览器默认的破图图标 */
export function peerAvatar(name, avatarValue) {
  const label = String(name || '同学');
  const src = imageUrl(avatarValue);
  return '<span class="comm-avatar" aria-hidden="true"><span>' + esc(Array.from(label)[0] || '同') + '</span>' +
    (src ? '<img src="' + esc(src) + '" alt="" loading="lazy">' : '') + '</span>';
}
