# 第十六阶段验收与复现记录

2026-12-28 在小主机完成。**最终复跑未达到盲测标准**。本轮验证了程序能运行、能报告风险、能切换和能拒绝放行。保留试点环境，不据此批准生产发布。

初学者可先读[第 26 课](../../docs/learn/26-盲测语义裁判与生产稳定性.md)。本页用于复现实验和核对数据。所有时间字段使用 UTC，表内延迟单位为毫秒，百分位取排序后第 ceil(p × n) 个数。

## 1. 数据与边界

- 知识代次 64，主部署双副本，独立 blue 数据库。小主机 4 个逻辑 CPU，7826 MiB 内存。部署使用 [demo](../../deploy/lab/compose.demo.yaml) 和 [edge](../../deploy/lab/compose.edge.yaml)，既有 PostgreSQL、Elasticsearch、Redis、Milvus、解析服务与 Nginx。问答选择 Elasticsearch，未把 Milvus 吞吐混入。
- 版本 `course-guide@1`，RERAG、NONE。主模型请求 deepseek-v4-flash，批准的回执别名 deepseek-flash。备份与裁判均使用 qwen-plus，发生降级时禁止自评。主服务请求超时配置 20 秒、SDK 重试 0，备用调用超时 15 秒。整次问答可包含多次请求。
- 08:42:46 UTC 在旧版本上冻结 [holdout-v1.jsonl](holdout-v1.jsonl)，线上题集 `holdout16@1`。缺省时点固定为 `2026-06-01T00:00:00Z`，显式时点优先。15 道课程、4 道零售正例、5 道拒答或转人工。和[开发集](cases.jsonl)的编号、规范化问句均无交集。共享知识库、部分事实和编题者，未做第三方盲审。首轮后只作回放。问答阶段只得问题、授权空间、维度、时点和版本。
- 首轮在 lab-v21 执行。随后因故障演练完善备用提示及公开降级码，添加在线质量窗口。lab-v22 对同一题集复跑，同时跑开发回归。没改题、标注或阈值。并行环境、模型非确定性都可能影响结果，不能将差异归因于某一处代码。
- 首轮报告按导出时状态保存。切换处理版本后，平台会动态将旧报告标成过期。原报告仍可查。归档删去了用户、答案全文、引用正文及模型原始回复，保留运行编号和逐题指标。未向外部发送报告。

| 批次 | 规则通过 | 裁判通过 | 联合通过 | 完整引用 | 拒答匹配 | 问答 P50 / P95 | 问答 / 裁判 Token |
|---|---:|---:|---:|---:|---:|---:|---:|
| [首次盲测](reports/s16/blind-first.json) | 23/24 | 22/24 | 22/24 | 18/19 | 5/5 | 2009 / 3252 | 81943 / 9560 |
| [同集复测](reports/s16/blind-replay.json) | 22/24 | 21/24 | 20/24 | 17/19 | 5/5 | 1971 / 3456 | 83198 / 9387 |
| [开发回归](reports/s16/development.json) | 60/60 | 未开 | — | 52/52 | 8/8 | 2253 / 4875 | 266316 / — |
| [计划重跑七题](reports/s16/monitor-run.json) | 7/7 | 未开 | — | 7/7 | — | 2209 / 4413 | 36422 / — |

盲测规则为规则通过、联合通过、完整引用均至少 90%，拒答原因全对，零错误和降级，P95 不超过 15000，候选问答 Token 不超过 220000，配对退步不超过 0。这里是单版本运行，没有配对退步统计。两轮各 24 份裁判回执，裁判 P95 分别为 878 和 1034。开发回归沿用原题集预算，单价未填，费用为空。裁判 Token 单列，未计入生成预算。最终盲测触发联合通过率和完整引用率两项阻断。未更改既有智能体发布策略，报告失败不会自动下架或自动绑定生产门禁。

[裁判校准](reports/s16/calibration.jsonl)含 6 个合成对照，按最终二元通过意见 6/6 符合预期。额外赠送流量的虚构断言被判完整性 1 分、支撑 2 分，分类理由存在偏差。这组小样本不足以估计裁判准确率。H02、H14、H16、H22 的逐题解释见学习文档。

## 2. 把压测当作可重算的实验

直接用浏览器打开[离线交互时间线](reports/s16/pressure.html)。选择场景与并发档位，可以点按任一请求看状态、耗时与检查结果。离线图由 `python deploy/lab/pressure-report.py` 读取归档重新生成，不调用网络。下载整个目录还能跟随图表底部链接看原始数据。

HTTPS 网关回环发起，证书校验开启，双副本 least_conn。每请求新建连接，端到端包含 TLS、鉴权、检索、外部模型、序列化和客户端读取。并发档位为固定数量的闭环线程，每条通道收到结果后再发下一次，无客户端重试。线程各承担固定数量，最后一批可能有部分通道先退出。客户端套接字超时 75 秒。首轮压力矩阵在 lab-v21，代码变更前后故障对照另列。

| 工作量 | 并发 | 请求数 | P50 | P95 | P99 | 有效回答/秒 |
|---|---:|---:|---:|---:|---:|---:|
| 课程新算 | 1 | 24 | 2638 | 3092 | 3609 | 0.395 |
| 课程新算 | 2 | 24 | 2578 | 2971 | 3022 | 0.738 |
| 课程新算 | 4 | 24 | 2517 | 2879 | 2983 | 1.477 |
| 课程新算 | 8 | 24 | 2533 | 3098 | 3243 | 2.847 |
| 零售未命中 | 1 | 24 | 1683 | 2042 | 2115 | 0.572 |
| 零售未命中 | 2 | 24 | 1809 | 2197 | 2392 | 1.110 |
| 零售未命中 | 4 | 24 | 1836 | 2184 | 2276 | 2.030 |
| 零售未命中 | 8 | 24 | 1752 | 2109 | 2273 | 3.944 |
| 零售热缓存 | 1 | 32 | 25 | 32 | 34 | 39.377 |
| 零售热缓存 | 2 | 32 | 24 | 29 | 30 | 81.390 |
| 零售热缓存 | 4 | 32 | 42 | 212 | 221 | 62.499 |
| 零售热缓存 | 8 | 32 | 62 | 100 | 100 | 111.678 |
| 零售单次突发 | 16 | 16 | 2017 | 2537 | 2537 | 4.722 |

前三组每档样本均通过来源、关键词、路径检查。零售突发有 12 个有效回答、4 个 HTTP 429，未重试，请求吞吐 6.295/s。所有请求含失败都进入分位数。检查来源与词项仅用于压测冒烟，无法替代语义裁判。每档样本有限，尤其热缓存单档仅 0.29–0.81 秒，P99 在这些样本量下等于最大值。不能从短时峰值推断容量、月可用性或服务承诺。

### 405 条样本索引

每份 JSONL 含分组头及后续 n 行观测，同目录 `-summary.jsonl` 为可重算摘要。早期组头未写 profile，按下表确定。`startMs` 是相对分组起点的偏移，`ms` 是本次经过时间。数据只留题号、时间、状态、路径、来源编号和追踪编号等，不留答案和密钥。追踪详情受原身份和留存周期限制。

| 逐请求记录 | 数量 | 实验说明 |
|---|---:|---|
| [probe](reports/s16/probe.jsonl) | 4 | 课程预检。K02、K03、K06、K08 |
| [fresh](reports/s16/fresh.jsonl) | 96 | 课程、空维度、不同 asOf，全部新算 |
| [cached](reports/s16/cached.jsonl) | 36 | 课程、空维度、相同时点。4 次预热后仍 0/32 命中，自动停止升压 |
| [hot](reports/s16/hot.jsonl) | 4 | 课程错配零售维度，四次预热均 NO_EVIDENCE，自动停止 |
| [retail-hit](reports/s16/retail-hit.jsonl) | 132 | B01、B02、B03、B06 按各自渠道，4 次预热另列，128 次全部命中 |
| [retail-miss](reports/s16/retail-miss.jsonl) | 96 | 同一组零售题，改变精确时点，全部新算 |
| [retail-burst](reports/s16/retail-burst.jsonl) | 16 | 超过两实例 6+6 入口并发名额，保留被限流的响应 |
| [fallback](reports/s16/fallback.jsonl) | 8 | 首次隔离断主。6 次答案校验失败、2 次返回答案但公开降级码过于笼统 |
| [unavailable](reports/s16/unavailable.jsonl) | 5 | 断主且关闭备用，全部 503。HTTP 失败是本组期望结果 |
| [fallback-v22](reports/s16/fallback-v22.jsonl) | 8 | 改进后重试同场景。8 次均为带引用的降级回答，同键重复未命中缓存 |

[临时容器指标](reports/s16/fault-counters.json)取自每轮结束前的 Prometheus 输出，记录主调用失败、备用调用成功、断路器状态和跳过的主调用数。单容器通过 127.0.0.1:18089 直接访问，关闭评测 worker，主对话地址只在该容器指向本机无服务端口。仍连接试点库、真实检索和备用服务，因此试点监控可见演练痕迹。无故障注入 HTTP 接口。两轮备用都成功调用 16 次，只有第二轮业务验收全部通过。

## 3. 复现

### 本地离线验证

在项目根目录使用 Python 3 标准库，不需要访问数据库或模型。

```sh
python deploy/lab/check-stability.py
python deploy/lab/stability.py --summarize evaluation/lab/reports/s16/retail-burst.jsonl
```

检查盲测文件指纹、题目交集、逐题分数、全部压测分组、重复提交、告警恢复及裁判对照。指纹按 UTF-8、统一 LF、去除首尾空白计算。不要用 -O 关闭检查脚本的断言。

### 小主机真实验证

按[部署手册](../../deploy/lab/README.md)准备配置和转发。以下命令在已授权小主机的项目副本中执行。每轮使用新目录，保留原始记录。问答、定时评测、校准和故障演练会消耗真实模型额度。尽量独占测试窗口，留意每个身份每实例每自然分钟的 120 次请求限制。

```sh
out=$(mktemp -d)
sudo python3 deploy/lab/stability.py --mode fresh --profile course > "$out/course.jsonl"
sudo python3 deploy/lab/stability.py --mode fresh > "$out/miss.jsonl"
sudo python3 deploy/lab/stability.py --mode cached > "$out/hit.jsonl"
sudo python3 deploy/lab/stability.py --mode burst > "$out/burst.jsonl"
python3 deploy/lab/stability.py --summarize "$out/miss.jsonl"
sudo python3 deploy/lab/fault-drill.py fallback > "$out/backup.jsonl" 2> "$out/backup.log"
sudo python3 deploy/lab/fault-drill.py unavailable > "$out/down.jsonl" 2> "$out/down.log"
sudo python3 deploy/lab/calibrate-judge.py rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/SemanticJudge.java > "$out/judge.jsonl"
```

`--mode probe --profile course` 可先做四题探测。`--mode cached --profile course` 和 `--mode cached --profile mismatch` 复现两个失败控制组，预期非零退出。常规分组有 429 或通过不足 75% 就停止提高并发。突发模式仅一批。演练创建临时容器，退出时按容器 ID 停止，Compose 自动移除。演练前确保回环端口 18089 空闲，勿在生产环境执行。

进入「质量评测」选现有冻结题集和 `course-guide@1`，勾选独立裁判，不选基线。新装环境先导入 JSONL，并将空缺时点显式设为上述固定值，按本页阈值建题集。请求里的 `semantic=true` 对候选和对照同时生效。报告导出示例和演练命令如下，编号只在本试点数据库有效。

```sh
sudo python3 deploy/lab/export-quality.py 669a279b-06c7-43a9-a4b5-9d7b0efa4438 > "$out/first.json"
sudo python3 deploy/lab/check-monitor.py f34548e1-1070-46da-ace1-5f61f0b582e1 > "$out/watch.json"
```

[巡检历史](reports/s16/monitor.json)记录一次重跑，重复旧修订收到 409，给新副本临时加争议后触发告警，再解除模拟争议并停用。没有改模板或发布策略。[在线窗口](reports/s16/pulse-alert.json)单独记录降级与告警。[恢复快照](reports/s16/pulse-recovery.json)记录故障移出窗口后告警解除。运维页面可看最近 12 个窗口。主动定时重跑已停，本地聚合持续运行。未配置外部通知接收人。

## 4. 发布与回退

- 本地 JDK 21 Maven 全量 1440 项通过，失败、错误、跳过均为 0。隔离 PostgreSQL 与 Elasticsearch 实测完成后已停用测试服务。前端 21 项通过，类型和构建通过，打包核对 20 个管理端文件。真实 Chrome 覆盖五种角色、16 个页面、390 和 1440 像素宽度及巡检和判分明细。
- 主实例 18080、副本 18082、blue 18081 健康。两轮均经已存在的 promote.sh 与真实问答冒烟。首轮 JAR SHA-256 为 `622b97ec977f32c2fbf32b5310a59962518d45730ed4a42370e9ca401f89541e`。最终 JAR 为 `373d4b0183ff220676c6fd3738e99791eb5b30dcbcf443bef2896eaa988cd16b`。最终配置为 `fc62876799456451ba686b99946ce550a342ce619af956acb7b91efb04bb99fd`。
- 回退前停用付费计划，等待在途评测结束。小主机 `/opt/rerag-demo/releases/before-stability-s16-b` 为 lab-v21，`before-stability-s16-a` 为 lab-v20。按部署手册校验备份并使用原发布工具恢复 JAR 和匹配配置。新增表保留数据。回到不认识语义策略的旧版本前，应冻结发布并确认旧程序能读取新 JSON，必要时按备份恢复匹配的数据库。此次未对试点库执行破坏性回滚。
