# 第 68 阶段　让问答与后台任务独立部署

先看[本机校验结果](../../evaluation/scale/68/README.md)。本节可以在没有集群的电脑上先完成渲染和故障练习。后半段给出真实集群接入步骤。不要直接把清单应用到现有生产命名空间。

## 1. 一次宽带故障带来的三个问题

营业厅同事在查新套餐，装维人员一边看光猫一边等流式诊断，网运同事此时上传了几十份故障报告。如果每台 Java 服务既接收在线请求又解析报告，给客服加副本时，解析任务也可能跟着增加。一次发布还可能让正在回答的连接中断。

这次用同一份 Java 程序、两组不同的启动参数。在线组读取 rerag.role=api，关闭质量评测 Worker。后台组读取 rerag.role=worker，开启评测，专门处理任务。两者通过同一套受控服务和持久化状态协作。中间件地址和账户必须统一配置。按业务需要另配 Kafka，本清单不启用未准备好的 Broker。

```mermaid
flowchart TD
    U[营业厅与装维用户] --> G[已认证网关]
    G --> S[rerag-api Service]
    S --> A1[API Pod A]
    S --> A2[API Pod B]
    A1 --> DB[(共享会话和任务库)]
    A2 --> DB
    W1[Worker Pod A] --> DB
    W2[Worker Pod B] --> DB
    P[Prometheus] --> A1
    P --> A2
    P --> W1
    P --> W2
    F[Grafana] --> P
    K[HPA 控制器] -.独立伸缩.-> S
```

图中的 HPA 实际修改 Deployment 的副本数，Service 根据标签发现就绪实例。Worker 的无头 Service 提供 Pod 地址发现，NetworkPolicy 只允许监控来源接入。API 则允许同命名空间内标记为 rerag-gateway 的网关与监控接入。网关、数据库、检索服务和模型供应商属于外部依赖，清单不会创建这些服务。

## 2. 从一个文件读懂 Kubernetes

先打开 [api.yaml](../../deploy/scale/k8s/api.yaml)，再读 [runtime.yaml](../../deploy/scale/k8s/runtime.yaml)。Kustomize 会把公共运行配置应用到 API 和 Worker。

| 名词 | 解决的问题 | 项目的具体选择 |
|---|---|---|
| Pod | 怎样运行某一个 Java 进程 | 每个 Pod 一份应用，用 Pod 名作为流式租约节点标识 |
| Deployment | 升级时怎样逐步替换旧版本 | 允许多起 1 个，不主动减少可用副本，连续就绪 15 秒后再继续 |
| Service | 换了 Pod 地址，网关如何继续找到应用 | 通过名称 rerag-api 和标签选择就绪实例 |
| PDB | 维护机器时如何避免同时驱逐全部副本 | 每个角色最少保留 1 个可用副本，只约束自愿驱逐 |
| HPA | CPU 忙时怎样调整副本 | 在线组 2 到 8 个，后台组 2 到 4 个，缩容稳定窗口 300 秒 |
| StatefulSet 与 PVC | 重启监控后如何保留历史 | Prometheus 与 Grafana 使用独立持久卷 |
| NetworkPolicy | 哪些来源能连到服务 | 限制入站来源，还需网络插件实际执行 |

Kubernetes 先检查 startupProbe，应用初始化期间不会过早触发生存检查。readinessProbe 调用公开的健康检查，未就绪的实例不接新流量。livenessProbe 只看 TCP 端口，避免数据库短暂掉线时所有进程一起反复重启。代价是仅能检测端口级故障，因此还要持续观察实际请求结果。

退出时先等 8 秒让端点变更传播，再由 Spring Boot 进行优雅停机。每个停机阶段的时间配置为 75 秒，整个 Pod 最长 100 秒。若还有超长连接，不能承诺它一定不中断。结合第 63 阶段检查事件恢复和重复提交。变更 PDB 不会让已经断开的 TCP 自动转移。

## 3. 不接集群也能完成的练习

[verify.py](../../deploy/scale/k8s/verify.py) 调用 kubectl 自带的 Kustomize 渲染，读取结果验证角色、探针、HPA、PDB 和路由。它会在内存里把在线 Service 的标签改为 worker，要求校验失败。真实文件保持原样。

在仓库根目录、带 kubectl 与 promtool 的独立 Python 环境执行。使用的具体版本和校验命令见[验证记录](../../evaluation/scale/68/README.md)。

```shell
kubectl kustomize deploy/scale/k8s
python deploy/scale/k8s/verify.py
```

先找 Deployment 里的 RERAG_LIVE_NODE。它从 metadata.name 取值。应用的 [LiveLeases](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/LiveLeases.java) 限制 32 个字符，修改服务名前缀时把控制器和 Pod 生成的后缀也算进去。然后找到容器的 SERVER_ADDRESS。只监听 127.0.0.1 时，本机请求也许能通，但 Pod IP 和探针会失败。

## 4. 部署前准备

本示例面向已有 Kubernetes 1.34 环境，需要支持 NetworkPolicy 的 CNI、可用的默认 StorageClass、metrics-server、可信镜像仓库和能够访问外部依赖的网络。真实上线要使用经过审核并固定摘要的镜像，检查漏洞、容量和配额。为网关和抓取通道准备受保护的网络或服务网格 mTLS。示例使用集群内 HTTP 和 Bearer，NetworkPolicy 本身不提供传输加密。不要把监控端口公开到互联网。

1. JDK 21 构建可执行 JAR，Docker 构建上下文只传构建产物。示例镜像名适用于能直接访问该镜像的测试节点。多节点改为可信镜像仓库，使用 Kustomize images 覆盖镜像名和摘要。
2. 预备专用 rerag 命名空间。限制 Pod 的创建和改标签权限，防止不可信 Pod 伪装为受信网关或被发现为指标目标。
3. 在仓库外准备 application-lab.yaml。参考[试点配置](../../deploy/lab/application-lab.yaml.example)，替换 Compose 服务名、模型地址和所有未提供的环境占位符。把 PG、Redis、ES、向量服务和解析服务指向集群可达地址。保留 configtree:/run/secrets/。首个副本连库前完成迁移和权限检查。新库可先用单实例完成引导，再启用其他副本。
4. 准备秘密目录，包含配置要求的 lab.pg.password、lab.redis.password、lab.chat.key、lab.embedding.key、lab.es.key、lab.parser.token、lab.users 等文件。不要上传到 Git。未获准向外部备用模型传输数据时，保持 rerag.secondary.failover=false。
5. 创建专用 metrics_reader 身份，绑定 operator 角色，使用独立凭据。该角色含 OPERATE，仍可调用其他运维接口，必须保护好令牌。新库同时更新 iam.tenants、iam.assignments、identity.users 和 lab.users。已初始化的库需由管理员在现有目录新增成员，修改初始名单不会覆盖已有数据。监控令牌文件只放令牌正文，不能加 Bearer 前缀。OIDC 环境另行配置令牌刷新。
6. 下面是隔离集群的操作示例，先核对 kubectl 当前上下文。Secret 文件路径按部署环境替换。已有同名资源应通过部署系统更新和轮换。

```shell
docker build -f deploy/scale/k8s/Dockerfile -t rerag/boot:stage68 rerag-app/rerag-boot/target
kubectl config current-context
kubectl apply -f deploy/scale/k8s/namespace.yaml
kubectl -n rerag create secret generic rerag-settings --from-file=application-lab.yaml=/private/application-lab.yaml
kubectl -n rerag create secret generic rerag-secrets --from-file=/private/configtree/
kubectl -n rerag create secret generic rerag-monitor --from-file=token=/private/monitor-token
kubectl -n rerag create secret generic rerag-grafana --from-file=admin-password=/private/dashboard-password
kubectl apply --dry-run=server -k deploy/scale/k8s
kubectl apply -k deploy/scale/k8s
kubectl -n rerag rollout status deployment/rerag-api
kubectl -n rerag rollout status deployment/rerag-worker
kubectl -n rerag get pods,svc,hpa,pdb,pvc
```

演练时可用 kubectl -n rerag port-forward svc/rerag-grafana 3000:3000 在本机访问。生产环境接入统一身份和 TLS 网关。配置变更前先查看 kubectl diff -k deploy/scale/k8s。调整 Secret 后确认进程是否需要滚动重启。展开中发现健康探针持续失败时，先暂停发布、查事件和日志。若新版本不兼容，在确认数据库迁移兼容后使用 rollout undo 回退对应 Deployment，并同步回退配置版本。两组分别检查，避免出现一边新一边旧长期运行。

## 5. 学会读一张监控图

打开 [TrafficMetrics.java](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/TrafficMetrics.java)。它在应用外层接收请求时加一，完成或异步结束时只减一次。json 和 sse 分开计数。业务答对率、引用率、首段可信正文耗时需要从专门的问答记录取得。HTTP 成功只表示传输层结果。

[Prometheus 配置](../../deploy/scale/k8s/prometheus.yml) 直接发现 Pod，15 秒抓取一次，避免同一 Service 随机把抓取打到不同副本。它只在本命名空间读取 Pod。为了避免认证信息被转发，禁止跟随重定向。Grafana 有六个面板，覆盖抓取状态、同时在途、速率、传输完成 P95、模型拒绝和结算。P95 使用直方图桶先跨实例合并再求分位，不能直接平均各节点的 P95。最高有限桶为 30 秒，事件过长时要回查原始记录。

两条[告警规则](../../deploy/scale/k8s/alerts.yaml)专门保留了容易误读的情形。

- API 全部无法抓取，或服务发现返回空列表持续 2 分钟，查看认证、网络和实例状态。这个指标无法单独证明问答业务中断。
- 每条通道最近 5 分钟错误、限流与拒绝的合计增量超过 10，并持续 5 分钟，提醒值班人员查看容量或身份异常。部署后按日常流量调整阈值。告警规则只在 Grafana 内评估，未配置外发联系人。

## 6. 面试中能讲到什么程度

**为什么先做 CPU HPA？** CPU 是常见的资源指标，能配合 metrics-server 检验基本伸缩。模型服务排队时，Java 可能只是在等待网络，CPU 不高。后续要用真实负载判断是否需要接入活跃请求与队列长度自定义指标。

**能否保证跨机器高可用？** 这组清单尽量把副本分散到不同节点，但允许资源紧张时同机调度。真实容灾要结合故障域、数据库、检索、模型与监控服务逐项演练。当前两种监控服务各只有一个副本，需单独考虑监控自身的故障。

**怎么证明配置真的受检验？** 可以展示渲染输出、故意接错路由的负例、模拟指标的执行结果，再给出尚未执行的真实集群检查清单。不能用渲染通过替代实际 Pod 就绪、弹性扩缩容、滚动升级或故障切换证据。
