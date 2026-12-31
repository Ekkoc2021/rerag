# 第 65 阶段 · 收到了文档，什么时候可以向用户说“已处理”

## 先分清三个时点

营业厅上传资费调整说明，装维上传一批设备手册，网运上传故障预案。HTTP 202 表示工作已经被登记，此时不能承诺搜索能查到。Kafka 发出通知是第二个时点。只有 Worker 完成解析与索引、按正确租约写回 DONE，才有处理结果。是否已经进入业务可见版本仍以既有发布流程为准。

```mermaid
sequenceDiagram
  participant A as API
  participant P as PostgreSQL
  participant K as Kafka
  participant W as Worker
  A->>P: 写入任务，同一行携带 publish_after
  P-->>A: 返回任务编号
  A->>K: 只发送任务 UUID
  K-->>A: acks=all
  A->>P: 清除待发送标记
  K->>W: 任务通知
  W->>P: SKIP LOCKED 抢占并取得 lease
  W->>W: 再检查发布权限、解析和索引
  W->>P: 带租约提交结果
  W->>K: 提交消费进度
```

## 为什么数据库和消息都需要

假如先写库再发送，进程在两步之间退出，消息就丢了。这里把待发送时间存在任务本身，同一条 INSERT 把任务与发送意图同时持久化。IngestionBridge.publish 用单条 SQL 取得发送资格，将下一次可发时间后移 15 秒，网络操作不持有数据库行锁。发送成功后如果来不及清标志，会重发。重复通知无法绕过 IngestionQueue.claim 的状态和租约校验。

消费线程一次读取一条，成功处理或已安全落进重试状态后提交 offset。数据库连接异常则放弃本次消费者，重新从已提交位置读取。配置 Kafka 时，首次任务超过 45 秒仍未领取，数据库轮询也可以接手。依据是任务更新时间，即使 Kafka 正常但消费积压也会触发。未配置 Kafka 时直接轮询。已领取的处理最长占位 10 分钟，超时后允许接管。重试间隔随尝试次数平方增长，三次失败留在 FAILED 状态供管理员查看和人工重投。这里的失败队列由数据库承担。副作用仍要按文档和版本保持幂等，不能对外声称所有步骤都只执行一次。

## 实验

1. 从获准的开发电脑通过 SSH 将 [脚本](../../deploy/scale/kafka-lab.sh) 以 LF 换行传到小主机运行。它复用已有开发 ACL，只让发起电脑访问 15447，主题 rerag.ingestion.v1 有 3 个分区、单副本，内容只允许 UUID。明文实验网络只适合隔离环境。
2. 构建项目，运行 `python scripts/scale/queue.py`。它在 review 空间登记一个带随机版本标识的演练文档，保留作验证。两个 Java 进程使用同一主题，API 与 Worker 分别为 18665、18675。请求体相同的重复提交拿到同一个编号，篡改内容且版本不变应得 409。
3. 查看 [真实记录](../../evaluation/scale/65/functional.json)。本轮 202 受理，状态经过 QUEUED、RUNNING、DONE，attempts 等于 1，sent 和 claimed 分别为 1。另查消费组的全部三个分区，LAG 已为 0。旧版只能等轮询，新版可观察到发送与领取两个独立步骤。没有凭这次功能验证推断吞吐提升。
4. 断点放在 publish 的 send 后和 claim 的更新语句上。想观察重复消费，可在自己的隔离库用相同任务号再次发送，检查 ignored 加一，DONE 任务不会重建索引。想模拟积压，可先只启 API，再启 Worker。

## 部署和故障处理

配置 `rerag.ingestion.kafka.bootstrap`，可用 `rerag.ingestion.kafka.topic` 隔离不同环境，用 `rerag.ingestion.kafka.client-file` 指向受控挂载的 Kafka SSL/SASL properties。生产集群需要独立 ACL、多副本、合理的最少同步副本数、稳定存储和容量监控。未配置 bootstrap 时维持原轮询链路。老版本和新版本混跑时旧 Worker 可能先领取任务，观察 ignored 计数再判断是否漏处理。

第一次从 Windows 直接输送脚本，最后一个空行携带 CR，shell 返回非零。已核查主题、访问代理及真实消费，给脚本加 LF 约束。排障先看哪一步已经完成，避免重复创建资源。实验结束按需停止 rerag-scale-access 和 rerag-scale-broker，数据库中的任务记录仍然保留。
