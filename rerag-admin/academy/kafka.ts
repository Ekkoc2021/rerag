// One outstanding delivery at a time. Group assignment and DB time are deterministic teaching aids.
export const log = [['A', 'C'], ['B'], ['D']]
export const groups = ['入库组', '观察组']
type Task = 'QUEUED' | 'RETRY' | 'DONE'
type Delivery = { partition: number; offset: number; id: string; handled: boolean }
export function newLab() {
  return {
    group: 0,
    members: 2,
    partition: 0,
    saved: groups.map(() => log.map(() => 0)),
    pending: null as Delivery | null,
    tasks: Object.fromEntries(log.flat().map((id) => [id, 'QUEUED'])) as Record<string, Task>,
    writes: 0,
    reads: 0,
    note: '先取 P0 的 A。猜一猜，取到消息时哪个数字会增加？',
  }
}
type Lab = ReturnType<typeof newLab>
export function position(lab: Lab, partition: number) {
  return lab.saved[lab.group][partition] + Number(lab.pending?.partition === partition)
}
export function poll(lab: Lab) {
  if (lab.pending) return
  const partition = lab.partition
  const offset = lab.saved[lab.group][partition]
  const id = log[partition][offset]
  if (!id) return
  lab.pending = { partition, offset, id, handled: false }
  lab.reads++
  lab.note = '读到 ' + id + '，position 前进一格。先处理，再提交。'
}
export function handle(lab: Lab, fail = false) {
  const item = lab.pending
  if (!item || item.handled) return
  item.handled = true
  if (lab.group === 1) lab.note = '观察组只读，不改变入库状态。'
  else if (lab.tasks[item.id] !== 'QUEUED')
    lab.note = '任务已完成或尚未到重试时间。忽略这条重复通知，仍可提交位点。'
  else if (fail) {
    lab.tasks[item.id] = 'RETRY'
    lab.note = '已保存失败和下次重试时间。此时可以提交，任务仍待重试。'
  } else {
    lab.tasks[item.id] = 'DONE'
    lab.writes++
    lab.note = '任务已写成 DONE。现在模拟重启，再取一次，看是否重复写入。'
  }
}
export function commit(lab: Lab) {
  const item = lab.pending
  if (!item?.handled) return
  lab.saved[lab.group][item.partition] = item.offset + 1
  lab.pending = null
  lab.note = '已保存下次读取位置。日志仍在，切换消费组可以独立读取。'
}
export function restart(lab: Lab) {
  lab.pending = null
  lab.note = '从本组上一次提交位置恢复，数据库状态保留。再点“取一条”。'
}
export function advance(lab: Lab) {
  const due = Object.keys(lab.tasks).filter((id) => lab.tasks[id] === 'RETRY')
  for (const id of due) lab.tasks[id] = 'DONE'
  lab.writes += due.length
  lab.note = '模拟 3 秒后数据库轮询重试成功。Kafka 的提交位置没有变化。'
}
