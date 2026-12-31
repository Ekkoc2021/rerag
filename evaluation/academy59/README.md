# 第 53 至 59 阶段学习与问答验收

[七站学习路线](../../docs/learn/60-把专线项目讲明白并接受连续追问.md) · [第 52 阶段基准](../quality52/README.md)

## 先看哪一条

想练故障排查，打开 [before.jsonl](before.jsonl)，按 S5 找一条记录。手册写的是提交人，客户问能否通过。引用真实，含义仍错。再看 [release.jsonl](release.jsonl) 相同 id、strategy、sse 的结果。另找 S3 检查角色问题没有被全部拦截。

本次使用小主机独立 Docker 试验实例、实际搜索和模型服务。数据为合成业务题，不含真实客户工单。保留每题 trace 和引用标识用于本地核对。图表只读这批记录，不发送给外部统计服务。

## 专线四轮，保留第二次复跑的退步

[题目与条款](lines.json) 在跑测前冻结。[组装脚本](line59.py) 每份手册生成四段，只把原文、标题与版本送入课程库。[发布回执](released.jsonl) 共三份。每组有 4 道应答和 2 道应拒，共 18 道问题。每题两种策略、两个通道，总计 72 次请求。普通 POST 和 SSE 都按最终交付验收。SSE 另检查增量拼接一致。

|记录与构建摘要|RERAG|ADVANCED|合并通过|混合 P95|错题|
|---|---:|---:|---:|---:|---|
|[首次](before.jsonl) · [冻结](freeze.sha256)|30/36|30/36|60/72|2222 ms|S1、S5、N5|
|[首轮修正](after.jsonl) · [构建](corrected.sha256)|36/36|36/36|72/72|2260 ms|无|
|[复跑波动](final.jsonl) · [构建](final.sha256)|34/36|34/36|68/72|2547 ms|S6|
|[账务边界修正](release.jsonl) · [交付构建](release.sha256)|36/36|36/36|72/72|2339 ms|无|

- S1 的“月租标准”里包含“月租”。修正后完整字段与另一个单独出现的字段分别判断。
- S5、N5 只支持角色，不能承诺审批结果或告诉人如何申请。检查 RequestedRelation 的作用范围，仍要防止其他业务措辞出现误拒。
- 名为 final 的文件记录候选构建的真实失败。S6 四次都未交付正文，INTENT_SEMANTIC_UNAVAILABLE 与 REFLECTION_UNAVAILABLE 无法证明已识别资料缺失。仅凭回执无法区分模型服务问题与返回结构不合法。现在 FieldVocabulary 在受控手册内拦截明显个人账户观察请求，S6 走 INTENT_SCOPE，结果为 NO_EVIDENCE。未接入客户账务系统。这是有限表达覆盖，不能替代账号授权。
- 首次到交付，普通提取策略 P95 从 1771 到 915 ms，ADVANCED 从 2594 到 2900 ms。混合 P95 上升 117 ms，仍需单独研究生成长尾。这里的策略和普通或流式传输通道是两个独立维度。

## 另一批 48 题

沿用[冻结 X 题](../quality52/locked/blind52.jsonl)，同一题按原方案轮换通道，每个策略各做一次。它们参与过问题定位，属于已知回归集。X12 问申请手续，X48 问存储和如何获得资格。两者都考察能否区分资格、前提和申请路径。

|来源|RERAG 通过 / P95|ADVANCED 通过 / P95|
|---|---|---|
|[历史](../quality52/locked/blind-v525.jsonl)|46/48 · 938 ms|46/48 · 2940 ms|
|[首轮修正](x-after.jsonl)|48/48 · 909 ms|48/48 · 2630 ms|
|[候选复跑](x-final.jsonl)|48/48 · 805 ms|48/48 · 2931 ms|
|[交付](x-release.jsonl)|48/48 · 859 ms|48/48 · 2675 ms|

[run51.py](../generalization51/run51.py) 在请求时核对每项事实、引用序号、文档和版本。应拒答题要求明确的 NO_EVIDENCE，且无正文和引用。离线复算使用当时保存的 found 和 said 布尔值，不能还原未保存的原始模型输出。P95 和 P99 用升序最近秩，计时为毫秒。

## 300 题与限流

[旧记录](../quality52/locked/caller-v525.jsonl) 与[本轮记录](paced.jsonl) 各 150 普通、150 流式。两组各通过 300/300。当前批次运行在首轮修正的构建上，同一用户、3 个工作线程，预留 61 秒空窗后按 560 ms 间隔提交。批次耗时 167698 ms，不含预留窗口。最晚实际发出时间相对原计划多 172 ms。

|驱动|有退避的请求|clientMs P95|clientMs P99|末次 HTTP P99|
|---|---:|---:|---:|---:|
|历史集中提交|7|226|55137|600|
|[控制发送速度](paced.py)|0|100|587|586|

R285 从 57154 ms（含 57 秒退避）到 60 ms。这个例子用于区分等待与请求耗时。两次环境有时间、索引、构建及提交方式差异。客户端调用计时不含计划发送前的等待。没有提高服务端配额，不能用这组数证明突发吞吐或正式生产 SLA。

## 怎么重做

在仓库根目录执行。检查回放一致性不需要 API 密钥。不要开启 Python 优化模式。课程页面只使用选出的合成记录。保留原始数据，若要生成新一轮材料，请在单独的目录中保存。

~~~powershell
python -B -X utf8 evaluation/academy59/audit.py
python -B -X utf8 evaluation/academy59/report.py
python -B -X utf8 scripts/academy/anchors.py
npm --prefix rerag-admin run academy:build
npm --prefix rerag-admin run academy:test
npm --prefix rerag-admin test
node rerag-admin/academy/tests/offline.mjs
node rerag-admin/academy/tests/journey.mjs
~~~

- 需要 Node 22.13+、本机 JDK 21、已安装的管理端依赖。浏览器测试使用本机 Chrome，可用 CHROME_PATH 指定路径。先关闭本机旧的学习启动器。
- 联机浏览器测试在已配置的独立开发环境执行 node rerag-admin/academy/tests/journey.mjs --online。它启动本机 18080、18180 与可用的管理端预览，连接小主机开发依赖。只向教学库添加缺失的三份合成手册，保留已存在的编号。普通与流式 F1 使用真实接口，429 倒计时专门用浏览器模拟，完成后退出。
- 在小主机复跑需使用课程隔离实例和冻结语料。沿用[原部署脚本](../../deploy/telecom/app.sh)，启用 HOLDOUT51=confirm、HOLDOUT52=locked、LINE59=1。核对授权、文档清单和原有冻结题的版本，服务端口与 [run46.py](../mainline/run46.py) 对齐。将 run46.py、run51.py 与 lines.json、line59.py 放在单独目录。仅首次对缺少这些编号的库执行 python3 -B line59.py publish，再执行 python3 -B line59.py test。向空的新结果文件保存标准输出。X 组在冻结的 locked 目录按 [run52.py](../quality52/run52.py) blind 模式执行。paced.py 与原 latency52.py、run46.py、blind.jsonl 和冻结清单同目录运行。权限配置由教学环境提供。
- audit.py 和 report.py 默认断言页面数据与原记录一致。主动更新教学快照才加 --write。变更题目请另开数据集，避免覆盖本次前后对照。

## 交付版验证清单

|检查|结果|复查入口|
|---|---|---|
|后端 JDK 21 clean verify|common 1、service 本机 1220、boot 346，共 1567 通过|[后端构建](../../rerag-app/pom.xml)|
|数据库和搜索集成|本机暂跳过 74 项，在小主机单独运行 74 项全部通过，失败、中止和跳过均为 0|[集成入口](../../deploy/lab/Integration39.java)|
|管理端与学习中心|34 + 17 项通过，包含 20 个 Java 练习的参考解编译执行|[课程测试](../../rerag-admin/academy/tests/academy.test.mjs)|
|源码和流程|116 条历史定位、10 个新走读定位，7 个互动流程全部节点可到达|[定位核对](../../scripts/academy/anchors.py) · [走读](../../scripts/academy/walk.mjs)|
|Chrome 桌面及窄屏|1366 与 390 像素各跑离线、联机两种模式。最后一次现场 F1 普通 314 ms、流式 98 ms，均引用 line59-002 第 1 版|[端到端脚本](../../rerag-admin/academy/tests/journey.mjs)|

本地浏览器计时来自单次抽查，不能用于证明流式总耗时更短。盲答测试核对主答前隐藏参考答案、分步追问、错题在刷新后可重练。口头质量依赖自评。测试结束时关闭了专用问答容器、隔离数据库、隔离搜索容器以及本机临时进程。保持原有双实例关闭，保留正常开发依赖和三份教学手册。
