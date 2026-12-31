# 第 70 阶段　课程和位点实验验证记录

从[18 讲目录](../../docs/stack70/README.md)进入。学习实验保持离线，小主机未启动。既有 Kafka 入库记录与本轮模拟分开保存。没有运行线上模型、压测、真实 broker 选主或重平衡演练。

## 先看断电重读

在仓库根目录执行 `node scripts/academy/kafka-lab.mjs`。使用 JDK 21、缓存的 Kafka Java 客户端 3.9.1 和 SLF4J API。未绑定日志实现时会出现 SLF4J 提示。以下是本轮标准输出。

```text
start                position=0 committed=0
DONE before commit   position=1 committed=0
restore              position=0 committed=0
replayed, ignored    position=1 committed=0
commitSync           position=1 committed=1
PASS deliveries=2 business_writes=1
```

[Java 示例](../../scripts/academy/KafkaLab.java) 用 MockConsumer 的 assign、poll、seek、committed 与 commitSync 演示位点。用集合模拟已保存的任务编号，用 seek 和再次投递记录模拟恢复。示例刻意保存起点 0。两次读取、一次写入来自这个集合的去重规则。真实任务领取要另看 [IngestionQueue.claim](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/IngestionQueue.java#L117) 及[历史入库验证](../scale/65/functional.json)。

## 可复现检查

下列命令在仓库根目录运行。学习中心需要 Node 22.13 以上，已安装 rerag-admin 依赖。浏览器测试使用本机 Chrome，默认路径见脚本，其他机器设置 CHROME_PATH。先关闭占用 18180 的学习中心。Java 练习验证需要 PATH 中的 java 与 javac 均为 21。

|命令|本轮结果|
|---|---|
|`npm.cmd --prefix rerag-admin run academy:build`|类型检查和 Vite 构建通过|
|`npm.cmd --prefix rerag-admin run academy:test`|20 项通过，含重复通知、独立消费组、积压清零后数据库重试|
|`node rerag-admin/academy/tests/journey.mjs`|1366 和 390 像素宽度离线通过，检查 18 讲入口、页面宽度、分区交互、原七站路径|
|`python -B scripts/academy/anchors.py`|176 个源码位置通过，原源码课 86、面试 30、本期 60|
|`python -B -X utf8 evaluation/source28/lessons.py`|18 讲链接、测试入口、参考实现及作业在填写前后均按预期通过|
|`python -B -X utf8 evaluation/interview29/build.py --check`|150 道主问题与追问、30 组故障题、20 个实验、10 个设计题的静态页面一致|
|`python -B scripts/scale/verify.py`|10 篇分布式章节及历史实验的离线复核通过|

旧教程中缓存读写断点指向字段和构造参数校验，已换成单轮 lookup 与 publish。同步复核旧版检索、会话、准入和熔断位置。按[源码课构建说明](../source28/README.md)重新生成离线阅读器，桌面和手机检查通过，含 19 张图、55 个提问和 86 段源码。以后如语句发生变化，先阅读新调用链、修订教材，再更新断点基准并复核离线页面。

## 新手可以独立复测的反例

- 同一分区的 A 已成功写入，位点未提交便重启。应重读 A，成功次数仍为 1。
- 入库组读完 A，观察组仍从 0 读取。切换组前必须结束或中止手里的记录。观察组不写业务表。
- 选择 P1，B 首次处理失败，持久记录重试后提交位点。P1 lag 为 0，B 仍待重试。推进时钟后 B 成功，已提交位置保持 1。
- 三个分区分给四名组员，示意图有一人空闲。界面采用固定分配演示，真实分配取决于组协议与分配策略。
