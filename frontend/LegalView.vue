<script setup>
import {onMounted} from 'vue';
import termsHtml from './legal/terms.html?raw';
import privacyHtml from './legal/privacy.html?raw';

const {context} = defineProps({context: {type: Object, required: true}});
const documents = {
  terms: {html: termsHtml, updated: '2026 年 12 月 7 日'},
  privacy: {html: privacyHtml, updated: '2026 年 12 月 7 日'},
};
const document = documents[context.route] ?? documents.terms;

onMounted(() => context.ready());
</script>

<template>
  <section class="legal-page">
    <nav class="legal-tabs" aria-label="协议页面">
      <a href="#/terms" :aria-current="context.route === 'terms' ? 'page' : null">用户服务协议</a>
      <a href="#/privacy" :aria-current="context.route === 'privacy' ? 'page' : null">隐私政策</a>
    </nav>
    <article class="panel legal-doc">
      <div class="legal-body" v-html="document.html"></div>
      <footer class="legal-footer">
        <p>校园悬赏平台项目组 · 更新日期：{{ document.updated }}</p>
        <p>联系方式：通过平台内举报入口或站内私信联系管理员。</p>
        <p><a :href="context.user ? '#/' : '#/login'">{{ context.user ? '返回首页' : '返回登录' }}</a></p>
      </footer>
    </article>
  </section>
</template>