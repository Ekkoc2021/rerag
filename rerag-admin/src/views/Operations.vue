<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'
import { Database, RefreshCw, CircleCheck, TriangleAlert } from '@lucide/vue'
import { notify, useTask } from '../api'
import { number, time } from '../domain'
import type { Platform } from '../model'
import Progress from '../components/Progress.vue'
import Status from '../components/Status.vue'
const { busy, error, request, run } = useTask()
const data = ref<Platform>()
const vector = computed(() => data.value?.vectors[0])
async function load() {
  data.value = await request<Platform>('platform/status')
}
const refresh = () => run(load)
onMounted(refresh)
function synchronize() {
  if (!confirm('将按当前租户的知识版本重建 Milvus 向量集合。可能需要几分钟，确认开始？')) return
  run(async () => {
    const result = await request<{ count: number; epoch: number }>('platform/vectors', { body: {} })
    notify('已同步 ' + result.count + ' 条向量 · 知识版本 ' + result.epoch)
    await load()
  })
}
</script>
<template>
  <Progress v-bind="{ busy, error }" @retry="refresh" />
  <template v-if="data">
    <section class="panel">
      <div class="panel-title">
        <h2><Database />知识版本 {{ data.epoch }}</h2>
        <button :disabled="busy" class="primary" @click="synchronize"><RefreshCw />同步向量</button>
      </div>
      <div v-if="vector?.epoch === data.epoch" class="ok">
        <CircleCheck />Milvus 已与当前版本同步 · {{ number(vector.total) }} 条向量 ·
        {{ time(vector.created) }}
      </div>
      <div v-else class="warning">
        <TriangleAlert />{{
          vector ? '向量版本 ' + vector.epoch + ' 落后于当前知识版本' : '尚无已发布的向量版本'
        }}
      </div>
      <div class="stats-line">
        <span
          >缓存条目 <b>{{ number(data.cache.live) }}</b></span
        ><span
          >缓存命中 <b>{{ number(data.cache.hits) }}</b></span
        >
        <span
          >缓存异常 <b>{{ number(data.cache.errors) }}</b></span
        >
      </div>
      <h3>当前告警 · {{ data.alerts.length }}</h3>
      <div v-if="!data.alerts.length" class="ok"><CircleCheck />未发现活动告警</div>
      <div v-for="row in data.alerts" :key="row.category" class="warning">
        {{ row.category }} · 首次出现 {{ time(row.opened) }} · 最近出现 {{ time(row.last_seen) }}
      </div>
    </section>
    <section class="panel">
      <h2>在线质量 · 近 12 个窗口</h2>
      <small
        >每分钟记录前五分钟，窗口有重叠。新计算耗时不含缓存和 HTTP 错误。拒答包含正确的权限拒答。</small
      >
      <div class="scroll">
        <table>
          <thead>
            <tr>
              <th>窗口截止</th>
              <th>新计算 / 缓存</th>
              <th>拒答</th>
              <th>校验失败</th>
              <th>降级</th>
              <th>无引用回答</th>
              <th>新计算 P95</th>
              <th>差评 / 反馈</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="w in data.quality" :key="w.end">
              <td>{{ time(w.end) }}</td>
              <td>{{ w.fresh }} / {{ w.cached }}</td>
              <td>{{ w.refused }}</td>
              <td>{{ w.verificationFailures }}</td>
              <td>{{ w.degraded }}</td>
              <td>{{ w.uncited }}</td>
              <td>{{ w.fresh ? w.p95 + ' ms' : '—' }}</td>
              <td>{{ w.negative }} / {{ w.feedback }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <small v-if="!data.quality?.length">等待首次采样</small>
    </section>
    <section class="panel">
      <h2>模型用量 · 近 24 小时</h2>
      <div class="scroll">
        <table>
          <thead>
            <tr>
              <th>模型</th>
              <th>调用</th>
              <th>输入 Token</th>
              <th>输出 Token</th>
              <th>用量缺失</th>
              <th>失败</th>
              <th>降级</th>
              <th>估算费用</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="u in data.usage" :key="u.model">
              <td>{{ u.model }}</td>
              <td>{{ number(u.calls) }}</td>
              <td>{{ number(u.input) }}</td>
              <td>{{ number(u.output) }}</td>
              <td>{{ u.unknown }}</td>
              <td>{{ u.errors }}</td>
              <td>{{ u.fallbacks }}</td>
              <td>{{ u.estimatedCost ?? '—' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <p class="hint">费用按服务端配置的模型单价估算。缺少单价或用量时显示 —。</p>
    </section>
    <div class="split">
      <section class="panel">
        <h2>策略实验 · 近 24 小时</h2>
        <p v-if="!data.policies.length" class="hint">暂无实验记录</p>
        <div v-for="r in data.policies" :key="r.mode" class="list-line">
          <strong>{{ r.mode }}</strong
          ><span>{{ r.runs }} 次 · 平均 {{ r.ms }} ms</span>
        </div>
      </section>
      <section class="panel">
        <h2>租户任务分布</h2>
        <p v-if="!data.jobs.length" class="hint">暂无入库任务</p>
        <div v-for="r in data.jobs" :key="r.state" class="list-line">
          <Status :value="r.state" /><strong>{{ r.total }}</strong>
        </div>
      </section>
    </div>
  </template>
</template>
