# 小主机 Docker 联调手册

> 第十八阶段沿用 lab-v25，不需要升级数据库。复现教学测量见[实验说明](../../evaluation/lab/TEACHING.md)。历史恢复和故障演练涉及写操作，纯学习先使用已归档的样本。

## 会议服务与设备运维试点

当前小主机使用 `lab-v35`，主副本均启用 `rerag.meeting.dimension=region` 和 `rerag.meeting.value=meeting20`。转发后进入[会议工作台](http://127.0.0.1:18080/admin/index.html#meeting)。示例日期为 2033 年 3 月，使用已有的授权测试账号。该入口写入独立的 PostgreSQL 试点工单表，不向外部服务派单。初始化与重跑见[实验手册](../../evaluation/meeting/README.md)，用已有环境学习时不需要重新导入。演练完成后知识代次 353，图修订 65，向量回执 2150 条。主副本的后续写入会推进代次。

第 26 阶段的 [设备关系核实与引文验收](../../docs/learn/35-为什么请求没发出去和引用不齐.md) 不改表，不重建图。`rerag.meeting.exact-lookup` 默认开启，`rerag.meeting.fact-dimension` 默认 `topic`，只允许这个额外维度标识同一业务范围里的不同事实。新租户先核实维度含义。要关闭设备关系优化，把第一项设为 `false`，递增 `rerag.answer-cache.pipeline-version`，再用 [promote.sh](promote.sh) 发布至各实例。该开关不关闭报价抽取或提示变更。做整版回退时，校验同一份发布前备份中的 JAR 和配置，按原发布流程成对恢复并验证两个问答端口。

## 阶段 17 的运行与验证

第十九阶段归档版本为 `lab-v28`。第十九阶段的解析器镜像、质量版本和部署顺序见[图谱与 OCR 验收](../../evaluation/lab/GRAPH.md)。部署前核对各实例的版本和表格原文行锚点，保持 blue 租户隔离。会议室样例需要导入三篇资料并刷新向量索引。新增的多主题文档版本、裁判复核、回退说明和 30 分钟压测命令见[验收记录](../../evaluation/lab/GENERALIZATION.md)。已有试点数据无需重复导入。运行压测会产生模型费用，务必保留原始 JSONL。

## 阶段 16 的运行与验证

当时版本为 `lab-v22`。管理员在「质量评测」里进入「持续巡检」，在「运行监控」查看滚动窗口和告警。定时重跑使用真实模型，验收结束时已关闭，在线采样持续运行。部署、复现和回退步骤见[第十六阶段验收](../../evaluation/lab/STABILITY.md)。

示例配置复用试点 DashScope 凭据来调用 qwen-plus。部署到其他环境前确认数据授权与费用范围。关闭跨服务切换可设 `rerag.secondary.failover=false`，同时清空 `rerag.secondary.api-key` 可停用语义裁判。密钥须经私有配置注入，两个主副本需保持一致。请先停用依赖该功能的计划并检查已有门禁。

## 阶段 7–14 的安装基础

本节优先于下文的历史部署步骤。现在运行 `rerag-demo` 和 `rerag-edge` 两套 Compose。专用 Redis 和内嵌 etcd 的 Milvus 已在 demo 网络运行。下文 `rerag-milvus` 是早期分时试验，勿与本套重复启动。其他项目容器保持原样。

### 打开问答工作台和组织目录

Windows 开发机直接使用 [start-rerag.cmd](../../start-rerag.cmd)，它会自建下面的 18080 转发，并提供仅限本机的 [18180 问答入口](http://127.0.0.1:18180/)。此时不用再开第二条同端口转发。操作流程和角色说明见[前端实操](../../docs/learn/20-启动和使用问答工作台.md)。

### 手工转发与管理入口

在开发机开一个独立终端，确认已核对主机指纹，使用自己的 SSH 身份。

```powershell
ssh -N -o ExitOnForwardFailure=yes -L 127.0.0.1:18080:127.0.0.1:18080 -L 127.0.0.1:18443:127.0.0.1:18443 ekko@192.168.1.8
```

- [运行控制台](http://127.0.0.1:18080/console.html)和[知识问答与审核](http://127.0.0.1:18080/lab.html)通过 SSH 直连主实例。默认用 curator，平台状态要求 OPERATE，入库任务要求 PUBLISH 和对应的发布空间。需要使用该部署的用户令牌，切勿粘贴模型密钥。
- [主租户 HTTPS](https://127.0.0.1:18443/console.html)通过网关在 app 和 replica 间分配请求。[blue 租户](https://127.0.0.1:18443/blue/console.html)使用独立的账号、库和索引。blue 初始无教材。自签证书仅用于试点，先从已验证的主机获取公开证书、核验指纹并建立信任。私钥留在主机。正式环节需要组织证书。
- 公共端口只绑定主机回环地址。关闭前面的 SSH 窗口就会断开本地访问，Docker 服务继续运行。

### 第 15 阶段的召回与生成优化

本次试点使用 [application-lab.yaml.example](application-lab.yaml.example) 中的课程目录和 DeepSeek 对话配置。目录用于选择章节，不提供题目答案。示例中的 `spring.ai.openai.chat.extra-body.thinking.type` 设为 `disabled`，仅用于支持该字段的试点网关。与其他网关联调时先移除此段，再指定新的 `rerag.answer-cache.pipeline-version`。修改问答代码、目录或模型配置要同时更新该版本，主副本应完全一致。等当前评测任务结束后再切换，避免中途变更。

用原题集原助手重新评测，在管理页导出单版 JSON。请在受控目录存放原始导出。用 `python scripts/compare_quality.py evaluation/lab/reports/s14-quality.json evaluation/lab/reports/s15-quality.json` 复核仓库内脱敏成绩，或用新导出替换第二个路径。该工具专用于 [60 道开发题](../../evaluation/lab/cases.jsonl)，检测到发布阻断项或历史退步数超限会返回 1。历史对比结果不会自动写入在线门禁。详见[验收记录](../../evaluation/lab/OPTIMIZATION.md)和[操作教程](../../docs/learn/25-从七道错题优化召回与生成.md)。

### 第 14 阶段的质量评测

[质量评测](http://127.0.0.1:18080/admin/index.html#quality)要求租户管理员同时具备 READ 及相应知识空间。使用原有应用、PostgreSQL、Redis 和检索服务。每个应用进程最多同时处理一项评测调用。两个副本应使用相同的代理配置、模型名单、处理流程版本和知识库，blue 继续使用独立的存储。

- 发布前先备份两个数据库并验收恢复，按第 12 阶段的顺序先构建 Vue，再执行 Maven clean package。应用启动会在各自数据库建立 quality_dataset、quality_run、quality_result、quality_review 和 quality_gate 五张表以及队列索引。历史数据可能包含业务问题和已核验的回答，备份访问应受控。
- 默认不对存量智能体强制设置门禁。先做题集和基线验收，再在「发布门禁」中选择要保护的智能体。启用后切换和回退也要检查最近一次匹配报告。已在线版本保持不变。需要紧急停止服务时可以直接下线该助手。
- 检索资料变化会更新知识代次。调整模型语义、网关路由或判断规则时，显式更新 `rerag.answer-cache.pipeline-version` 并保证副本一致。旧报告保留但不再放行。滚动升级前尽量等评测结束。丢失工作进程后，单项租约 6 分钟到期才可接管，可能产生重复调用费用。
- 回退到不支持本阶段的应用版本前，暂停配置发布并记录现有门禁。老版本无法识别它们。应用回退无需删除评测表。
- 只读检查用 `./deploy/lab/check-admin-ui.ps1 -Suite read`。付费专项和前置数据见[验收手册](../../evaluation/lab/QUALITY.md)。使用方法见[第 24 篇](../../docs/learn/24-从评测题集到发布门禁.md)。

### 第 13 阶段的模型与智能体

仍用同一份 JAR 和现有 PostgreSQL。先备份 primary 和 blue，再按第 12 阶段的构建及发布顺序操作。首次启动在各自的数据库中建立 `agent_catalog` 和 `agent_event`。新部署初始没有发布版本，手工问答继续工作。

主模型取自 `spring.ai.openai.chat.options.model`。同一网关和服务端凭据下的额外模型可由运维用 `rerag.agents.additional-models` 指定，英文逗号分隔。若服务返回规范名，先核对真实回执，再更新 [配置示例](application-lab.yaml.example) 的 `rerag.agents.reported-models`。非本试点部署应移除不适用的别名。各副本使用一致配置。更换供应商、路由或模型语义时同步调整 `rerag.answer-cache.pipeline-version`，重新测试连接并用真实问题验收。

[学习指南](../../docs/learn/23-模型提示词与智能体的发布和回退.md)包含界面操作、接口和回退。运行 [浏览器套件](check-admin-ui.ps1) 的 `-Suite agents` 会创建五条不可覆盖的版本、调用付费模型、短暂发布并下线测试助手。不会清除历史。仅在独立试点执行。[副本检查](check-agents.py) 需要已发布的课程助手和现有测试账号，具体前提见[验收报告](../../evaluation/lab/AGENTS-PLATFORM.md)。

### 第 12 阶段的管理平台

直接打开[统一管理平台](http://127.0.0.1:18080/admin/index.html)。经过网关访问时使用 [primary 入口](https://127.0.0.1:18443/admin/index.html) 或 [blue 入口](https://127.0.0.1:18443/blue/admin/index.html)，需要转发 18443 并信任已验证的证书。浏览器从入口地址推导 API 前缀，无需改主机 IP 或填接口地址。

在开发机按 [rerag-admin 构建说明](../../rerag-admin/README.md) 先生成 dist，再执行 Maven clean package，最后验证 JAR。部署仍用原有的 [promote.sh](promote.sh)。Spring Boot 同时提供前端资源和服务，不需要另外部署 Node 进程。已部署 JAR 的用户只需启动原工作台或转发 SSH。

首次启动会给 lab_feedback 补齐处理人、处理时间、处理说明三个可空列。变更前备份两个租户的数据库。发布后运行 [工作台检查](../../scripts/check-ui.mjs) 和 [浏览器检查](check-admin-ui.ps1)。每次修改文档或执行 check-edge.py 后，最终在运行监控中确认向量版本。具体顺序和验收范围见[联调记录](../../evaluation/lab/ADMIN.md)。

### 第 11 阶段的身份目录

- [组织与权限](http://127.0.0.1:18080/iam.html)使用当前部署的用户令牌。Windows 单用户代理只跳转到此地址。试点管理员由 `rerag.iam.administrators` 指定为已有账号 `curator`，其他账号不能通过分配业务角色变成目录管理员。首次接入和撤权操作见[第 21 篇](../../docs/learn/21-用户组织角色与多租户隔离.md)。
- 部署时同步更新 JAR 和 [application-lab.yaml.example](application-lab.yaml.example)。在 `lab` 环境首次启动时从 `rerag.iam.tenants` 选择当前部署的成员和空间，从 `rerag.identity.users` 与 `rerag.iam.assignments` 构造初始目录。数据库账号需有建表权限。之后仅通过目录 API 修改成员、角色和部门。各副本应使用相同的部署名、管理员配置和空间白名单。现有目录引用的空间须在移除配置前先解除绑定。
- 每个租户独占数据库。首次写入的租户标识与进程配置不匹配时启动失败。数据库迁移要保留 `iam_policy`、`iam_event`、`iam_token`。恢复较旧备份后应在重新开放入口前核对撤权记录、失效令牌并重启该租户全部副本。旧程序无法执行新目录规则，不能将回滚视作权限兼容。
- 将 [check-iam.py](check-iam.py) 与其他验收脚本放入小主机受限目录，在两个租户和主副本均健康后运行 `sudo -n python3 /opt/rerag-demo/check-iam.py`。该脚本会修改目录、调用真实模型并留下审计、已驳回的试验稿和停用的测试账号。仅在试点执行，详见[验收报告](../../evaluation/lab/IAM.md)。

### 首次安装或迁移

下方命令在小主机的管理会话执行。先按后文准备 PG、ES、模型、解析器和角色文件，以及解析器镜像和编译好的 Boot JAR。`/etc/rerag/demo` 和 `/opt/rerag-demo` 的父目录仅限授权管理员。把本目录下的 YAML、脚本、网关配置与镜像清单一同交付。将 `application-lab.yaml.example` 复制为主机上的 `application-lab.yaml`，JAR 命名为 `app.jar`。首次准备镜像时采用与可信镜像仓库相符的摘要。

```bash
cd /opt/rerag-demo
sh prepare-cache.sh
docker compose --env-file images.env -f compose.demo.yaml config -q
docker compose --env-file images.env -f compose.demo.yaml up -d --wait --wait-timeout 240
python3 bootstrap-edge.py
docker compose --env-file images.env -f compose.edge.yaml up -d --wait --wait-timeout 240
curl --fail --cacert /etc/rerag/demo/edge.crt https://127.0.0.1:18443/actuator/health
```

[镜像清单](images.env)固定 6 个上游镜像。已有主机的 .env 可保留其他键，按清单设置对应镜像变量，使后续不带 --env-file 的发布命令得到相同镜像。自构建的 rerag-parser:lab 仍需单独管理构建物。初始化 blue 会创建独立凭据与测试证书，不要把生成文件复制到仓库。

已有 v13 及更早版本的主索引在暂停写入、核对备份后运行 `python3 index-headings.py`。脚本只处理本演示索引，给原有 keyword 加文本子字段和补索引，超过 5,000 条会停止。全新索引由 Java 自动创建映射。任何一轮知识发布完成后进入控制台同步 Milvus。当前集合不是自动增量更新。需要比较时选择 MILVUS 后端，平时使用 ES。

### 分批发布和回退

```bash
cd /opt/rerag-demo
bash promote.sh release-unique-label "$APP_SHA256" "$CONFIG_SHA256"
```

先上传 `app.next` 和 `application.next`，两个 SHA256 值应来自构建机可信产物。每次使用唯一标签。脚本验证校验值、两个 Compose 配置、互斥锁和旧版快照，更新主服务后问一次营业厅价格，接着更新副本和 blue，再验副本、重新加载网关并检查 HTTPS。回退机制覆盖 JAR 和配置，数据库与镜像单独管理。v16 发布前的 v15 副本保存在 `releases/before-workspace-v16`。v15 的上一版保存在 `releases/before-console-v15`，即 v14，已完成摘要复核。再前一份已核验副本 `releases/before-console-v14` 是 v13。勿选择故障版本 v11。手工回退时把经复核的旧文件复制为两个 next 文件，用新的发布标签和旧文件摘要运行相同命令。回退后仍要重跑问答和租户检查。

[学习文档](../../docs/learn/README.md) · [本次实际数据](../../evaluation/lab/PLATFORM.md) · [发布脚本](promote.sh) · [隔离恢复脚本](verify-backup.sh)

## 阶段 1–6 记录与基础环境准备

已安装独立的 rerag-demo 演示栈。测试栈与早期独立 Milvus 实验栈按需启动。应用包、运行时配置和编排放在主机 /opt/rerag-demo，独立密钥在 /etc/rerag/demo。两个目录都只允许主机管理员访问。项目原有 MySQL、Redis、MinIO 均未接管。使用前请看[实验报告](../../evaluation/lab/RESULTS.md)。

## 0. 先体验一次

在开发机打开 SSH 转发。下例使用本机 SSH 别名 rerag-lab，也可把它换成已核实的登录目标。首次连接应与主机管理员核对指纹。只运行一个占用本地 18080 的转发。

```powershell
ssh -N -o ExitOnForwardFailure=yes -L 127.0.0.1:18080:127.0.0.1:18080 rerag-lab
```

访问 [知识运营页](http://127.0.0.1:18080/lab.html)。[健康检查](http://127.0.0.1:18080/actuator/health)不要求登录。其他 API 需要 X-User-Id 和对应的 Bearer 令牌。对普通试用者仅发放一个专属账号，不能分发整个凭据文件。当前为实验身份，不对公网上线。

只有负责联调的主机管理员才需要在仓库根目录另开一个临时 PowerShell 窗口。以下命令把测试账号放在当前终端的进程环境，不输出令牌。请勿启用命令调试或环境转储。用完关闭这个终端。

```powershell
. ./deploy/lab/load-test-identities.ps1 -LabHost rerag-lab
python -X utf8 -B scripts/lab.py status
python -X utf8 -B scripts/lab.py query B01 N01 N02 C03
```

在运营页体验课程问答时填 learner。管理员可通过可信的密码管理工具或 SSH 管理终端取 /etc/rerag/demo/lab.users 中该账号对应的值。示例问题是“第一阶段 Java 示例将评估报告写入哪个目录？”。查营业厅资料时换成 shop，问题写“北区营业厅办青芽，每月含税多少钱？”，维度填 `{"region":"north","channel":"shop"}`。不同身份的使用范围见[第 14 篇](../../docs/learn/14-发布撤回与恢复演练.md)。

管理命令在主机执行。没有特别说明时不要启动 IT 栈或 Milvus 栈。

```bash
sudo docker compose -f /opt/rerag-demo/compose.demo.yaml ps
sudo docker compose -f /opt/rerag-demo/compose.demo.yaml up -d --wait --wait-timeout 240
curl -fsS http://127.0.0.1:18080/actuator/health
```

## 1. 机器与边界

2026-12-26 通过 SSH 只读核对。Ubuntu 22.04.5 x86_64，4 核，7.6 GiB 内存，检查时约 5.7 GiB 可用，根分区余 71 GiB，支持 SSE4.2。Docker Engine 29.3.0、Compose 5.1.0。普通账户需用 sudo 执行 Docker 引擎操作。主机继续运行原有 MySQL、Redis、MinIO。已有停止的 ES、Milvus、etcd 等容器，保持停机状态和数据不变。

| 用途 | Compose 项目 | 资源起点 | 访问边界 |
|---|---|---|---|
| Java 真实适配器测试 | `rerag-it`，本目录已提供 | PG 16 限 512 MiB、ES 8.19.14 限 2 GiB | 仅宿主回环 15432、19200，用 SSH 转发 |
| 小规模演示 | `rerag-demo`，阶段 1 新建 | PG 512 MiB、ES 2 GiB、解析器 512 MiB、Java 约 1 GiB | PG、解析器仅内部网络。ES 实验端口 19201 和应用端口 18080 仅回环，走 SSH |
| Milvus 对照 | `rerag-milvus`，阶段 5 按容量启动 | 先停本项目 ES 和演示栈，保留原卷 | 独立对象存储和元数据卷，限制在实验网络 |

三个项目错峰运行。内存上限为试运行预算，启动前复查 `free -h`、`df -h` 和 `sudo docker stats --no-stream`。演示预留至少 1.5 GiB 可用内存。余量不足时，Java 测试进程留在开发机，禁止通过停掉其他项目补资源。小主机不跑大模型、Kibana 和全套监控。Milvus Standalone 官方硬件表列出 8G 内存，现有共享机器无法给它完整预留，先做容量评估，可以保留待扩容项。[Milvus 资源要求](https://milvus.io/docs/prerequisite-docker.md)

主机 `vm.max_map_count` 实测 65530。测试 ES 关闭 mmap，保留宿主设置。该配置不能代表生产性能。总体设计选 ES 9.x，小主机有 8.19.14 的镜像，首轮只验证 8.19 兼容性，随后用同一组契约测试对照候选 9.x。验证镜像来源、摘要和兼容性后再固定版本，已有镜像的仓库名与模板默认值不同。可用 `RERAG_IT_ES_IMAGE`、`RERAG_IT_PG_IMAGE` 指定核验过的镜像。生产使用默认 mmap 时按最终版本核对宿主要求。[Elastic 8.19 容器要求](https://www.elastic.co/guide/en/elasticsearch/reference/8.19/docker.html) 与 [mmap 配置说明](https://www.elastic.co/docs/api/elasticsearch/v8/operation/operation-indices-get-settings)

## 2. 先跑隔离的集成测试

**绝不能让 `RERAG_PG_URL` 指向演示库或业务库。** [会话测试](../../rerag-app/rerag-service/src/test/java/com/rerag/service/persistence/JdbcConversationStorePostgresTest.java) 等会执行无条件删表内数据的语句。IT 只使用独立容器、卷和账号。ES 测试会建删 `rerag-evidence-it-*` 临时索引。两套凭据不交给演示服务。

1. 将 `compose.it.yaml` 放到小主机独立项目目录。检查回环端口、项目名、卷名无冲突。只给 IT 项目准备两个随机且不同的密码文件 `pg_it_password`、`es_it_password`，放在仓库外的 `/etc/rerag/it`，也可由 `RERAG_IT_SECRETS_DIR` 指定。父目录权限 0700。主机上的 es_it_password 必须归容器用户 1000 所有，权限 0400。PG 密码文件由容器预设账号读取。首次初始化后密码轮换需同步数据库账号。不要复用 SSH 密码。
2. 在小主机该目录先校验再启动。测试栈的 ES 仅用于单节点、回环和隔离网络，HTTP 路径启用鉴权、未启用 TLS。禁止把映射改成全网卡。本演示 ES 使用回环和容器网络中的 HTTP，应用使用限制在 rerag-demo-evidence-* 的专属 API Key。生产需配置证书、信任链和最小权限账号。密钥按服务挂载，参考 [Docker Compose secrets](https://docs.docker.com/compose/how-tos/use-secrets/)。

```bash
sudo docker compose -f compose.it.yaml config --quiet
sudo docker compose -f compose.it.yaml up -d --wait --wait-timeout 240
sudo docker compose -f compose.it.yaml ps
```

3. 仅在开发机打开测试端口转发。下例使用本机 SSH 配置中的别名 `rerag-lab`。用户名、主机地址和登录凭据保留在个人配置里。

```bash
ssh -N -o ExitOnForwardFailure=yes -L 127.0.0.1:15432:127.0.0.1:15432 -L 127.0.0.1:19200:127.0.0.1:19200 rerag-lab
```

4. 仅在专用测试进程注入下表变量。启动前确认已连到 `rerag_it`，当前用户也是 `rerag_it`，ES 集群名为 `rerag-it`。未认证请求返回 401 只说明服务已响应，必须再进行认证查询、建索引、写读和撤回验证。

| 测试变量 | 来源 |
|---|---|
| `RERAG_PG_URL` | `jdbc:postgresql://127.0.0.1:15432/rerag_it` |
| `RERAG_PG_USER`、`RERAG_PG_PASSWORD` | `rerag_it` 和 IT 临时口令 |
| `RERAG_ES_URL` | `http://127.0.0.1:19200` |
| `RERAG_ES_API_KEY` 或 `RERAG_ES_USERNAME` + `RERAG_ES_PASSWORD` | 仅测试集群的授权。两种方式选一种，避免混入其他环境变量 |

5. 回到仓库根目录，用 JDK 21 运行下列命令。检查每个目标测试的 Surefire XML，不能只看构建成功。阶段 0 中跳过 49 个 PG、24 个 ES。全部执行后还要加真向量混合检索测试，现有 ES 契约不覆盖真实模型链路。

```bash
mvn -f rerag-app/pom.xml -gs rerag-app/.mvn/settings-aliyun.xml -s rerag-app/.mvn/settings-aliyun.xml "-Dmaven.repo.local=$PWD/.m2/repository" test
```

6. 测后关闭转发、移除专用进程的变量，并在小主机执行 `sudo docker compose -f compose.it.yaml stop`。保留命名卷与失败报告，避免清理共享 Docker 资源。演示栈使用自己的数据库和索引，不能直接把这两个容器改名后沿用。

## 3. 模型与演示配置

默认开发配置保持原来的单供应商行为。小主机使用[独立配置](application-lab.yaml.example)挂载到 /config/application-lab.yaml，通过 configtree 读取只读文件。演示服务、解析器、ES 和 PG 编排见 [compose.demo.yaml](compose.demo.yaml)。模型接口已经实测，对话使用 DeepSeek，向量与重排调用百炼，重排采用独立请求格式。

| 角色 | 试点参数 | 外部文件 |
|---|---|---|
| 对话、规划、评估 | deepseek-v4-flash | lab.chat.key |
| 向量 | qwen3.7-text-embedding，1,024 维，每批不超过 10 条 | lab.embedding.key |
| 重排 | qwen3.7-text-rerank，候选上限 30，12 秒超时 | 复用同一百炼账号的 lab.embedding.key |
| 数据和解析 | PG、ES 专属索引、内部解析器 | lab.pg.password、lab.es.key、lab.parser.token |
| 试点访问 | 每个用户独立随机值，每行 user=value | lab.users |

主机上 ES 初始化口令为单独的 es_admin 文件，只交给 ES。不得将这个管理口令放进应用配置。ES 文件属主 1000，权限 0400。应用与解析器的 UID 为 10001，读取各自挂入的文件。密钥轮换后要重建相关容器以重新挂载和加载，先检查下游权限再移除旧密钥。日志和仓库均不得输出凭据。更换供应商时先换成对应的独立凭据，禁止沿用其他域名的密钥。

每次运行真实评测都会产生外部模型调用。课程上传时剔除导出元数据和飞书地址。数据片段、查询和必要的上下文会发送给指定的模型服务，不能把含有个人资料或无权外发的文件直接混入。

## 4. 升级及回退

1. 在项目根目录按第二节的 Maven 配置执行 package。先运行离线测试和专用库契约测试。用 JDK 21 构建的 Spring Boot 包位于 rerag-app/rerag-boot/target。将新包以 app.next 上传到私有部署目录，对比本地与远程文件哈希，保留现有 app.jar 和配置副本。切换文件后用 compose up --force-recreate 重建应用容器，不能只重启旧进程。
2. 重建 parser 时用 uv export --project rerag-parser --frozen --no-dev --no-emit-project 从锁文件导出带哈希的 requirements.txt。将其与 rerag-parser/app 和 [Parser.Dockerfile](Parser.Dockerfile) 放入独立构建目录。执行 docker build -t rerag-parser:lab -f Parser.Dockerfile .。使用本机可信仓库时通过 BASE 指定已核验的镜像。Java 和中间件镜像在主机 .env 里按摘要固定。
3. 运行健康检查、目录核对、带引用问答和 scripts/verify_lab.py。失败时保留现场，停止新发布，恢复上一份应用和配置，必要时恢复旧索引。禁止在共享主机上执行全局清理。
4. 在主机私有部署目录以管理员运行 [verify-backup.sh](verify-backup.sh)。它在 /var/backups/rerag 下新建快照，实际还原到临时 PG 库和 ES 索引再核对。当前是小样本脚本，知识写入应暂停，ES 最多 5,000 条记录。备份含原始片段和问答轨迹，限制访问并安排独立存储。原始课程文件仍在工作区，必须额外备份。仅有这台机器的备份无法抵抗整机损坏。
5. Milvus 独立实验使用[内置 etcd 配置](embedEtcd.yaml)与[试验脚本](milvus_trial.py)，参考 [Milvus 2.5 单机部署](https://milvus.io/docs/v2.5.x/install_standalone-docker.md) 和[该版本的嵌入配置](https://github.com/milvus-io/milvus/blob/v2.5.5/scripts/standalone_embed.sh)。先停本项目演示栈的 Java、ES 与解析器。试验只对首版 2,005 个向量和带 eligible 字段的题目清单有效。完成后停止 Milvus，恢复演示服务。

## 5. 按章查证与排错

试点配置文件的 `rerag.course-outline` 每行写一对文档编号和章节主题，用空格分开。只有授权范围恰为 `course` 时才使用。配置更新要和教材版本一起审阅，章节编号缺失或过期可能导致无结果。未知的模型输出只能回到原有授权范围搜索。更换配置时先备份对应的应用和配置文件，重建应用容器后检查健康状态及两份来源的问答。

在加载测试身份的临时终端中运行以下命令。每次使用新名字，前两个命令会调用现有模型。第二次调用会重新规划，因此可能选到不同的资料。最后一行只在本机核对候选编号与发布语料。不要给线上用户开放实验接口。

```powershell
$tag = Get-Date -Format yyyyMMddHHmmss
python -X utf8 -B scripts/evaluate.py answers M01 B04 B05 N01 --name "check-$tag" --preview M01 B04 B05
python -X utf8 -B scripts/evaluate.py diagnose M01 --name "inspect-$tag"
python -X utf8 -B scripts/analyze_diagnostics.py "evaluation/lab/reports/inspect-$tag.jsonl"
```

`POST /api/v1/lab/diagnose` 只在试点启用，使用与正式请求相同的知识空间授权，跳过答案缓存。诊断字段不包含草稿、正文或内部异常。响应的 `response` 字段仍然可能包含正式答案及有权查看的证据，勿把整份 HTTP 响应写入共享日志。详细流程见[第 15 篇](../../docs/learn/15-多文档问答为什么会漏答.md)。

## 6. 资源和风险

主机共享给其他项目，所有操作都只针对 ReRAG 命名的卷、镜像和实例。测试与演示采用独立账号、端口和数据卷。目前两份主应用共享 Redis 与同一台物理机，仍有单机故障风险。企业身份联调、撤销传播、远端备份、组织证书、备用模型实测与长周期压测仍是发布前工作。

## 第 38 阶段流式试点

[使用与复测](../../docs/learn/39-流式问答与深度思考.md)。新的 [live-preview.sh](live-preview.sh) 沿用第 37 阶段的试点镜像、配置和主租户权限，单独运行 rerag-s38 并绑定回环 18088。服务端用 RERAG_LIVE_ENABLED=true 启用 SSE、推理强度选择及运行统计。首启创建 live_turn_usage 表和按租户、时间的索引。未设置该开关的部署保持原有 JSON 接口。

启动前核对可用内存，避免同时启动集成测试栈。先构建管理端，执行 JDK 21 的 clean verify，再把可执行 JAR 以 s38.jar 命名放在试点目录，并在构建机生成格式为 SHA256 加两个空格加 s38.jar 的 s38.sha256。将清单和脚本与 JAR 放在同一目录。运行 bash live-preview.sh。脚本只替换带 live38 标签的同名容器。等待健康检查后双击 start-live.cmd。桌面版由 Node 代理流式转发，访问路径不经过边缘网关。若使用边缘网关，要在 app 和 replica 一起启用同版本流式服务并应用更新后的 gateway.conf。流式与取消路径按 X-User-Id 一致性哈希，其他请求继续走原路由。网关应透传稳定的身份头，身份和所有权仍由服务端校验。若实例失联、成员变更或身份头变化，不保证仍能找到原流。

回退时关闭本机启动器，在小主机确认容器标签后停止 rerag-s38，改用 start-feedback.cmd 连接 18087。回退不删库、不清空历史会话和统计。主应用和第 37 阶段服务与本次试点共享数据，不要把主租户当作一次性验收库。
## 第 39 阶段双实例试点

[学习教程](../../docs/learn/40-流式问答稳定性与故障切换.md) · [数据与复算](../../evaluation/lab/reports/s39/README.md)。本部署在已有试点基础上增加两个 JVM 和一只独立网关，沿用受控的主租户和密钥挂载。仅监听小主机回环。与原 18088 应用并存，不直接替换原边缘网关。

### 安装与健康检查

1. 确认主应用依赖健康，`/opt/rerag-demo` 的 compose 配置和镜像就绪，Docker 网络 `rerag-demo_data` 可用。网关复用已安装的 `rerag-edge-gateway-1` 镜像，需支持上游 DNS 动态解析。核对剩余内存、可用端口和数据库连接上限。小主机资源有限，集成测试栈请分时启停。
2. 在仓库根目录用 Node 22.13 以上版本和 Java 21 依次执行 `npm --prefix rerag-admin ci`、`npm --prefix rerag-admin run build`、`mvn -f rerag-app/pom.xml clean verify` 和 `node rerag-admin/tests/bundle.mjs`。不要在并发测试中途替换代码和配置。
3. 把可执行 JAR 命名为 `s39.jar`，在构建机生成 `s39.sha256`，内容为小写 SHA-256、两个空格和 `s39.jar`。将二者及 [stream39.sh](stream39.sh)、[stream39.conf](stream39.conf)、[fault39.sh](fault39.sh)、[resources39.sh](resources39.sh) 通过已验证主机指纹的 SSH 连接传入试点运维账号的 `~/rerag39`。目录仅允许运维账号访问。
4. 在小主机运行 `cd ~/rerag39 && bash stream39.sh all`。脚本校验 JAR，安装按摘要命名的只读版本，逐个启动 A、B，检查 Nginx 配置并启动独立网关。只替换带 `rerag.stage=stream39` 的同名容器。已有在线双实例升级时先执行 `bash stream39.sh a`，确认 A 健康后再执行 `bash stream39.sh b`。仅在改网关配置且允许短时中断时单独执行 `bash stream39.sh gateway`。
5. 检查 `http://127.0.0.1:18089/actuator/health`、18090 和 18091 的同路径。三者应返回 200。核对两台工作实例内的 `/srv/app.jar` 摘要。Windows 上关闭旧启动器，双击 [start-cluster.cmd](../../start-cluster.cmd)。本机前台 18180、管理端 18181，本机 18080 经 SSH 转发至网关 18089。

SQL 变更为增量建表和新增可空列。`live_rate` 是已认证身份的跨节点配额，`live_lease` 是活动租约，`live_generation` 逐次记录最终生成调用，`live_turn_usage` 保留按连接计数的老口径。运行监控展示近 24 小时，查询窗口不等于自动删除策略。生产接入前按实际审计制度设置归档、保留期限和最小权限。试点首启需要 DDL 权限，生产宜作为独立迁移步骤执行。两台应用的单实例内存上限分别为 740 MiB，JVM 堆上限 320 MiB。额外网关独立使用 64 MiB。默认开启本阶段功能，实例名由部署文件设为 a、b。

### 复测顺序

推荐在小主机运行 [run-stream39.sh](run-stream39.sh)，测试身份只送到主机内的非特权 Node 子进程，不通过终端导出。使用 Node 22.13 以上版本。在试点目录按仓库相对路径放入 deploy/lab 下的 run-stream39.sh 和 fault39.sh、rerag-admin/tests 下的相关测试脚本与 stream-client.mjs、rerag-app/rerag-boot/src/main/resources/static/live.js。身份读取依赖已有的受控试点权限。生成的测试数据使用新文件名。主机内运行的端到端耗时不含工作站和 SSH 转发时间。

```bash
cd ~/rerag39
bash deploy/lab/run-stream39.sh stream-peer run1-peer.jsonl
bash deploy/lab/run-stream39.sh stress-live run1-max.jsonl max
bash deploy/lab/run-stream39.sh stress-live run1-burst.jsonl burst
bash deploy/lab/run-stream39.sh stress-live run1-soak.jsonl soak 21
```

下表列出具体脚本用途。运行器参数依次为测试名称（去掉 .mjs）、本机输出文件名及其余参数。故障演练需要显式传入 --pilot-only。常规 CI 只跑离线测试和历史数据复算。

| 测试 | 调用参数及注意点 |
|---|---|
| 突发 | `stress-live.mjs burst 新路径.jsonl`。12、24、32 同时发起。实际是否命中缓存看 cached |
| 长尾 | `stress-live.mjs max 新路径.jsonl`。同一复杂题连续六次，正式调用模型 |
| 持续压力 | `stress-live.mjs soak 新路径.jsonl 21`。并行在小主机运行 `bash ~/rerag39/resources39.sh 23 > 新路径.csv`。记录系统时区，资源按 epoch 对齐 |
| 跨实例 | `stream-peer.mjs`。复用会话请求、跨节点取消和用量权限，输出 JSONL |
| 限流 | `stream-quota.mjs`。用空闲的 reviewer 测试身份访问自身信息，交错打到两台实例。将占用该用户一分钟的测试额度 |
| 超短预算 | 仅在没有其他业务流量的演练窗口执行 `bash stream39.sh limit` 临时把 B 预算改为 600 毫秒，再运行 `stream-budget.mjs`。**演练后无论是否成功都执行 `bash stream39.sh b` 恢复常规配置**。检查 B 健康和后续调用耗时 |
| 进程退出 | 确认试点无他人使用，执行 `failover-live.mjs --pilot-only 新路径.jsonl`。由小主机本地控制脚本调用 `fault39.sh --pilot-only`。其中一台会被强制停止。脚本会尝试自动恢复，仍需人工核对两只容器健康和重新分流。如异常退出，核对容器标签后执行 `docker start rerag39-a rerag39-b`，等待就绪再试 |

实时演练会产生成本及少量专用会话。历史评测脚本不要与吞吐测量同时跑。常规回退可通过停止本地预览、启动 [start-live.cmd](../../start-live.cmd) 重新连接 18088 实现。若需释放资源，确认标签后仅停止 `rerag39-gateway`、`rerag39-a`、`rerag39-b`，不要执行共享项目的 `compose down`。回退保留会话、账本与审计记录。

#### 现场控制用例

以下命令在小主机 `~/rerag39` 中分项执行。两次大批量请求之间等配额窗口刷新，故障脚本只用于独占的演练窗口，运行前确认两个实例都健康。`stream-live` 会新增测试对话，`failover-live` 会强制停止其中一个工作进程并尝试恢复。

```bash
bash deploy/lab/run-stream39.sh stream-live run1-contract.jsonl
bash deploy/lab/run-stream39.sh stream-quota run1-quota.jsonl
# 只在上文的超短预算演练期间调用，最后恢复 B 并核对其健康状态
bash deploy/lab/run-stream39.sh stream-budget run1-budget.jsonl
# 确保恢复完成再进行独立断机演练
bash deploy/lab/run-stream39.sh failover-live run1-recover.jsonl --pilot-only
```

#### 在小主机内独立执行 74 个存储集成测试

1. 使用上面的 Java 21 构建，显式把 Maven 本地仓库指向仓库根目录下的 `.m2/repository`。依赖版本跟随本次构建。PowerShell 在仓库根目录执行以下命令，先用 `javac -version` 核对版本。
2. [打包程序](package39.py)从本地 Surefire 报告读取本次运行的类路径，只收集允许的依赖、类文件和测试资源。请勿用 `-O` 关闭 Python 的断言检查。XML、环境文件、日志和测试口令都不打入包。

```powershell
New-Item -ItemType Directory -Force .m2/reg39 | Out-Null
$platform = '.m2/repository/org/junit/platform'
$cp = @('launcher','engine','commons') | ForEach-Object {
  "$platform/junit-platform-$_/6.1.3/junit-platform-$_-6.1.3.jar"
}
$cp += '.m2/repository/org/apiguardian/apiguardian-api/1.1.2/apiguardian-api-1.1.2.jar'
javac -proc:none -cp ($cp -join ';') -d .m2/reg39 deploy/lab/Integration39.java
if ($LASTEXITCODE) { throw 'Integration39 compile failed' }
python -B deploy/lab/package39.py
if ($LASTEXITCODE) { throw 'Bundle failed' }
Get-FileHash .m2/reg39/it39.zip -Algorithm SHA256
```

3. 将 `it39.zip` 复制到小主机单独的新目录，限制为仅本用户访问。`sha256sum it39.zip` 比对无误后解压。确认已按本文前部启动隔离的 `rerag-it`，PostgreSQL 为 15432，Elasticsearch 为 19200。测试会写数据，禁止指向演示库或生产库。
4. 在该目录用 Java 21 执行 `bash integration39.sh`。脚本从本机受控文件读取测试专用凭据，启动 [JUnit 测试入口](Integration39.java)。仅返回 `IT39` 摘要。发现数与成功数都应为 74，跳过和失败均为 0。测试清单随将来的代码变化需要同步核实。失败时在主机上查受限日志，禁止将含环境详情的日志或密码回传。结束后按原状态管理隔离测试栈，避免与压力测试争用内存。

## 第 40 阶段独立主备试点

见[部署与故障演练手册](ha40/README.md)、[原始数据](../../evaluation/lab/reports/s40/README.md)和[源码教程](../../docs/learn/41-加强思考与主备切换及用量对账.md)。应用入口 18092，两个应用实例分别在 18093 和 18094，仅监听小主机回环。原版 18089 保留。两套数据库在复制快照之后分别写入，切回旧入口前先核对试点数据去向。
