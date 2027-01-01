<template>
  <figure aria-label="一个入库任务在数据库、Kafka 和消费组之间的路径示例">
    <figcaption>一条消息的去向　·　示例 A 代表任务 UUID</figcaption>
    <div class="row"><b>01　PostgreSQL</b><span>id = A　│　光猫手册全文　│　QUEUED</span></div>
    <p>↓　发布线程只发任务号</p>
    <section>
      <small>02　Kafka Topic</small>
      <strong>rerag.ingestion.v1</strong>
      <div v-for="(owner, i) in owners" :key="i" class="lane" :class="{ chosen: i === 2 }">
        <b>P{{ i }}</b>
        <span>40</span>
        <span v-if="i === 2" class="record">41　Key A · Value A</span>
        <span v-else-if="i === 1">41</span>
        <small>→ {{ owner }}</small>
      </div>
    </section>
    <p>↓　组内每个分区交给一人</p>
    <div class="row"><b>03　Worker 乙</b><span>取出 A → 回表领任务 → 处理成功写 DONE</span></div>
    <p>↓　组 rerag-blue-ingestion-v1 保存下一次的起点</p>
    <div class="row"><b>04　P2 提交 42</b><span>日志里的 41 仍在，其他组可以独立读取。</span></div>
  </figure>
</template>
<script setup lang="ts">
const owners = ['甲', '甲', '乙']
</script>
<style scoped>
figure {
  background: #f1f7f6;
  color: #204a46;
  border: 1px solid #d3e5e1;
  border-radius: 16px;
  padding: clamp(12px, 3vw, 24px);
  margin: 20px 0;
  font-size: 14px;
}
figcaption {
  font-weight: 700;
  margin-bottom: 14px;
}
.row,
section {
  border: 1px solid #dcebe7;
  border-radius: 10px;
  padding: 12px;
  background: white;
}
.row,
.lane {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 14px;
}
.row b {
  min-width: 10em;
}
figure p {
  font: inherit;
  font-size: 13px;
  color: #496c65;
  margin: 9px 2px;
}
strong {
  display: block;
  margin: 4px 0 12px;
  font: 600 16px monospace;
}
.lane {
  border-top: 1px solid #eef3f2;
  padding: 7px 0;
  gap: 5px;
  font-variant-numeric: tabular-nums;
}
.lane b {
  margin-right: 5px;
}
.lane span {
  background: #e7eeed;
  border-radius: 6px;
  padding: 4px 7px;
  font-size: 12px;
}
.lane .record {
  background: #0a7062;
  color: white;
  font-weight: 600;
}
.lane small {
  margin-left: auto;
}
.chosen {
  color: #0a7062;
}
</style>
