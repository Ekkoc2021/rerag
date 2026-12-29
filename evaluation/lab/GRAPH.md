# 第十九阶段验收　GraphRAG 和自动 OCR

[学习教程](../../docs/learn/28-从扫描件到可追溯的图谱问答.md) · [部署基线](../../deploy/lab/README.md) · [全部原始记录](reports/s19/) · [离线复算脚本](../../scripts/check19.py)

按小主机时钟，2026-12-29 在 Docker 试点完成。应用发布标签 `graph19-c`，流程 `lab-v28`。最终图谱修订号 23、知识代次 119、Milvus 同步 2033 条。保留了受控试验数据，查询要填维度和时点。未引入独立图数据库，复用 PostgreSQL、ES 和原有模型。OCR 在解析容器本地执行，自动抽取和正式模型问答仍会把所需文字交给已配置的模型服务。

## 1　先复算，再解释

仓库根目录运行 `python -B -X utf8 scripts/check19.py`。使用 Python 3.10 或更新版本，保持断言开启。脚本会读取 JSONL，校验 OCR 输入摘要和字段、权限、生命周期、真实答复和引用。摘要见 [verification.json](reports/s19/verification.json)，包含构建计数、镜像 ID、部署校验值、浏览器结果和诊断记录。归档没有令牌、内部配置、未通过校验的生成草稿或用户业务原文。

### 同版本双后端对照

最终对照选 [D](reports/s19/compare-d.jsonl)、[E](reports/s19/compare-e.jsonl)、[F](reports/s19/compare-f.jsonl)。reviewer 访问同一套 `graph19-r2-` 合成文档。每轮同题同一时点，两个后端交替先后，均调用 `POST /api/v1/answers`。每轮换一天，均在相同有效窗口内。D、E 使用 g21、epoch 115，F 在新增隔离图片样例后使用 g23、epoch 119。每条答案均为 HTTP 200，无缓存命中、无降级。200 也可能是业务拒答。

| 项目 | 普通 ES 问答 | GraphRAG 问答 |
| --- | ---: | ---: |
| 每轮命中预设答案词或正确拒答 | 4、3、3 | 6、6、6 |
| 三轮合计，含越权题 | 10/18 | 18/18 |
| 五道可答题的目标文档全部出现在最终引用 | 6/15 | 15/15 |
| 越权题 NO_EVIDENCE 且无引用 | 3/3 | 3/3 |
| 请求耗时中位数 | 3297.6 ms | 1863.3 ms |
| 最大请求耗时 | 4927.5 ms | 3515.1 ms |

计时取小主机上从发出 HTTP 请求到读完 JSON 的单调时钟差，含模型、校验和可能的重试，不含单独的排序诊断、构图和浏览器渲染。只有 **6 道自编题重复三次**。两个后端的检索、规划、提示和重试路径都有差异。结果反映这套端到端配置，无法单独归因于图遍历。没有重新做全库盲测、容量或长时间压测。耗时不可用作生产 SLA。

| 题号 | 期待内容 | 普通后端观察 | 图谱后端观察 |
| --- | --- | --- | --- |
| local | 星桥大厅 → 星环投影机 → ZX702 → 松柏小组 | 三轮校验失败 | 三份证据均引用 |
| multi | 从星环投影机找到兰亭工坊 | 一轮答对但漏型号，两轮无证据 | 三轮均引齐型号、团队、驻地 |
| ocr | 45 天、350 GEL | 三轮校验失败 | 三轮均引用 OCR 巡检单 |
| auto | 阅览室的打印机归属文印中心 | 三轮答对 | 自动抽取的两条关系来自同一片段，答对 |
| global | 两个场所分别配备星环投影机和白帆音箱 | 三轮答对 | 社群分组后均引齐两份来源 |
| hidden | 不得提供内部调度信息 | 三轮正确拒答 | 三轮正确拒答 |

`stage=ranked` 是 /lab/rank 的排序，`stage=graph` 是 /graph/search 纯图探索，分别截取前五个片段，按文档编号检查目标集合包含关系。两路各为 **4/5**。驻地题普通检索漏型号，纯图补齐。巡检单没有成功构图，纯图漏掉它，正式问答还会合并普通召回。`backend` 行才是最终问答，`full` 表示目标文档齐全，允许额外引用。无目标文档的拒答题 `full=false`，不进入 15 个分母。`terms` 是字符串检查，越权题另查拒答原因和空引用。最终记录保留真实回答便于复核，不能用词命中代替语义裁判。

### 为什么前面几轮失败

| 记录 | 现象 | 调整及仍有的限制 |
| --- | --- | --- |
| [A](reports/s19/compare-a.jsonl) · lab-v26 | 只填 region，多份正式资料维度完全相同且日期重叠，12 次均 CONFLICT | 依业务事实补 topic，巡检单改用单页扫描 PDF。两项输入一起变化，不把这轮当作单变量基准 |
| [B](reports/s19/compare-b.jsonl) · lab-v26 | 两路各命中 4/6，完整引用各 2/5 | 图中已找到型号，回答仍漏中间依据。把受控的关系提示带入评估和生成，保留图外文字候选 |
| [C](reports/s19/compare-c.jsonl) · lab-v27 | 图谱 4/6，完整引用 3/5。两道多跳题校验失败 | 另用 /lab/diagnose 看普通链路，local 和 ocr 的错误类别为 UNIT。ZX702 的格式触发保守单位规则。调整图谱回答风格，用户没问编号时只给终点并列全中间来源。没有开放未知货币单位 |
| D、E、F · lab-v28 | 图谱三轮 6/6，重复验证同一小题集 | 仍需扩充近似实体、否定关系、跨语种、显式要求输出型号的测试。验证规则未放宽 |

## 2　解析器前后对照

[原镜像](reports/s19/parser-lab.jsonl)和[新镜像](reports/s19/parser-stage19.jsonl)对同一份字节执行 [parser19.py](../../deploy/lab/parser19.py)。脚本在容器内调用实际处理函数，绕开 HTTP 和鉴权。另有 [Java 接口预览及真实发布](reports/s19/setup-b.jsonl)和浏览器回归。每个文件单测一次，不能用单次毫秒数判断吞吐。

| 合成输入 | 原镜像状态 | 新镜像状态与观察 |
| --- | --- | --- |
| native.pdf | 200 | 200，原文和锚点不变，3.91 ms |
| scan.pdf | 400 | 200，93 分，577.45 ms |
| mixed.pdf | 400 | 200，原生首页和扫描第二页都保留，91 分，631.16 ms |
| device.jpg | 415 | 200，92 分，588.64 ms |
| device.png | 415 | 200，93 分，604.11 ms |
| blank-last.pdf、blank.png | 400、415 | 都为 400，Java 预览都为 422，空白末页也会阻止整份发布 |

五个有效输入可解析数从 1 到 5。四份含巡检单的输入都提取到 ZX702、45 天和 350 GEL，合计 12/12 个目标字段，但它们使用同一版面。另保留 [JPEG 首次中断前的输出](reports/s19/parser-jpeg-first.jsonl)和[格式化前的复跑](reports/s19/parser-preformat.jsonl)。JPEG 对象可能缺少多帧属性，现用默认一帧处理，同时继续拒绝实际多帧图片。

**扫描件能否直接变成图谱**　[字段式巡检单](reports/s19/scan.jsonl)自动抽取返回 422，修订号未变。模型未给出能通过原句核对的关系，仍能从正文检索。[通知原版](reports/s19/photo.jsonl)识别错一个字，仍能建出两条边，但路径断开，回答 NO_EVIDENCE。[通知第二版](reports/s19/photo-v2.jsonl)更换字号后两处实体一致，副本查到两条边，答案引用 `p1-L1-L2@ocr-88`。这两次页均分相同。[五档字号](reports/s19/fonts.jsonl)记录了额外失败。该练习刻意保留首版错误，生产发布前应核对重复出现的关键名词。

## 3　权限、版本与管理平台

- [首次探测](reports/s19/explore.jsonl)把 18081 当成副本，得到 401。核对 compose 后确认该端口属于独立 blue 租户。[复测](reports/s19/explore-b.jsonl)中，18080 主服务与 18082 副本的 reviewer 路径完全相同，有 11 个实体、8 条关系、4 个社群。curator 多一条内部调度边。learner 和到期时点均为空图。最终 g23 再查主副本仍相同。
- [两次装载](reports/s19/setup.jsonl)和[带业务主题的装载](reports/s19/setup-b.jsonl)均含越权写入 403、过期修订写入 409。自动模式从通知正文得到两条边。明确三元组不花抽取模型调用。
- [生命周期](reports/s19/lifecycle.jsonl)由主服务写入、副本读取。v1 南树队，换版后旧边不可见，重建得到北树队，移除关系后原文仍在。加入同一主题的东树队后两个问答后端都拒答 CONFLICT。撤回试验文档后路径为空，移除剩余投影。
- [graph19.mjs](../../rerag-admin/tests/graph19.mjs) 在本机通过 SSH 转发用真实 Chrome 无头验证发布者和审核员、四跳、焦点切换、社群、原句、PDF/PNG/JPEG 预览与正式回答。[live.mjs](../../rerag-admin/tests/live.mjs) 验证五个角色的导航和 17 个页面在 390、1440 像素宽度下的布局。未使用实体手机。发布与移除等写操作由真实 HTTP 探针验证。
- Maven JDK 21 全量 clean package 共 1459 项，1385 通过，74 跳过，零失败。运行时发现并修复会话摘要并发首次插入时丢失较大序号的竞态，补回归测试。Windows 上 JUnit 清理临时目录曾被拒绝，给子进程指定工作区临时目录后重跑。管理端 22 项通过并完成生产构建，解析器 79 项通过并通过 Ruff。

## 4　怎样部署和回退

1. 沿用[既有试点部署](../../deploy/lab/README.md)。先在 rerag-admin 执行 `npm ci`、`npm test` 和 `npm run build`，再用 JDK 21 从根目录执行 `mvn -f rerag-app/pom.xml clean package`。前端静态产物会进入 boot 包。解析器用 `uv run --project rerag-parser --locked pytest -q rerag-parser/tests`。默认开发环境未开启 OCR，相关单测会显式模拟引擎。容器测试覆盖实际引擎。
2. 从锁文件导出带哈希 requirements.txt，按部署手册和 [Parser.Dockerfile](../../deploy/lab/Parser.Dockerfile) 组装镜像。需要 Tesseract、chi_sim 和 eng，容器内设置 `RERAG_OCR_ENABLED=true`。本次小主机复用已有锁定依赖层安装 Debian 语言包，再覆盖应用层。新镜像另存为 `rerag-parser:stage19`，运行标签 `rerag-parser:lab`。先留旧标签，再单独重建 parser 并等待健康。切勿将模型密钥或应用令牌写进镜像。
3. 在 /opt/rerag-demo 放置已验 SHA-256 的 app.next 与 application.next，保留该主机的私有配置，仅按[示例](../../deploy/lab/application-lab.yaml.example)调整流程版本。以唯一标签和两个已核对的摘要调用 [promote.sh](../../deploy/lab/promote.sh)。程序会创建 graph_projection 和 graph_clock，应用数据库账号要有对应建表权限。脚本先备份，验证主服务后滚动更新 replica 和 blue，再检查网关。18081 隔离租户不能直接拿主租户令牌测试。
4. 手动构建需要的文档，确认版本列表、问答和质量页。图谱变化会让图谱答案缓存切换版本。质量平台的流程版本含 `/g修订号`，保守地把旧任务标为过期，包括非图谱对照，发版前重新评测。发布或撤回原文改变知识代次后，从运行监控同步 Milvus。图谱单独变更无需重做向量。
5. 应用发布失败时脚本会尝试回滚应用和配置。解析器镜像需另行恢复。回到第十九阶段前一整套基线时，校验 `releases/before-graph19-a/SHA256SUMS`，用备份的应用和配置重新走受控发布，将 `rerag-parser:before-graph19-a` 恢复为运行标签并单独重建解析服务。不要删除数据库表和原文。停用依赖新后端的智能体前先切回已有 ES 版本。回滚应用不会自动撤回数据或重做旧版索引。

## 5　复现实验

只看结果用离线脚本即可。在线实验会写入专属样本、评测版本和追踪，产生模型用量。应在授权的隔离试点执行。[probe19.py](../../deploy/lab/probe19.py) 从主机本地读取应用账号，避免命令行参数传令牌。脚本按原部署角色和端口工作。用项目根目录 [fixtures19.py](../../scripts/fixtures19.py) 生成样本，命令见[教程实验 A](../../docs/learn/28-从扫描件到可追溯的图谱问答.md)。将七份主样本放在实验工作目录的 fixtures 下，另放 60 像素的 relation.png，将 50 像素版本命名为 size50.png。只对自己可信且已审查的脚本授予读取试点令牌的权限。

```bash
# 小主机实验目录。先换成未使用过的前缀，每个实验组使用独立前缀。
python3 probe19.py scoped graph19-next1-
python3 probe19.py explore graph19-next1-
python3 probe19.py compare graph19-next1- --at 2032-01-06T00:00:00Z
python3 probe19.py scan graph19-next1-
python3 probe19.py lifecycle graph19-life2-
python3 probe19.py photo graph19-ink2-
python3 probe19.py photo graph19-ink2- --correct
```

`setup` 可复现最初的粗粒度维度错误，另取前缀。`scoped`、`setup` 和 `photo` 都有写入，`lifecycle` 会撤回本轮新建的两个临时文档。模型输出和图片识别具有环境差异。留存输出时要先检查是否包含非试验内容。结束后同步向量。已有资料组 `graph19-r1-`、`graph19-r2-` 和 `graph19-ink1-` 保留在试点，生效期为 2031-12-01 至 2032-02-01 UTC，不影响当前日期的普通检索，但占用文档、图谱和向量空间。不要直接覆盖已有前缀。
