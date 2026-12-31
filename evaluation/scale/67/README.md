# 67　模型预约与结算功能回归

## 本机双 JVM 与真实模型

[实测明细](functional.json)由 `python scripts/scale/budget.py` 生成。共用同一 PostgreSQL 开发库和临时预算池。R201 走普通接口，R038、R126 走 SSE，均显式选择 ADVANCED。3 条都返回 ANSWER_READY 且引用预期文档，未命中缓存。这里只验证返回、引用中的业务事实与计量，不等于人工评审每个生成句子都正确。

营业厅 R038 花了 10,086 ms。所在进程有两次主路准入、一次备用准入，主路一条完整回执、一条缺失回执，备用回执完整。两进程共 7 次模型调用，6 份完整，1 份缺失。没有从耗时直接判断供应商故障原因。脚本的 ok 表示准入与结算路径可观测，缺失数量要单独看，不能据此填报 100% 对账。重跑时上游行为可能不同。

[原始 Maven 测试摘要](test-summary.txt)保留了本机 JDK 21 独立工作副本的执行时间和数量。六个测试类共 35 项通过，包含 [ModelAdmissionTest](../../../rerag-app/rerag-boot/src/test/java/com/rerag/boot/api/ModelAdmissionTest.java) 新增的 9 项。未采集速度基准，不把 JUnit 运行时长当作模型延迟。

| 场景 | 原有约束 | 新增功能测试观察 |
|---|---|---|
| 两个限额器同时争抢 | 每个 JVM 各有 8 个许可 | 连接同一个 H2 数据库、共享并发设为 1 时，仅 1 次获得预约，另一侧收到 busy，释放后可继续 |
| 深度、后台和在线 | 共享进程许可 | 深度和后台各占 1 后，同类新任务被拒，同账户在线仍能申请第 3 个许可 |
| 部分回执 | 既有账本标记缺失 | 300 的窗口先约 295，按 20+30 结算，再约 250 缺输出，最后 1 被拒，缺额记录未补零 |
| 节点退出 | 进程内无法追踪另一节点 | 测试库模拟占位老化 121 秒，新请求能清除遗留占位 |
| 连续 6 次拒绝 | 本地许可不掌握外部进程 | 付费 call 次数为 0，空位释放后主模型成功 1 次，输出上限 100 |
| 主路超时 | 原有一次切备用 | 主备各留 1 条预约，主路实际数为空，备用 30+5 |
| 账本不可用 | 无共享预约 | 隔离 H2 库故意移除表，返回 503 |
| SSE 与语义裁判 | 各自调用 | TPM=1 均在发起 HTTP 前被拒，0 条预约 |
| 半开探测被拒 | 无独立放弃动作 | 仍可重新领取探测许可 |

第一次构建发现流式审核超时判断仍引用提取前的局部变量，改为传递复核标志。初轮行为测试 33 项中 1 项失败。错误断言将 6 次读取 getOptions 也视为调用供应商。改为仅检查实际 call，补入两项回归后全部通过。

复现需要仓库的 Maven 依赖和 JDK 21。在仓库根目录执行：

```shell
mvn -f rerag-app/pom.xml -pl rerag-boot -am -Dtest=ModelAdmissionTest,ModelCircuitTest,PlatformTest,ReconciliationTest,LiveTurnTest,LiveReliabilityTest -Dsurefire.failIfNoSpecifiedTests=false test
```

独立回归使用 H2 PostgreSQL 兼容模式和模拟模型，验证并发条件、异常分支和旧逻辑兼容性。它不包含真实 PostgreSQL 网络切换或线上供应商扣费。实际部署配置见[学习手册](../../../docs/learn/68-模型并发与预算调度.md)。
