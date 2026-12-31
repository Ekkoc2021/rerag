# 集群与容量面板验证

打开管理后台的「运行监控」，使用具有 OPERATE 权限的运维身份。新面板复用 `GET /api/v1/platform/status`，不增加匿名接口。服务端在[现有权限路由](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/iam/AccessRoutes.java)完成鉴权，在 [CapacitySnapshot](../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/CapacitySnapshot.java) 聚合指标，在 [CapacityPanel.vue](../../../rerag-admin/src/components/CapacityPanel.vue) 显示。旧服务没有 capacity 字段时仍显示原有监控。

## 怎样读

- 心跳登记表来自当前部署的共享 PostgreSQL，每个实例应有唯一节点名。数据库时钟距上次上报超过 30 秒就标记过期。统计覆盖整个登记表，详情只列最近上报的 32 个。心跳仅说明进程报告过，无法保证模型或检索可用。读表失败会显示“心跳暂不可读”，不能当成所有节点宕机。
- **除心跳外，此面板的计数只来自标注的 JVM。** 请求通过负载均衡落到另一个实例时，先确认节点名再对比。普通和流式分别汇总传输结果，HTTP 429 单独列出。在途是采样瞬间的请求数。平均耗时取各计时器的总耗时除以总次数，包含被拒请求。没有样本时显示横线。需要全实例吞吐时，在监控系统内对各实例计数速率求和。
- 模型执行中显示当前进程持有的执行许可，配额拒绝包括本地并发许可和共享预算。缓存事件分别显示本地命中、共享命中、合并等待、等待超时。同一请求可能先等待再命中，不能用这几项相加作为问答总量。
- 点击“三类业务排障与历史验证范围”可切换三个排障提示。场景选择仅改变提示，当前指标没有按问题内容打场景标签。第 39、40 阶段仅作历史参照，原始记录见[突发压测](../../lab/reports/s39/README.md)和[一小时验证](../../lab/reports/s40/README.md)。

## 自测和预期

根目录使用 JDK 21 运行 `mvn -f rerag-app/pom.xml "-Dtest=CapacitySnapshotTest,OperationsStatusTest" -Dsurefire.failIfNoSpecifiedTests=false test`。切到 rerag-admin 后运行以下命令。

```sh
node --experimental-strip-types --test tests/*.test.mjs
npm run build
node tests/capacity-ui.mjs
```

[结果摘要](checks.txt)记录后端单测 3 项通过、管理端单测 38 项通过、类型检查和 Vite 生产构建通过。Chrome 无头浏览器对 1280 与 390 像素两种视口各运行一次，确认过期心跳、三场景切换、刷新和缺失心跳状态，页面无横向溢出。

浏览器在本机单独挂载真实 Vue 面板，使用标有 fixture 的固定输入模拟一个心跳正常、一个过期和随后读表失败的情况，不发登录请求。这组检查只证明渲染和交互逻辑，真实节点读数应以同阶段的后端验证为准。
