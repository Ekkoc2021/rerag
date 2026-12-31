<script setup lang="ts">
import { ref,computed } from 'vue'
import { download } from './model'
import { drills } from './incident'
import report from './incidents.json'
const active=ref(0)
const pick=ref(-1)
const note=ref('')
const task=computed(()=>drills[active.value])
const pair=computed(()=>report.cards[task.value.id])
const chart=[{title:'上阶段 · 集中提交',...report.before},{title:'本阶段 · 控制发送速度',...report.paced}]
function open(i:number) {
  active.value=i
  pick.value=-1
  note.value=''
}
</script>
<template>
  <div class="tabs"><button v-for="(d,i) in drills" :key="d.id" :aria-pressed="active===i" @click="open(i)">{{ d.id }}</button></div>
  <section>
    <div class="kicker">教学环境真实记录 · {{task.id}} · {{pair[0].sse?'流式':'普通'}}</div>
    <h2>{{task.title}}</h2>
    <p>{{task.symptom}}</p>
    <pre>{{JSON.stringify(pair[0],null,2)}}</pre>
    <h3>先做哪项检查？</h3>
    <div class="tabs"><button v-for="(choice,i) in task.options" :key="choice" :aria-pressed="pick===i" @click="pick=i">{{choice}}</button></div>
    <div v-if="pick!==-1" class="hint" :class="{caution:pick!==task.right}">
      <b>{{pick===task.right?'定位正确':'先看这条线索'}} · {{task.options[task.right]}}</b>
      <p>{{task.reason}}</p>{{task.action}}
    </div>
  </section>
  <section v-if="pick!==-1">
    <h3>复测记录</h3>
    <pre>{{JSON.stringify(pair[1],null,2)}}</pre>
    <label>写下影响、止损、根因、验证和回退条件
      <textarea class="postmortem" maxlength="2500" rows="4" v-model="note" placeholder="仅在本页暂存，换题前可下载。请勿写入个人信息。"></textarea>
    </label>
    <button class="outline" @click="download('review-'+task.id+'.json',{task,choice:task.options[pick],pair,note})">保存复盘</button>
  </section>
  <template v-if="active===0 && pick!==-1">
    <div class="columns"><section v-for="c in chart" :key="c.title">
      <div class="kicker">{{c.title}}</div><div class="figure">{{c.p99}} ms</div>
      <b>调用端 P99 · {{c.passed}}/300 通过</b>
      <p>最终 HTTP P99 {{c.http99}} ms<br>调用端 P95 {{c.p95}} ms · 发生退避 {{c.waited}} 次请求</p>
    </section></div>
    <p>本轮按间隔放行，整批耗时 {{(report.wall/1000).toFixed(1)}} 秒，最大发送偏移 {{report.drift}} ms。主动排程在请求计时之外，不能用这个实验宣称突发并发能力提升。</p>
  </template>
</template>
<style scoped>
.postmortem {display:block;width:100%;margin-top:8px;border:1px solid var(--line);border-radius:12px;padding:12px;resize:vertical}
</style>
