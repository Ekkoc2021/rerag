# 第 37 阶段回归记录 · ff7f815

2026-12-30，Windows 开发机和小主机 Docker 试点。**本次没有达到全绿。** 自动化用例均通过，仓库的 Python 静态检查仍有 42 条问题。真实问答出现间歇性误拒答、校验失败和一次降级。下文均按首轮计分，复测另存。

## 流式回答和思考模式

**现在是一次请求、一次返回完整答案。** [回答接口](../../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/AnswerController.java) 只声明 JSON。[请求对象](../../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/AnswerRequest.java) 忽略未声明字段。[桌面代理](../../../../scripts/start-ui.mjs) 等待 `upstream.text()`，[工作台](../../../../rerag-app/rerag-boot/src/main/resources/static/workspace.js) 等待 `response.json()`。用户看到的计时和“停止等待”都在前端执行，停止等待不保证后端模型已停止。

直接经 SSH 转发请求小主机的 `POST /api/v1/answers`，问题为“按基础篇，HyDE 用什么内容做向量检索？”。[抓取记录](http.json) 只保留响应结构、状态、毫秒和追踪编号。

| 探测 | HTTP | 首次读到正文 / 读完 | 结果 |
|---|---:|---:|---|
| 普通 JSON | 200 | 1743 / 1744 ms | 一次读取，1 条引用 |
| 只接受 `text/event-stream` | 406 | 无正文 | 不提供 SSE |
| 同时带 `stream=true`、`thinking.type=enabled`、`enable_thinking=true` 和 `reasoning_effort=high` | 200 | 1939 / 1939 ms | 仍是完整 JSON，无推理字段 |
| 选择 SELF_RAG | 200 | 2482 / 2482 ms | 返回检索判断、检索、生成三个步骤名 |

一次读取本身受缓冲影响。判断依据还包括服务端接口约定、SSE 协商失败与前端读取逻辑。不能把上述首字节时间当作模型首个 token 耗时。

**没有供用户切换的模型深度思考模式。** 核查运行容器挂载配置，主模型 `thinking.type` 为 `disabled`，与[部署模板](../../../../deploy/lab/application-lab.yaml.example)一致。[备用及裁判请求](../../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/SecondaryChat.java)设为 `enable_thinking=false`。结论只适用于当前接入方式，不推断模型供应商的其他能力。

[推理图](../../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ReasoningGraph.java)会规划问题、检索、检查证据，必要时重新规划，然后生成、校验和收尾。回答详情显示轮数和引用。部分策略通过 `X-Rerag-Steps` 返回阶段名称。它们可用于诊断检索流程，用户无法由此打开模型思考开关。

如果后续增加流式体验，建议先发送检索和校验进度。证据校验通过后再展示答案，避免把后来需要拒绝的草稿提前显示给用户。模型推理强度应独立配置和评测。

## 运行环境和自动化结果

- Git 基线 `ff7f815`。测试使用 `node scripts/start-ui.mjs --feedback` 连接 `rerag-s37` 的 18087 端口。镜像挂载的 JAR 摘要为 `c5b6e32e7c64e5870c5eedd3b2731f01370978da3656de1f2051169c38ea35be`。对本轮 clean verify 生成的包和部署包递归展开项目子 JAR，逐文件比较 891 项内容摘要，差异 0。打包时间戳未纳入比较。
- JDK 21 离线执行 Maven clean verify，第一轮 1417 通过，74 个条件用例另在独立的 `rerag_it` 和 `rerag-it` 运行。最终核对 160 份 Surefire XML，共 1491 条，失败、错误、跳过均为 0。两只临时启动的测试容器已恢复停止。未在试点业务库执行集成测试的建表和清理操作。
- 管理端 27 项通过。类型检查、生产构建、32 个 JAR 内资源、启动脚本语法、四套 Compose 模板、四个 Shell 文件语法通过。
- Python 3.13 的锁定环境经 `uv sync --locked --check --offline` 核对。解析服务 79 项通过，另有一条 Starlette 测试客户端弃用警告。脚本 22、长稳工具 5、现场归档 7、会议 13、运营商 10 项通过。以上 Java、管理端和 Python 合计 **1654 项**，不含本页的线上题数。课程严格校验覆盖 14 份资料，52 道可答题没有缺失的引用片段。
- 在 `rerag-parser` 运行 CI 命令 `ruff check app tests ../scripts ../deploy/lab` 未通过。Ruff 0.17.7 共报 C408 28、I001 7、C401 2、F401 2、RUF100 2、RUF007 1，涉及 [12 份脚本](ruff.txt)。单查解析服务 app 和 tests 通过。本次保留这些已有问题，没有批量改写脚本或放宽规则。
- Chrome 真实联调覆盖五种角色、18 个管理页面、390 和 1440 像素、课程问答与手机续问、引用原文、追踪、点踩转点赞且不授权训练、四路检索、会话归档和处理反馈。初次处理反馈已写入成功，但处理后移到第 19 行，原脚本仅在首页 10 行中等待。已修改[浏览器回归用例](../../../../rerag-admin/tests/workflows.mjs)按本次追踪号筛选，再验证“已处理”和“查看详情”，用两条新记录连续复测通过。试点中会留下测试会话、反馈及追踪。
- [反馈导出](http.json)的回归、SFT、DPO、Embedding、Reranker 分别为 8、8、2、5、10 行，按 JSON 对象及行序与[第 37 阶段归档](../../../feedback37/README.md)一致。学习者尝试下载 SFT 返回 403。灰度修订号 6，候选比例 0%，已批准 8 条。未发布训练或切换流量。

## 真实问答首轮

| 题组 | 按本轮规则通过 | P50 / P95 毫秒 | 降级 | 需复核 |
|---|---:|---:|---:|---|
| [开发集](answers.jsonl) | 59/60 | 2293.5 / 4700 | 0 | X04 |
| [历史 H](holdout-v1.jsonl) | 24/24 | 1796.5 / 3411 | 0 | H23 转人工符合约定 |
| [历史 J](holdout-v2.jsonl) | 23/24 | 2269.5 / 3735 | 0 | J12 |
| [会议与设备运维，Elasticsearch](meeting.jsonl) | 28/30 | 2010.5 / 3970 | 1 | C06、N02 |
| [会议与设备运维，GraphRAG](meeting.jsonl) | 30/30 | 1623 / 3437 | 0 | 无 |

每组使用两个并发工作线程。首轮均无 HTTP 执行错误、无答案缓存命中。客户端耗时包含 SSH 转发。会议两组按先 ES 后图谱的顺序运行，使用相同的 30 道题。各组评分规则不同，不能相加当作模型准确率。没有额外启动语义裁判，历史题属于复测，不能当成独立盲测。

- 开发集使用 [evaluate.py](../../../../scripts/evaluate.py) 的 `answers --workers 2` 与 `rank --workers 2`，用各自的独立名称运行。52 道应答题中 51 道给出答案并在前五条引文中覆盖全部指定证据，8 道应拒答题均没有答案且原因匹配。未逐条评判全部表述。[独立检索](rank.json) 60/60 向量可用。在 52 道应答题中，词法、向量、融合、重排的前五条完整覆盖分别为 28、35、31、45。重排 Hit@5 为 88.46%，MRR@5 为 0.8045。检索的首轮排序和最终答案引用是两个指标。
- H、J 使用历史标签和同一问答接口，检查指定引文、题目要求的关键词和预期拒答原因。H02 允许已登记等价证据，本轮按原文也通过。原始文件保留了初始探针仅允许 REFUSED 的 `ok` 字段。H23 是要求投诉赔偿，应转人工。按 [ReasoningResult](../../../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ReasoningResult.java) 和 [QualityScoring](../../../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/quality/QualityScoring.java) 的约定，ESCALATED 携带 OUT_OF_SCOPE 且答案为空符合预期。复算脚本基于题目标签重判，另一次请求也核实了空答案。未修改原始行。
- 会议题使用 [measure.score](../../../meeting/measure.py) 检查关键词、指定文档和版本、OCR 锚点、范围和拒答。图谱组 G06 走全局，其他走局部。G01 至 G05 命中已核实的关系路径。单次对照不能证明所有差异都由图谱导致。
- [策略探测](strategies.jsonl)用同一 HyDE 课程题验证七种策略、四种扩展和 Milvus，12 次均返回带引用的答案。这里只验证通路。[OCR 与图谱](graph.json) 七个文件预览和历史锚点、关键字段、状态相符，包括两个预期 422 的空白样本。获授权测试角色检到四跳，学习者得到空路径。设备维护团队问题答出松柏小组并引用三份资料。

## 失败与复测要点

1. **X04 跨空间误拒答。** 同时问营业厅价格和内部受理组。首轮两轮推理后报 NO_EVIDENCE。[单独排序](x04-1.jsonl)四路都命中两份证据。[第一次重问](x04-2.jsonl)仍拒答，[第二次](x04-3.jsonl)包含 30 GEL、松针复核组和两份引用，[第三次](x04-4.jsonl)命中缓存。[首次诊断](x04-5.jsonl)及[随后四次](retry.jsonl)均成功。原失败请求未留逐节点快照，无法断定证据是哪一步丢失的。
2. **J12 中文数量校验。** 问按投入产出比应先优化什么，首轮 VERIFICATION_FAILED。四次诊断有一次重现，证据已到达校验前，诊断码为 CHINESE_QUANTITY，另三次成功。下一步应分开测试“第一步”这样的顺序词和金额、数量。未记录被拒草稿，不能断言触发词就是“第一步”。
3. **会议 C06 和 N02。** 前者需要同时给出前台报修要素和内部受理组，ES 首轮无证据。后者按身份应以 NO_EVIDENCE 拒答，实际返回 REFLECTION_UNAVAILABLE 并标记降级，未给出答案和引文。[各重试两次](meeting-retry.jsonl)均符合预期，C06 第二次为缓存，N02 有一次耗时 15270 ms。不能据此宣布故障已消失。

## 离线复算和边界

在仓库根目录执行，脚本只读去正文记录，不访问小主机。

```powershell
python -B -X utf8 evaluation/lab/reports/regression-ff7f815/verify.py
```

脚本从逐题行复算分组统计、核对开发集汇总和追踪唯一性，并核验协议、训练集行数、OCR、策略等记录。未保留模型正文，不能做二次语义判分。另执行了第 17 阶段报告复算、ANN 和 OCR 历史复算、会议第 20 至 26 阶段与运营商归档校验及两份离线报告的 Chrome 测试。运营商归档里保留的历史候选判定仍为 HOLD，详见[原始说明](../../../telecom/README.md)。这些历史复算没有重新执行压力测试。

本次范围为现有试点的功能回归。未重新建立独立运营商实验库，未在共享环境重发知识、变更账号权限、重新同步向量、做故障注入、流量切换或长时间压测。结果不足以作为生产发布批准。
