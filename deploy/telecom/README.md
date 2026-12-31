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

## 第 45 阶段的调度与权限

1. 在编码容器目录另外准备 [rpc.py](rpc.py)、[dispatch.py](dispatch.py)、[dispatch.sh](dispatch.sh) 和改版的 worker.py、worker.sh。RPC 只共享服务器实现。调度单独生成第二个令牌，按照上面的办法设置主机和授权开发机的 lab.dispatch.key，禁止复用编码令牌。两个令牌文件所在父目录都应当只允许维护者访问。不要把带有密钥的目录整体挂入 Docker。
2. 小主机运行 `bash dispatch.sh` 和 `bash worker.sh`。两者分别等到匿名请求返回 401，启动错误应停止发布。Docker 使用只读根目录，调度模拟器单独写入 /opt/rerag-local/dispatch-state/status.db。应用接口仅支持读取。初始造数采用 INSERT OR IGNORE，重启保留既有状态。
3. 从开发机用当前版本的 lan.sh 更新白名单。192.168.1.8 的 15445 和 15446 仅授权该开发机。运行 configure() 重新生成本机 lab 配置，或运行项目启动脚本。本次开发机已完成。两个服务对外地址分别为 rerag.telecom.url 和 rerag.telecom.dispatch，临时应用在 Docker 内部使用容器 DNS。更新后的 app.sh 需要两个密钥挂载。
4. 启动 Java 服务。只允许授权的 primary 教学部署启用调度，首次建表需建表权限。应用在事务内加 PostgreSQL 咨询锁，按主键补齐合成案例，业务查询是参数绑定的只读 SQL。开发库与验证库彼此独立，二者同看一份合成调度台账。演示工单均为固定教学对象，不要向此表导入生产记录。接真实系统前应把建表和造数移到独立迁移流程，应用查询角色仅有读权限。
5. 前台点联查示例，确认业务状态、两个修订号、查询时间和条款来源。管理端核对统计。没有调度凭据时取消 rerag.telecom.dispatch 即可单独关闭联查，查单提示人工核实，手册仍可使用。整套回退须同时移除两个地址，停止两个专用容器并收回对应转发。保留审计记录与台账，不删除共享库或索引。
6. 验证服务只供维护者短时运行，验证完毕执行 `sudo docker stop -t 25 rerag-telecom-check`。本次验证完成后无需在小主机启动问答实例。私有导出数据、密钥和部署日志不得进入 Git。

## 第 46 到 50 阶段的主链路选项

- app.sh 只用于 18095 临时试点。它将本次的 60 个合成版本设为多主题，替换容器原版本清单以固定对照条件。桌面配置会与原课程版本合并。版本登记以外还需原始文档，复建见[数据与执行顺序](../../evaluation/mainline/README.md)。请勿把这一批登记规则套到生产空间。
- 默认采用 COVERAGE。通过 rerag.evidence.mode 切换为 BASE 仅停用候选增强。要关掉专门的条款抽取，可从多主题清单移除本次手册。禁用整个编码服务配置将关闭增强与字段抽取。旧课程文档保留原有版本设定。关闭工作流前先结束在途会话，修改配置后重启并用新的请求号对照。
- PostgreSQL 中 feedback_rank_models 按租户和训练版本去重。feedback_rank_releases 记录每次发布的人、时间和修订号。与旧的助手版本灰度独立。回退到老包前先在反馈页面恢复原排序，核实最新记录的 id 为空且 percent 为 0，保留历史表。手册取证与状态交付不会依赖反馈模型上线。
- 受限环境使用前要审核数据库迁移、模型数据权限和观察指标。当前只在 primary 教学试点实测。配置改动没有替真实生产网络完成容量、限流、数据脱敏、故障域隔离或跨副本监控验收。

## 第 51 阶段的独立验证资料

- 日常启动方式不变。lab 启用运营商服务后，普通与流式问答在 Elasticsearch、无扩展、已登记的多主题手册上支持 RERAG 语义拆解和 ADVANCED 逐项生成。口语问题会增加一次模型请求，启用前应确认该模型允许接收问题及请求人有权查看的手册原句。权限和版本登记要分别核验。
- [验证步骤与归档](../../evaluation/generalization51/README.md)使用额外两批合成手册。默认 `bash app.sh` 只登记原有 60 个版本。`HOLDOUT51=1 bash app.sh` 共 75 个版本，`HOLDOUT51=confirm bash app.sh` 共 81 个版本。这些参数只影响临时容器的版本清单，不负责导入文档。先准备对应的发布记录、构建和 app.sha256。
- 发现误拒上升先看 INTENT_SEMANTIC_INCOMPLETE、INTENT_UNRESOLVED_FIELD 和 CLAIM_REJECTED。模型资源不足要区分 REFLECTION_UNAVAILABLE 和 GENERATION_UNAVAILABLE。若需整体回滚，停止临时实例后用保留的上一版 JAR 和匹配摘要重启，版本清单保持原样，用新会话验证 H18 和 C2。当前登记版本的手册仍保留在原教学库。关闭 HOLDOUT51 仅改变可登记的资料，不能回滚程序。

## 第 52 阶段的审核、数量与时延验证

- [课件和实测步骤](../../evaluation/quality52/README.md)使用两批独立合成资料。按第 51 阶段准备好 81 份手册后，第一批用 `HOLDOUT51=confirm HOLDOUT52=1 bash app.sh` 登记到 93 份，第二批用 `HOLDOUT51=confirm HOLDOUT52=confirm bash app.sh` 登记到 99 份，锁定程序后的最后一批用 `HOLDOUT51=confirm HOLDOUT52=locked bash app.sh` 登记到 111 份。仅供临时验证，默认启动方式不变。登记与发布分开进行，已有对应文档无需重复发布。
- 上线观察应按策略和路径分组。SCOPED_ES_DIRECT 表示明确条款且首批候选已齐，INTENT_SEMANTIC_MEASURE_MISMATCH 表示数字量纲冲突。CLAIM_FORMAT 与 CLAIM_UNAVAILABLE 分别追查响应结构和服务可用性。回滚时保留版本范围不变，恢复原包及摘要，先核查权限、引用、B13 和 T05，再比较同一批请求的耗时。仅缩减版本清单无法恢复旧程序。
