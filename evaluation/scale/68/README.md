# 68　问答与后台分组部署的本机验证

[检查输出](checks.txt) · [校验程序](../../../deploy/scale/k8s/verify.py) · [学习与部署手册](../../../docs/learn/69-Kubernetes与可观测性.md)

## 检查条件

Windows 本机使用 Python 3.13.7、kubectl 1.34.3 内置 Kustomize 5.7.1、promtool 3.5.0。独立环境安装 PyYAML 6.0.3、kubernetes-validate 1.34.1 和 jsonschema 4.25.1。工具安装在忽略目录，未把镜像或凭据纳入测试文件。

```shell
python -m pip install PyYAML==6.0.3 kubernetes-validate==1.34.1 jsonschema==4.25.1
kubectl version --client
promtool --version
python deploy/scale/k8s/verify.py
```

二进制不在 PATH 时，用 --kubectl 和 --promtool 参数分别指定路径。校验程序只调用本机工具，不需要 kubeconfig、集群写权限或业务密钥。

## 改动与实测

以前用 Compose 固定配置多个容器，未提供分角色的 Kubernetes 编排。本次用同一 JAR 设置两种角色，分别限制可访问来源、扩容上限和最少可用副本。使用经过渲染的结果检查实际生效配置。

| 验证项 | 结果 |
|---|---|
| Kustomize 生成独立资源 | 25 项，名称空间、组合标签与角色一致 |
| Kubernetes 1.34 严格离线结构校验 | 25/25 通过 |
| 故意将 API Service 路由到 Worker | 被 selector mismatch 拦截 |
| Prometheus 认证抓取 | 配置语法通过，身份头、令牌文件、禁止重定向与本命名空间发现检查通过 |
| Grafana 数据源与查询 | 6 个面板、2 个告警引用正确，PromQL 均可解析 |
| 合成时间序列 | 3/3 符合预期，API 可抓取数 1 再降为 0，五分钟 SSE 限流增量 15，成功请求未混入 |

首轮执行时 promtool 的 promql format 提示需要 --experimental。补齐此参数后继续检查所有表达式。直接下载远程 OpenAPI 定义时连接重置，改为使用安装包自带的 Kubernetes 严格版离线定义，默认检查全部资源。

## 结论边界

另外执行 [本机实时采集](live.json)。JDK 21 的 API 与 Worker 分进程运行，小主机提供开发中间件。通过 `python scripts/scale/monitor.py` 启动仅监听回环的 Prometheus 3.5.0 实际抓取，up 为 2，已服务的问答为 2。未登录、learner、curator 三种身份分别为 401、403、200。运维接口看到两个活跃节点和普通、流式各一次。实验用临时静态目标和本地管理身份，集群部署请使用最小权限的监控身份。测试结束时，Worker 日志有一次已指定 OpenMetrics 格式后全局异常处理器尝试写 JSON 的告警，在下一阶段跟踪。

上述样本是固定的输入序列。它们只检查查询行为和结构，没有模拟高并发。没有在本机或小主机启动 Kubernetes 控制面，也未验证真实容器调度、存储卷绑定、网络插件策略执行、集群升级、HPA 扩缩容、Grafana 实际展示或告警通知。部署时还要按学习手册检查网关、外部依赖、服务账号、镜像仓库与服务端准入策略。
