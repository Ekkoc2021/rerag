<script setup lang="ts">
import { computed, ref } from 'vue'
import { download } from './model'
import { clauses, decide, goals } from './policy'
const targets=ref([0,1])
const selected=ref([0,1,2,3])
const output=computed(()=>decide(targets.value,selected.value))
</script>
<template>
  <div class="columns">
    <section><div class="kicker">01　定义验收条件</div><h2>要回答哪几件事？</h2>
      <label v-for="(goal,i) in goals" :key="goal"><input type="checkbox" :value="i" v-model="targets">{{goal}}</label>
      <p>先尝试让前两个子问通过，再制造一次冲突。只有第 2 版、已授权、关系匹配的唯一事实可用。</p>
    </section>
    <section><div class="kicker">02　组合合成条款</div><h2>哪些资料进入候选？</h2>
      <label v-for="(c,i) in clauses" :key="i">
        <input type="checkbox" :value="i" v-model="selected">{{ c.body }} · v{{ c.version }}
        <small>{{ output.rows[i].reason }}</small>
      </label>
    </section>
  </div>
  <section>
    <h3>03　查看逐项判断</h3>
    <div class="hint" :class="{caution:!output.pass}"><b>{{ output.pass?'可以回答':'整题停止' }}</b>
      <p v-for="r in output.checks" :key="r.goal">{{goals[r.goal]}}　{{r.message}}</p>
      <p v-if="!targets.length">先选一个子问</p>
    </div>
    <p>这里用已标注的关系模拟审核。下一步在本地写 Java，再把一个反例带回项目测试。</p>
    <div class="row actions">
      <a class="primary" href="#code/20">打开 Java 练习 20</a>
      <button class="outline" @click="download('circuit-policy.json',{goals,targets,selected,output})">导出测试用例</button>
      <button class="text" @click="targets=[0,1];selected=[0,1,2,3]">恢复初始条件</button>
    </div>
  </section>
</template>
