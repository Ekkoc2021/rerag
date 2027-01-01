# 第 79 至 90 阶段应用层验收

范围为本机 JDK 21、Spring Boot、浏览器及已构建页面。Java 测试使用 H2 的 PostgreSQL 兼容模式、受控并发和本机回环网络。这里只评估程序行为。没有启动小主机服务、采集线上数据、使用真实客户数据或向付费模型发请求。[十二讲入口](../../docs/learn/README.md)和[首个资源登记示例](../../docs/learn/79-动态模型资源与凭证轮换.md)可配合阅读。

## 回归结果

两次完整 Maven package 都成功。最终一次发现 1689 项，实际执行通过 1612 项，失败和错误均为 0。77 项跳过，包含 PostgreSQL 持久层契约 49 项、Elasticsearch 契约 25 项、Redis 热点缓存 1 项和存储拓扑 2 项。分模块计数与跳过类名见 [results.json](results.json)。没有用 H2 结果填补 PostgreSQL 集成项。

管理端 38 项和学习中心 25 项测试通过，两个生产包构建成功。Chrome 无头验证覆盖 1366 与 390 像素宽度，逐项检查十二讲入口、调整容量、登记别名、定向测试、启用和页面横向溢出。单独启动打包的 ReragApplication 后，健康、知识问答 HTML、管理端 HTML 和共享流式脚本都返回预期内容，之后已停止测试进程。

## 如何判断确实走了资源池

[ResourceWireTest](../../rerag-app/rerag-boot/src/test/java/com/rerag/boot/api/ResourceWireTest.java) 使用 JDK keytool 在临时目录生成一天期测试证书。测试信任库只作用于本次客户端。供应商由本机 HttpsServer 模拟，真实 HTTP 请求携带测试凭证。生产代码的目标仍要求 HTTPS。管理员写入使用 Spring MVC 的测试请求，业务调用从 ModelControl 进入。

| 顺序 | 行为 | 可复验的判据 |
|---|---|---|
| 1 | 登记同一组的 a、b，普通外呼先发给 a | 收到 401，只暂停 a |
| 2 | 在同一调度周期尝试 b | 收到 ordinary，不能把 a 的失败当成功 |
| 3 | 在下一次请求前替换 b 的凭证文件 | 旧值不能访问流式接口，返回 stream，流式尝试记录 1 条 |
| 4 | 查询共享账本与本机样本 | 在途 0、组内预约 3、b 的成功调用 2、响应无密钥 |
| 5 | 停用 b 后定向探测再发普通请求 | 探测单独计数，普通请求在本地被拦，不发生第五次外呼 |

测试覆盖普通与流式的模型调用分支。客户端没有连接真实模型，真实合同额度、服务端模型别名、推理参数兼容性和按账单计费均需要部署后另验。测试没有把控制器、所有中间件、浏览器和真实模型连接成一条生产业务链路。

## 现场问题与修复

| 阶段 | 复现 | 修正和边界 |
|---|---|---|
| 79–81 | 同组两把凭证，空位只有一个，第一把 429 | ResourceCatalogTest 按组预约与冷却，改投独立组。401 只影响对应别名 |
| 82 | 首轮 23 项中有 1 项失败，取消后立刻检查队列，预期 0 仍观察到 1 | 改用可中断条件等待，测试等待线程结束再断言中断信号、排队数和活动数。没有把这次竞态夸大为生产事故 |
| 83 | 相似问题可能跨业务范围复用 | FaqAliasesTest 检查公共单轮等价表，拒绝数字和歧义映射；HotAnswerTest 检查到期、合并和故障 |
| 84 | 串行执行时两路不能重叠 | ParallelRecallTest 用门闩证明重叠、占满时跳过向量、超时保留关键词。没有用单测耗时推算延迟收益 |
| 85 | 慢浏览器、尾帧不完整、断线重试 | LiveSocketTest 使用真实回环 Tomcat；LiveDeliveryTest 校验游标和非阻塞写；stream.test.mjs 检查恢复协议 |
| 86 | 过期任务持有旧令牌仍可能写回 | JobFenceTest 模拟过期、被接管和重复写入；非法 Kafka 消息只保留定位坐标。未做 Broker 联调 |
| 87 | 节点即将关闭时仍有新请求到达 | DrainPolicyTest 检查停止接单、取消保留、迟到就绪事件不能重新接单 |
| 88 | 分块响应没有声明总长度 | BoundedChatBodyTest 累计真实字节并取消超限读取；不代表已经完成生产堆调优 |
| 89 | 慢失败与用量不明容易被平均数掩盖 | ModelWindowTest 以已知分布验最近秩、上限与过期，缺失回执不用于费用估算 |
| 90 | 首轮学习测试 25 项中有 1 项失败，旧断点 ElasticsearchEvidenceIndex.compare 指向空行 | 对齐后台源码、分布式专题的源文件行号，复测全部通过 |

## 复现顺序

从仓库根目录执行。先构建 UI 再打包，才能让 JAR 中的管理端资源对应本次代码。在 Windows 本机使用 JDK 21、IDEA 的 Maven 3 和项目 .m2 依赖缓存，临时产物放在仓库的 .m2 下。

```shell
npm --prefix rerag-admin run build
npm --prefix rerag-admin run academy:build
npm --prefix rerag-admin test
npm --prefix rerag-admin run academy:test
node rerag-admin/academy/tests/application-browser.mjs
mvn -f rerag-app/pom.xml -pl rerag-boot -am package
node scripts/scale/application90.mjs
```

浏览器脚本可用 RERAG_CHROME 指定 Chrome，前后台接口使用合成管理员响应。Java 启动脚本绑定 127.0.0.1 的随机端口，指定内存检索和隔离配置，退出会停掉自己启动的子进程。仅用来确认打包与静态资源，没有打开 lab 资源池。测试摘要见 [results.json](results.json)。
