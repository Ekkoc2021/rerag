<script lang="ts">
// A chapter change must not behave like a fresh consumer group.
import { ref } from 'vue'
import { newLab } from './kafka'
const sharedLab = ref(newLab())
</script>
<script setup lang="ts">
import { computed } from 'vue'
import { log, groups, position, poll, handle, commit, restart, advance } from './kafka'
const lab = sharedLab
const saved = computed(() => lab.value.saved[lab.value.group])
const lag = computed(() => log.map((partition, i) => partition.length - saved.value[i]))
const canFail = computed(
  () =>
    lab.value.pending &&
    !lab.value.pending.handled &&
    lab.value.group === 0 &&
    lab.value.tasks[lab.value.pending.id] === 'QUEUED',
)
</script>

<template>
  <section class="kafka" aria-label="Kafka 分区实验">
    <div class="row">
      <b>分区实验 · 离线模拟</b>
      <button class="text" @click="lab = newLab()">重置实验</button>
    </div>
    <div class="controls">
      <label
        >消费组
        <select
          v-model="lab.group"
          :disabled="!!lab.pending"
          @change="lab.note = '各组保存自己的进度。观察组只读。'"
        >
          <option v-for="(name, i) in groups" :value="i" :key="name">{{ name }}</option>
        </select>
      </label>
      <label
        >组内人数
        <select v-model="lab.members" :disabled="!!lab.pending">
          <option v-for="n in 4" :value="n" :key="n">{{ n }}</option>
        </select>
      </label>
      <span>空闲 {{ Math.max(0, lab.members - log.length) }} 人</span>
    </div>
    <small>同一主题有三个分区。方格左侧是 offset，字母是任务号。分配按轮转示意。三讲共享本页进度，刷新网页或点重置会清空模拟数据。</small>
    <button
      class="part"
      v-for="(partition, i) in log"
      :key="i"
      :aria-pressed="lab.partition === i"
      :disabled="!!lab.pending && i !== lab.partition"
      @click="lab.partition = i"
    >
      <b>P{{ i }} · 成员 {{ (i % lab.members) + 1 }}</b>
      <span class="blocks">
        <span
          v-for="(id, j) in partition"
          :key="id"
          :class="{ done: j < saved[i], reading: lab.pending?.id === id }"
          >{{ j }} · {{ id }}</span
        >
      </span>
      <span>积压 {{ lag[i] }}</span>
    </button>
    <div class="numbers">
      <span
        >当前位置 <b>{{ position(lab, lab.partition) }}</b
        >position</span
      >
      <span
        >已提交 <b>{{ saved[lab.partition] }}</b
        >committed</span
      >
      <span
        >日志末端 <b>{{ log[lab.partition].length }}</b
        >end</span
      >
    </div>
    <small>当前 P{{ lab.partition }} 的积压 lag = 日志末端 − 已提交位置 = {{ lag[lab.partition] }}</small>
    <div class="controls">
      <button class="primary" :disabled="!!lab.pending || !lag[lab.partition]" @click="poll(lab)">
        取一条
      </button>
      <button :disabled="!lab.pending || lab.pending.handled" @click="handle(lab)">处理</button>
      <button :disabled="!canFail" @click="handle(lab, true)">模拟失败</button>
      <button :disabled="!lab.pending?.handled" @click="commit(lab)">提交位点</button>
      <button @click="restart(lab)">模拟重启</button>
      <button :disabled="!Object.values(lab.tasks).includes('RETRY')" @click="advance(lab)">
        推进数据库时钟
      </button>
    </div>
    <div role="status">{{ lab.note }}</div>
    <div class="summary">共读取 {{ lab.reads }} 次 · 成功入库 {{ lab.writes }} 次</div>
    <small
      >任务表　<span v-for="(state, id) in lab.tasks" :key="id">{{ id }} {{ state }}　</span></small
    >
    <small
      >橙色表示已取未提交，绿色表示已提交。切组前先提交或模拟重启。RETRY 表示数据库中等待重试的 QUEUED
      任务。这里不连接真实集群。</small
    >
    <details>
      <summary>先猜再试 · A 已入库，没提交位点就断电，恢复后读什么？</summary>
      <p>
        重置，取一条，处理，模拟重启，再取一条。又读到 A，因为入库组保存的位置仍为
        0。再次处理只会忽略，提交后才能继续读 C。
      </p>
    </details>
    <details>
      <summary>先猜再试 · 为什么积压为 0，手册还没入库？</summary>
      <p>
        重置，选 P1，取一条，模拟失败，提交位点。B
        仍在任务表等待重试。推进数据库时钟，比较任务状态和已提交位置。
      </p>
    </details>
  </section>
</template>

<style scoped>
.kafka details {
  margin-top: 10px;
  border-top: 1px solid var(--line);
  padding-top: 10px;
}
.kafka summary {
  cursor: pointer;
  color: var(--teal);
  font-weight: 600;
}
.kafka details p {
  font-size: 14px;
  margin-top: 8px;
}
.kafka {
  margin: 20px 0;
  padding: clamp(12px, 3vw, 24px);
  background: #f4f9f8;
  border: 1px solid #c9e7df;
  border-radius: 18px;
  font-size: 14px;
}
.kafka small {
  display: block;
  line-height: 1.7;
  margin: 8px 0;
  color: #506d71;
}
.kafka select,
.controls button:not(.primary) {
  border: 1px solid #c7dbd7;
  background: white;
  border-radius: 9px;
  padding: 7px;
  color: #184541;
}
.controls button:not(.primary):enabled:hover {
  border-color: var(--teal);
}
.controls,
.numbers,
.blocks,
.part {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.controls,
.numbers {
  margin: 14px 0;
}
.numbers span {
  flex: 1;
  min-width: 65px;
  font-size: 13px;
}
.numbers b {
  display: block;
  font-size: 24px;
  line-height: 1.4;
  font-variant-numeric: tabular-nums;
}
.kafka label {
  display: flex;
  gap: 5px;
  align-items: center;
}
.part {
  display: grid;
  grid-template-columns: auto 1fr auto;
  margin: 6px 0;
  padding: 10px;
  width: 100%;
  background: white;
  border: 1px solid var(--line);
  border-radius: 10px;
  font-size: 13px;
}
.part[aria-pressed='true'] {
  border-color: var(--teal);
  box-shadow: 0 0 0 1px var(--teal);
}
.blocks span {
  background: #e7eef5;
  padding: 3px 9px;
  border-radius: 5px;
  font-variant-numeric: tabular-nums;
}
.blocks .done {
  background: #caefe2;
  color: #075c4a;
}
.blocks .reading {
  background: #ffe3bd;
  color: #743900;
}
.kafka [role='status'] {
  border-left: 3px solid var(--teal);
  padding: 6px 10px;
  color: #0b554c;
}
.summary {
  font-weight: 600;
  margin-top: 14px;
}
</style>
