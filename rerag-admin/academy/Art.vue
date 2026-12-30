<template>
  <svg viewBox="0 0 410 270" class="art" aria-hidden="true">
    <defs>
      <linearGradient id="mint" x1="0" y1="0" x2=".9" y2="1">
        <stop stop-color="#f4fffd" />
        <stop offset="1" stop-color="#5dd8c7" />
      </linearGradient>
      <linearGradient id="ocean">
        <stop stop-color="#006865" />
        <stop offset=".58" stop-color="#24b9aa" />
        <stop offset="1" stop-color="#036064" />
      </linearGradient>
      <pattern id="matrix" width="16" height="16" patternUnits="userSpaceOnUse">
        <circle cx="1" cy="1" r="1" fill="#abdcd8" />
      </pattern>
      <g id="slab" stroke="#fff" stroke-linejoin="round">
        <path fill="url(#ocean)" d="M88 126v11q0 4 8 9l110 54q10 5 20 0l109-54q8-5 8-9v-11" />
        <path
          fill="url(#mint)"
          d="M96 120l110-55q10-5 20 0l109 55q16 8 0 16l-109 54q-10 5-20 0L96 136q-16-8 0-16"
        />
      </g>
    </defs>
    <path d="M0 0h410v270H0z" fill="url(#matrix)" />
    <ellipse cx="219" cy="185" rx="151" ry="69" fill="#36ab9d" opacity=".11" />
    <g fill="none" stroke="#42aa9f" stroke-dasharray="4 5">
      <ellipse cx="219" cy="168" rx="182" ry="88" />
      <path d="M50 141V91l80-39v72m219 64V78L244 26 181 55" />
    </g>
    <use href="#slab" y="43" />
    <use href="#slab" y="5" />
    <use href="#slab" y="-33" />
    <g transform="matrix(.92 .46 -.92 .46 215 40)" stroke-linecap="round">
      <rect width="120" height="120" rx="11" fill="#fff" />
      <rect x="15" y="15" width="31" height="31" rx="5" fill="#10a897" />
      <path stroke="white" stroke-width="4" fill="none" d="M21 34l7-7 6 6 7-12" />
      <path stroke="#62c8bb" stroke-width="7" d="M58 21h42M58 38h29M19 65h80M19 82h79M19 99h43" />
    </g>
    <g stroke="#fff" stroke-width="4">
      <circle cx="50" cy="141" r="9" fill="#0ba695" />
      <circle cx="349" cy="78" r="12" fill="#faaf43" />
      <circle cx="130" cy="52" r="7" fill="#017878" />
    </g>
    <g transform="translate(288 127) rotate(-12)">
      <rect width="69" height="58" rx="14" fill="#083c43" stroke="#fff" stroke-width="2" />
      <path
        d="M23 21l-9 8 9 8m23-16 9 8-9 8m-16 6 9-28"
        stroke="#8aefd7"
        stroke-width="4"
        stroke-linecap="round"
        stroke-linejoin="round"
        fill="none"
      />
    </g>
  </svg>
</template>
