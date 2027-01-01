<script setup lang="ts">
import { onBeforeUnmount, ref } from 'vue'
import { ArrowUpRight } from '@lucide/vue'

const url = '/learn/kafka-cluster.html'
const height = ref(600)
let observer: ResizeObserver | undefined

// The standalone guide also serves a compact diagram via #embed. Its text wraps
// differently at each step, so let the article scroll instead of nesting scrollbars.
function followDiagram(event: Event) {
  observer?.disconnect()
  const frame = event.currentTarget as HTMLIFrameElement
  const diagram = frame.contentDocument?.querySelector('figure')
  if (!diagram) return
  observer = new ResizeObserver(() => {
    height.value = Math.ceil(diagram.getBoundingClientRect().height) + 2
  })
  observer.observe(diagram)
}

onBeforeUnmount(() => observer?.disconnect())
</script>

<template>
  <figure class="cluster">
    <figcaption>
      <strong>一条消息，三台 Broker</strong>
      <a class="text" :href="url" target="_blank" rel="noopener">
        查看磁盘布局与 RocketMQ 对照 <ArrowUpRight />
      </a>
    </figcaption>
    <p>光猫手册的正文在 PostgreSQL。下面的 A 代表任务号，按顺序切换五步，看它怎样抵达 Worker 乙。</p>
    <iframe
      title="Kafka 三副本消息路径"
      sandbox="allow-same-origin"
      :src="url + '#embed'"
      :height="height"
      @load="followDiagram"
    ></iframe>
  </figure>
</template>

<style scoped>
.cluster {
  margin: 0 0 24px;
}
.cluster figcaption {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
}
.cluster p {
  font-size: 14px;
  line-height: 1.7;
  margin: 10px 0 16px;
}
.cluster iframe {
  display: block;
  width: 100%;
  border: 0;
}
</style>
