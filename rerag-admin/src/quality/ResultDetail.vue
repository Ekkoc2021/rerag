<script setup lang="ts">
import type { Result } from '../quality'
defineProps<{ label: string; result?: Result }>()
</script>
<template>
  <section class="trial">
    <h3>{{ label }} · {{ result?.ref || '等待结果' }}</h3>
    <template v-if="result">
      <div class="tags">
        <span class="badge" :class="result.passed ? 'DONE' : 'FAILED'">{{
          result.passed ? '规则通过' : '规则未通过'
        }}</span
        >{{ result.outcome }} · {{ result.ms }} ms
      </div>
      <p class="prose">{{ result.answer || result.reason }}</p>
      <article v-if="result.judgment">
        <b>语义裁判 · {{ result.judgment.code }}</b>
        <small v-if="result.judgment.model === 'policy'">按预期和实际拒答码直接判定，未请求裁判模型</small>
        <details v-if="result.judgment.ballots?.length">
          <summary>
            {{ result.judgment.ballots.length }} 次独立判分{{
              result.judgment.ballots.length === 3 ? ' · 已追加第三次复核' : ''
            }}
          </summary>
          <small v-for="(b, i) in result.judgment.ballots" :key="i"
            >第 {{ i + 1 }} 次 · 正确 {{ b.correctness }} · 支撑 {{ b.grounding }} · 完整
            {{ b.completeness }}</small
          >
        </details>
        <p v-if="result.judgment.correctness != null">
          正确 {{ result.judgment.correctness }} / 2 · 支撑 {{ result.judgment.grounding }} / 2 · 完整
          {{ result.judgment.completeness }} / 2
        </p>
        <small
          >{{ result.judgment.model }} · {{ result.judgment.rubric }} · {{ result.judgment.ms }} ms · 输入
          {{ result.judgment.input }} / 输出 {{ result.judgment.output }}</small
        >
      </article>
      <small v-if="result.degraded">执行发生降级</small>
      <small v-if="result.missing.length">缺少指定证据 · {{ result.missing.join('、') }}</small>
      <small v-if="result.missingTerms.length">未覆盖关键内容 · {{ result.missingTerms.join('、') }}</small>
      <article v-for="citation in result.citations" :key="citation.id">
        <b>{{
          citation.matchKind === 'EQUIVALENT' ? '✓ 等价证据' : citation.matched ? '✓ 标注命中' : '其他引用'
        }}</b>
        · {{ citation.id }} · v{{ citation.version }}<small>{{ citation.anchor }}</small>
      </article>
      <details>
        <summary>检索与调用明细</summary>
        <small>首次检索 Top 5 · {{ result.top5.join(' / ') || '无结果' }}</small>
        <small>动作 · {{ result.steps.join(' → ') || '无' }}</small>
        <small v-for="(u, m) in result.usage" :key="m"
          >{{ m }} · {{ u.calls }} 次 · 输入 {{ u.input }} · 输出 {{ u.output }} · 缺失
          {{ u.unknown }}</small
        >
      </details>
    </template>
  </section>
</template>
<style scoped>
.trial {
  min-width: 0;
  overflow-wrap: anywhere;
  background: var(--bg, #f6f7fb);
  padding: 16px;
  border-radius: 12px;
}
.trial article {
  margin-top: 12px;
  font-size: 13px;
}
</style>
