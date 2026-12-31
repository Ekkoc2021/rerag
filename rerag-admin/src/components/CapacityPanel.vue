<script setup lang="ts">
import { computed, ref } from 'vue'
import { Activity, Database, Cpu, RefreshCw, Network } from '@lucide/vue'
import { channelSummary, fleetSummary, roleLabel, scenarios, type Capacity } from '../capacity'
import { number, time } from '../domain'

const props = defineProps<{ sample: Capacity; busy: boolean }>()
defineEmits<{ refresh: [] }>()
const health = computed(() => fleetSummary(props.sample.fleet))
const lanes = computed(() => [
  { title: '普通问答', ...channelSummary(props.sample.json) },
  { title: '流式问答', ...channelSummary(props.sample.sse) },
])
const focus = ref(0)
</script>
<template>
  <section class="panel capacity" aria-label="集群与容量">
    <header class="panel-title">
      <div>
        <h2>集群与容量</h2>
        <small>采样于 {{ time(sample.sampledAt) }} · 当前节点 {{ sample.node }}</small>
      </div>
      <button :disabled="busy" @click="$emit('refresh')"><RefreshCw />刷新统计</button>
    </header>
    <div class="fleet">
      <div class="health" :class="health.state">
        <Network aria-hidden="true" />
        <div>
          <strong>{{ health.label }}</strong>
          <small v-if="sample.fleet"
            >{{ sample.fleet.fresh }} / {{ sample.fleet.total }} 个节点在 30 秒内上报</small
          >
          <small v-else>仍可查看当前进程指标</small>
        </div>
      </div>
      <div class="members" v-if="sample.fleet?.nodes.length">
        <div v-for="server in sample.fleet.nodes" :key="server.node">
          <strong :class="server.fresh ? 'fresh' : 'stale'">
            <i class="dot"></i>{{ server.node }} · {{ server.fresh ? '活跃' : '过期' }}
          </strong>
          <small>{{ roleLabel(server.role) }} · {{ number(server.ageSeconds) }} 秒前</small>
        </div>
        <small v-if="sample.fleet.total > sample.fleet.nodes.length"
          >仅列出最近上报的 {{ sample.fleet.nodes.length }} 个节点</small
        >
      </div>
    </div>
    <div class="lanes">
      <article v-for="lane in lanes" :key="lane.title">
        <div class="lane-title">
          <strong><Activity />{{ lane.title }}</strong>
          <small
            >在途 <b>{{ number(lane.active) }}</b></small
          >
        </div>
        <div class="lane-total">
          <b>{{ number(lane.total) }}</b>
          <small>次传输 · 平均 {{ lane.meanMs == null ? '—' : number(lane.meanMs) + ' ms' }}</small>
        </div>
        <div class="bar" aria-hidden="true">
          <i
            v-for="part in lane.parts"
            :key="part.kind"
            :class="part.kind"
            :style="{ width: part.percent + '%' }"
          ></i>
        </div>
        <div class="legend">
          <small v-for="part in lane.parts" :key="part.kind">
            <i class="dot" :class="part.kind"></i>{{ part.title }} {{ number(part.count) }}
          </small>
        </div>
      </article>
    </div>
    <div class="resources">
      <div>
        <strong><Cpu />模型调用</strong>
        <span
          >执行中 <b>{{ number(sample.modelActive) }}</b></span
        >
        <span
          >配额拒绝 <b>{{ number(sample.modelRejected) }}</b></span
        >
      </div>
      <div>
        <strong><Database />热点缓存</strong>
        <span
          >本机命中 <b>{{ number(sample.hotLocal) }}</b></span
        >
        <span
          >共享命中 <b>{{ number(sample.hotShared) }}</b></span
        >
        <span
          >合并等待 <b>{{ number(sample.joined) }}</b></span
        >
        <span
          >等待超时 <b>{{ number(sample.waitsExpired) }}</b></span
        >
      </div>
    </div>
    <p class="hint">
      心跳来自共享数据库，仅表示最近上报。其余指标取自当前节点，在途为瞬时值，累计值随进程重启归零。流式
      HTTP 已响应仍可能业务拒答，请结合下方回执判断。
    </p>
    <details>
      <summary>三类业务排障与历史验证范围</summary>
      <div class="choices" role="group" aria-label="排障场景">
        <button
          v-for="(item, index) in scenarios"
          :key="item.name"
          :aria-pressed="focus === index"
          @click="focus = index"
        >
          {{ item.name }}
        </button>
      </div>
      <p aria-live="polite">
        <strong>{{ scenarios[focus].question }}</strong> · {{ scenarios[focus].hint }}
      </p>
      <p class="hint">
        历史试点 · 第 39 阶段同题单批 32 并发，完成 P95 为 6.323 秒。第 40 阶段一小时完成 2,880
        次，峰值同时在途 13 次。两轮数据仅适用于当时负载，当前容量上限尚未测定。
      </p>
    </details>
  </section>
</template>
<style scoped>
.capacity {
  font-variant-numeric: tabular-nums;
}
.capacity small,
.resources span {
  color: var(--muted);
  font-size: 12px;
}
.capacity b {
  color: #192744;
}
.fleet,
.health,
.members,
.legend,
.resources,
.resources > div,
.lane-title,
.choices,
.resources strong,
.lane-title strong {
  display: flex;
  align-items: center;
  gap: 10px;
}
.fleet {
  padding: 15px 18px;
  background: linear-gradient(108deg, #eff4ff, #f3f9ff);
  border-radius: 12px;
  gap: 24px;
  flex-wrap: wrap;
}
.health {
  flex-shrink: 0;
}
.health svg {
  width: 23px;
  height: 23px;
}
.fleet strong,
.fleet small {
  display: block;
}
.fresh {
  color: var(--green);
}
.stale {
  color: var(--danger);
}
.missing {
  color: var(--muted);
}
.members {
  flex-wrap: wrap;
  gap: 12px 26px;
  max-height: 148px;
  overflow: auto;
  font-size: 13px;
}
.dot {
  margin-right: 6px;
  vertical-align: 2px;
}
.lanes {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 20px;
  margin: 20px 0;
}
.lane-title {
  justify-content: space-between;
}
.lane-title svg,
.resources svg {
  color: var(--brand);
  width: 16px;
  height: 16px;
}
.lane-title b {
  font-size: 16px;
}
.lane-total {
  margin: 6px 0 10px;
}
.lane-total b {
  font-size: 24px;
  margin-right: 8px;
}
.bar {
  display: flex;
  border-radius: 5px;
  height: 7px;
  overflow: hidden;
  background: #edf0f7;
  margin-bottom: 8px;
}
.served {
  background: var(--brand);
}
.rejected {
  background: #8756c9;
}
.error {
  background: var(--danger);
}
.limited {
  background: #da891b;
}
.legend,
.resources,
.resources > div,
.choices {
  flex-wrap: wrap;
}
.legend {
  gap: 4px 12px;
}
.resources {
  border-block: 1px solid var(--line);
  padding: 12px 0;
  gap: 10px 32px;
}
.resources strong {
  font-size: 13px;
}
.resources > div {
  gap: 8px 15px;
}
p.hint {
  margin: 10px 0;
  font-size: 12px;
}
summary {
  cursor: pointer;
  color: var(--brand);
  font-weight: 600;
  font-size: 13px;
}
.choices {
  margin: 12px 0;
}
.choices button {
  font-size: 13px;
}
.choices button[aria-pressed='true'] {
  background: var(--light);
  color: var(--brand);
  border-color: #c0cefa;
}
@media (max-width: 900px) {
  .lanes {
    grid-template-columns: minmax(0, 1fr);
  }
  .fleet {
    gap: 12px;
  }
}
</style>
