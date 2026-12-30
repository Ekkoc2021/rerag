# 运营商试点部署与回退

现有开发机已经配置。Java 的 lab 配置只有在设置 rerag.telecom.url 时注册本模块，启动时读取 configtree 的 lab.telecom.key。日常按[本地启动说明](../local/README.md)运行。所有演示手册都是合成课程数据，受现有用户认证、course 空间、审计与限流保护。管理对照额外要求 OPERATE。不要向编码或调度服务发送真实用户资料。

## 复建

1. 复用已授权的 [CPU 镜像](../../evaluation/field/Dockerfile)、[模型校验表](../../evaluation/field/model.sha256)和 lab 试点。小主机专用目录内准备 model/model.onnx、model/tokenizer.json、model.sha256 及本目录脚本。worker.sh 先比对两个文件摘要。Docker 网络 rerag-demo_data 提供容器间解析。Windows 上脚本须保持 LF。
2. 在受保护目录生成独立的 32 字节随机令牌，写为 64 位小写十六进制，无换行。通过安全通道配置开发机 .m2/local/secrets/lab.telecom.key 和主机 /opt/rerag-local/lab.telecom.key。主机父目录须为 root 私有，专用容器通过只读挂载读单个文件，分别使用 UID 65534 和 10001。禁止把令牌加入版本库或应用日志。
3. 运行 `bash worker.sh`。从固定开发机执行[白名单脚本](../local/lan.sh)，只为该 IP 开通 15445。重新运行 [配置生成](../../scripts/local/config.mjs) 的 configure()。地址变更时用当前版本的 lan.sh。浏览器不直接访问模型。试点用可信局域网明文 HTTP，生产跨网部署应采用服务身份与加密通道。
4. 用 [make_pages.py](../../evaluation/telecom42/make_pages.py) 将手册与已审核背景装配进资源。新建手册时先在空归档目录运行脚本，导出合成页 JSON，用 [chat.py](../../evaluation/field/chat.py) 的 backgrounds 收集响应，逐条审查。文档顺序、对象、数值和条件须一致。前端构建后再 Maven 打包。手册随 JAR 发布，不能在线将客户文档塞进此共享演示索引。
5. 临时验证可将 JAR、app.sh 与 sha256sum 生成的 app.sha256 放在同一个新版本目录，执行 `bash app.sh`。脚本复用现有 demo 的服务和密钥挂载，只替换自己带标签的验证容器，监听小主机回环 18095，会产生试点审计记录。检查健康后执行评测，结束时停止 rerag-telecom-check。不会启动第 39、40 阶段双实例。

## 失败与回退

模型缺失、摘要不匹配、RPC 失败或向量异常时，该功能应拒绝返回不可靠的结果。排查容器内存、端口白名单、令牌版本和 512 token 窗口。不要在日志中输出令牌。回退至上一版 JAR 和对应的 worker 版本，或者去掉 rerag.telecom.url 并重启应用，旧的课程问答仍独立运行。本部署没有跨机灾备或面向公网的容量承诺。
