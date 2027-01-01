<script setup lang="ts">
import { ref } from 'vue'
import { ArrowRight, UserRound, KeyRound, Eye, EyeOff, ShieldCheck, ArrowLeft } from '@lucide/vue'
import { login, loginMessage, method, signIn } from '../api'
const legacy = ref(method.value === 'token')
function toggle() {
  legacy.value = !legacy.value
  loginMessage.value = ''
  token.value = ''
  show.value = false
}
const actor = ref('')
const token = ref('')
const busy = ref(false)
const show = ref(false)
async function submit() {
  if (busy.value) return
  busy.value = true
  const secret = token.value
  token.value = ''
  show.value = false
  try {
    if (legacy.value) await login(actor.value.trim(), secret.trim())
    else await signIn(actor.value.trim(), secret)
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <div class="login">
    <section class="cover">
      <a class="brand" href="../"><img :src="'../mark.svg'" width="38" alt="" />ReRAG</a>
      <div class="cover-copy">
        <h1>知识管理平台</h1>
        <p>从文档入库到回答评测，掌握知识服务的每个环节。</p>
      </div>
      <div class="flight" aria-hidden="true">
        <svg viewBox="0 0 800 420" fill="none" preserveAspectRatio="none">
          <defs>
            <linearGradient id="trail">
              <stop stop-color="#adcaff" stop-opacity=".8" />
              <stop offset=".55" stop-color="white" stop-opacity=".25" />
              <stop offset="1" stop-color="#d0c0ff" />
            </linearGradient>
          </defs>
          <path
            v-for="i in 48"
            :key="i"
            :d="`M -20 ${180 + i * 3.5} C 240 ${-90 + i * 6} 390 ${530 - i * 6} 830 ${110 + i * 3}`"
            stroke="url(#trail)"
            stroke-opacity=".5"
          />
          <g fill="white">
            <circle
              v-for="i in 52"
              :key="i"
              :cx="(i * 57) % 800"
              :cy="(i * i * 3 + 61) % 375"
              :r="i % 4 === 0 ? 2 : 1"
              opacity=".6"
            />
            <path
              d="M530 45q0 14 13 14-13 0-13 14 0-14-13-14 13 0 13-14M205 140q0 10 10 10-10 0-10 10 0-10-10-10 10 0 10-10"
            />
          </g>
        </svg>
        <img :src="'../mark.svg'" alt="" />
      </div>
      <div class="cover-foot"><ShieldCheck />租户隔离 <span />角色授权 <span />操作审计</div>
    </section>
    <main class="sign">
      <form @submit.prevent="submit">
        <div class="brand"><img :src="'../mark.svg'" width="32" alt="" />ReRAG</div>
        <h2>登录管理平台</h2>
        <p>
          {{
            legacy
              ? '使用已有 API 令牌，本次登录仅在当前标签页有效。'
              : method === 'sso'
                ? '请使用组织的统一身份认证。'
                : '使用组织账号登录，前台和后台共享登录状态。'
          }}
        </p>
        <template v-if="legacy || method !== 'sso'">
          <label
            >账号<span class="control"
              ><UserRound /><input
                v-model="actor"
                autofocus
                required
                maxlength="64"
                autocomplete="username"
                pattern="[A-Za-z0-9_\-]+"
                placeholder="输入账号" /></span
          ></label>
          <label
            >{{ legacy ? '访问令牌' : '密码'
            }}<span class="control"
              ><KeyRound /><input
                v-model="token"
                :type="show ? 'text' : 'password'"
                required
                :autocomplete="legacy ? 'off' : 'current-password'"
                :placeholder="legacy ? '输入访问令牌' : '输入密码'" /><button
                type="button"
                class="icon"
                :aria-label="(show ? '隐藏' : '显示') + (legacy ? '令牌' : '密码')"
                @click="show = !show"
              >
                <EyeOff v-if="show" /><Eye v-else /></button></span
          ></label>
        </template>
        <div v-if="!legacy && method === 'password'" class="auth-links">
          <a href="../account.html?from=admin&view=activate">首次设置密码</a>
          <a href="../account.html?from=admin&view=recover">忘记密码？</a>
        </div>
        <div v-if="loginMessage" class="danger" role="alert">{{ loginMessage }}</div>
        <button class="primary full" :disabled="busy">
          {{ busy ? '正在验证…' : method === 'sso' && !legacy ? '企业单点登录' : '登录' }}<ArrowRight />
        </button>
        <button
          v-if="method !== 'token'"
          type="button"
          class="auth-switch"
          :disabled="busy"
          @click="toggle"
        >
          {{ legacy ? '返回常规登录' : '使用访问令牌' }}
        </button>
        <small><ShieldCheck />仅使用本系统账号，请勿输入主机密码或模型密钥。</small>
        <a href="../" class="link"><ArrowLeft />返回问答工作台</a>
      </form>
    </main>
  </div>
</template>
<style scoped>
.auth-links {
  display: flex;
  justify-content: space-between;
  margin-top: 12px;
  font-size: 13px;
}
.auth-links a,
.auth-switch {
  color: var(--accent, #315dc9);
  font-weight: 550;
}
.auth-switch {
  width: 100%;
  background: transparent;
  border: 0;
  margin: 12px 0 0;
  font-size: 13px;
}
.auth-links a:hover,
.auth-switch:hover {
  text-decoration: underline;
}
</style>
