# 88　JVM 内存边界与现场诊断

## 从一次大响应开始算

当 50 个运营商客服同时请求生成，假设每条上游错误响应有 20 MiB，光原始内容就接近 1 GiB。转成字符串、JSON 树再复制给日志会进一步放大。单纯增加堆内存不能阻止异常供应商持续发数据。在解码前按字节设限，让越界的响应马上取消。

## 阅读 BoundedChatBody

```text
HTTP 客户端复用连接 → onSubscribe
  → onNext 统计这一批 ByteBuffer.remaining
  → 超限时 cancel + onError
  → 完整且没超限才交给 Jackson
```

动态普通 Chat 和备用模型限制为 2 MiB。块传输可以没有 Content-Length，所以按真实到达的字节计数。主流式接口另有协议读取上限。并发越大越要结合缓冲区、线程栈、直接内存、数据库连接和向量数组共同估算。ModelControl 的本机并发上限也在限制这些对象的同时存活数量。

## 本机诊断顺序

进入管理端模型与智能体页，刷新观察当前节点堆已用、最大堆、活动线程及累计 GC 时间。对比两次采样之差，有流量时堆锯齿状变化正常。连续回收后基线仍上涨才需要追踪保留对象。ThreadMXBean 统计平台线程，不能把它当作虚拟线程总数。

在 JDK 21 开发环境用 jcmd 先确认目标 PID，所有记录存入项目盘的 .m2。以下命令里的 PID 需要替换为实际编号。

```text
jcmd PID GC.heap_info
jcmd PID JFR.start name=rerag settings=profile duration=60s filename=E:/workspace/java/rerag/.m2/rerag.jfr
jfr summary E:/workspace/java/rerag/.m2/rerag.jfr
```

在 JMC 中对照对象分配、GC 暂停、Socket 等待、锁和虚拟线程固定事件。CPU 忙看热点栈；CPU 低但慢看连接池等待和外呼。用 Arthas 的 dashboard、thread 对照繁忙线程。只有确认有权限、空间和停顿预算时才考虑堆转储，里面可能有用户内容和凭证，不能提交。不要在生产接口暴露诊断命令。

## 自测

BoundedChatBodyTest 使用两批小数据跨越上限，验证订阅被取消，Future 收到错误。再验证刚好等于上限能返回。追问「应该选 G1 还是 ZGC？」先以相同堆、流量和预热时间做对照，结合暂停分布、CPU 和完成率决策。本阶段没有声称实测某款收集器更快。
