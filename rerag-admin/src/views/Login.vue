<script setup lang="ts">
import { ref } from 'vue'
import { ArrowRight, UserRound, KeyRound, Eye, EyeOff, ShieldCheck, ArrowLeft } from '@lucide/vue'
import { login, loginMessage } from '../api'
const actor = ref('')
const token = ref('')
const busy = ref(false)
const show = ref(false)
async function submit() {
  if (busy.value) return
  busy.value = true
  const secret = token.value.trim()
  token.value = ''
  show.value = false
  try {
    await login(actor.value.trim(), secret)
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
        <div class="eyebrow">KNOWLEDGE OPERATIONS</div>
        <h1>知识管理平台</h1>
        <p>管理文档与问答，追踪每一次知识更新。</p>
      </div>
      <svg viewBox="0 0 560 360" class="illustration" aria-hidden="true">
        <defs>
          <linearGradient id="glass">
            <stop stop-color="#94b6ff" />
            <stop offset="1" stop-color="#cdc0ff" />
          </linearGradient>
          <linearGradient id="edge">
            <stop stop-color="#fff" />
            <stop offset="1" stop-color="#c5c2ff" />
          </linearGradient>
          <linearGradient id="surface" x2="0.75" y2="1">
            <stop stop-color="#fff" />
            <stop offset="1" stop-color="#e2e3ff" />
          </linearGradient>
          <path
            id="layer"
            d="M125 200 Q115 195 125 190 L268 120 Q280 114 292 120 L435 190 Q445 195 435 200 L292 272 Q280 278 268 272Z"
          />
          <pattern id="dots" width="32" height="16" patternUnits="userSpaceOnUse">
            <circle cx="1" cy="1" r="1" fill="#bbb9ff" />
            <circle cx="17" cy="9" r="1" fill="#bbb9ff" />
          </pattern>
        </defs>
        <rect width="560" height="360" fill="url(#dots)" opacity=".35" />
        <g stroke="#d7deff" fill="none" opacity=".64" stroke-width="1.3">
          <path
            d="M0 153 166 236 70 284 0 249M550 136 400 211 504 263 560 235M461 0 346 56 520 144M32 50 198 133 255 104 103 28"
          />
        </g>
        <g stroke="white" stroke-width="2" fill="#adfbda">
          <circle cx="70" cy="284" r="5" />
          <circle cx="504" cy="263" r="5" />
          <circle cx="346" cy="56" r="5" />
          <circle cx="32" cy="50" r="5" />
        </g>
        <use href="#layer" fill="#30259a" transform="translate(0 52)" />
        <use href="#layer" fill="#867afc" stroke="#b4abff" transform="translate(0 42)" />
        <use href="#layer" fill="#bdbaff" opacity=".7" stroke="#e0e1ff" />
        <use href="#layer" transform="translate(0 -37)" fill="url(#glass)" stroke="#fff" />
        <use href="#layer" transform="translate(0 -75)" fill="url(#edge)" />
        <use
          href="#layer"
          transform="translate(0 -82)"
          fill="url(#surface)"
          stroke="white"
          stroke-width="2"
        />
        <g transform="matrix(1 .5 -1 .5 280 51)">
          <rect x="12" y="11" width="39" height="37" rx="6" fill="#7463ea" />
          <path d="M21 21h21M21 28h12M21 35h17" stroke="white" stroke-width="3" />
          <path
            d="M63 20h47M63 33h35M14 65h93M14 79h79M14 93h54"
            stroke="#bdb8fb"
            stroke-width="6"
            stroke-linecap="round"
          />
        </g>
        <circle cx="348" cy="145" r="23" fill="#594cda" stroke="white" stroke-width="3" />
        <path
          d="m338 145 7 7 13-15"
          fill="none"
          stroke="white"
          stroke-linecap="round"
          stroke-linejoin="round"
          stroke-width="4"
        />
      </svg>
      <div class="cover-foot"><ShieldCheck />租户隔离 <span />角色授权 <span />操作审计</div>
    </section>
    <main class="sign">
      <form @submit.prevent="submit">
        <div class="brand"><img :src="'../mark.svg'" width="32" alt="" />ReRAG</div>
        <h2>登录管理平台</h2>
        <p>使用当前租户的账号和访问令牌。</p>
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
          >访问令牌<span class="control"
            ><KeyRound /><input
              v-model="token"
              :type="show ? 'text' : 'password'"
              required
              autocomplete="off"
              placeholder="输入访问令牌" /><button
              type="button"
              class="icon"
              :aria-label="show ? '隐藏令牌' : '显示令牌'"
              @click="show = !show"
            >
              <EyeOff v-if="show" /><Eye v-else /></button></span
        ></label>
        <div v-if="loginMessage" class="danger" role="alert">{{ loginMessage }}</div>
        <button class="primary full" :disabled="busy">
          {{ busy ? '正在验证…' : '登录' }}<ArrowRight />
        </button>
        <small>令牌仅保存在当前页面内存中。请勿输入主机密码或模型密钥。</small>
        <a href="../" class="link"><ArrowLeft />返回问答工作台</a>
      </form>
    </main>
  </div>
</template>
