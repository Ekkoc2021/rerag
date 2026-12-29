# 第十八阶段 · 教学实验记录

[18 个专题](../../docs/rag-lab/README.md) · [STAR 练习](../../docs/rag-lab/STAR.md) · [采集脚本](../../scripts/teach18.py) · [复算脚本](../../scripts/replay18.py) · [数据完整性测试](../../scripts/test_replay18.py)

本轮在小主机的真实试点服务上比较已有检索阶段、查询扩展和七种策略。未更换线上模型、修改默认策略或发布新索引。下面把同期配对、不同请求的对照和历史版本实验分别列出。保留所有零命中、失败与回退记录。读到“通过”时请先看对应的判分对象。

## 1　样本与复现条件

|项目|记录|
|---|---|
|版本|lab-v25，前后均为 epoch 70，重排窗口 30|
|JAR SHA-256|`ba433a7145d26eb3d15b71e2aa5e01ebe408bb5e18953e52910031976a0e368f`|
|配置 SHA-256|`3edbdd88c4db3f99c3c36b43efbbc5f979d9f1563c5ede15658abb13575df348`|
|[首轮 paired.jsonl](reports/s18/paired.jsonl)|2026-12-29 00:46:56–00:48:50 UTC，70 次排名、16 次预览、13 次正式问答|
|[复测 followup.jsonl](reports/s18/followup.jsonl)|同日 00:50:22–00:51:25 UTC，12 次交替预览、14 次策略生成|
|请求路径|主机本地 18080，经已授权的试点账号访问 `/api/v1`。两次采集各在开头和结尾读取质量快照，快照查询未算入 125 次业务请求|
|计时|客户端单调时钟，串行请求，每次间隔约 400 ms。计时含请求、后端处理及客户端读取和摘录，不含间隔。不是并发压测|
|留档|125 条不同 trace，传输或采集错误 0。保留题号、配置、排名文档、严格匹配位置、动作、结果、耗时等，不写入令牌、问题原文、模型草稿、回答或引用全文|

题目来自 [60 题开发集](cases.jsonl)、[H 组](holdout-v1.jsonl)的 H02、H14、H16、H22，以及 [J 组](holdout-v2.jsonl)的 J12、J14、J15、J19、J21、J23。后十题用于诊断，已经揭晓。没有新盲测结论。授权范围映射到试点身份，请求体仅包含 question、dimensions、asOf。标准答案不送进被测接口。

## 2　同一请求内的四路对照

`POST /lab/rank` 返回各路候选。按前五中“目标文档 ID、版本 1、标注原文连续子串”严格匹配，重复命中只记该目标首次位置。59 道应答题计分，11 道应拒题不进入分母。负例可能检索到附近材料，单凭检索非空不能判定越权。70 次向量路径均可用。重排状态 66 次 OK、4 次 EMPTY。

|排序阶段|至少一份命中|必要资料全齐|MRR@5|逐题覆盖率均值|
|---|---:|---:|---:|---:|
|词法 lexical|33/59|31/59|0.4751|0.5424|
|向量 dense|42/59|40/59|0.5862|0.6949|
|融合 fused|41/59|39/59|0.5723|0.6780|
|重排 ranked|52/59|51/59|0.8107|0.8729|

MRR 按每题第一个命中名次的倒数求均值，没命中记零。覆盖率先算该题命中目标数除以必要目标数，再对题取平均。相较融合，重排净多命中 11 题，约 18.64 个百分点。全齐多 12 题。两个阶段来自同次诊断，不能称为应用上线前后成功率提升。

- 新增命中 C02、C03、C04、C05、C06、C07、K04、K08、K16、K19、K22、K23。C03 的 ch05 在向量第 2，融合前五缺失，重排到第 1。重排输入窗口大于前五。
- 丢失 K09。目标 ch03 在词法第 2、融合第 3，重排后未入前五。日志不足以还原每个候选的重排分数。
- 重排仍未命中 C01、H02、K02、K09、K14、M01、M03。H02 有人工补录的等价原文，本脚本按原始严格标签计分。它与质量平台规则不同。
- X04 的 backoffice、branch 从融合第 1、3 到重排第 1、2。J19 的 pilot-access、pilot-room 从词法第 1、4 到重排第 1、2。

## 3　上一轮值得重做的查询扩展

`POST /lab/experiment` 使用 ADVANCED 与 `generate=false`。不生成最终答案，扩展仍可能调用模型。首轮四道题各测 NONE、REWRITE、MULTI_QUERY、HYDE。K15 始终 ch07 第 2，X04 始终 backoffice 第 1、branch 第 3，M01 都漏。K09 只有 MULTI_QUERY 把 ch03 带回第 3。

对 K09 和 M01 再做三轮，顺序为扩展优先、原问优先、扩展优先。表中四轮包含首轮探索。中位数取中间两个耗时的平均。首轮命中位置没有在后三轮复现。

|问题|设置|四次耗时 ms，按执行顺序|命中|中位数 ms|
|---|---|---|---:|---:|
|K09|NONE|410.29、375.39、426.94、407.32|0/4|408.805|
|K09|MULTI_QUERY|1844.04、2090.11、1952.76、1868.82|1/4|1910.790|
|M01|NONE|423.48、441.65、426.53、405.88|0/4|425.005|
|M01|MULTI_QUERY|1978.28、1638.75、1951.12、1819.55|0/4|1885.335|

这两题是按失败表现挑出的，样本少，受模型波动、依赖负载与先后次序影响。本轮没有证据支持默认打开多问法。下一轮应保留预算相同的独立问题，分开统计变体有效性、候选覆盖和最终引用。

## 4　问答与策略生成另算

**正式问答**　`POST /answers` 指定 `course-guide@1`。13 次均未命中答案缓存，无降级。10 次 ANSWER_READY，H22、J21、J23 按预期 NO_EVIDENCE。X04、H16、J14、J15 的引文检测到表格说明。H02 返回两处 ch02。正式问答可拆问或补查，不能用首次前五覆盖直接推算答案质量。本轮只留状态和来源，未给回答逐句打语义分。

**策略对照**　`POST /lab/experiment` 使用 `generate=true`、扩展 NONE。每个格子仅一次，以下是毫秒，不是 P95。星号为核验拒答，其余均返回答案，无降级。策略、路由、检索和生成共同变化，不从单次耗时推断优劣。

|问题|NAIVE|ADVANCED|RERAG|SELF_RAG|CRAG|ADAPTIVE|AGENTIC|
|---|---:|---:|---:|---:|---:|---:|---:|
|K09|2322.44＊|2055.00|2096.38|2499.12|2422.29|2792.36|2500.89|
|X04|1549.05|2144.53|2650.40|3399.16|4855.32|3964.57|3565.50|

K09 在 NAIVE 路径已有 GENERATE，返回 VERIFICATION_FAILED，确认了失败所在阶段。其余六条路径返回 ch03。X04 七种策略都有两份来源，ADAPTIVE 选择 ROUTE_AGENT。CRAG 的最后一次评级为 LOW，不能抹掉之前已经找到的证据。详细动作见复测文件中的 steps。

## 5　怎样复算与重采

在项目根目录，Python 3.10+ 标准库即可。只读回放会校验首尾版本、题目顺序、题号、标签目标、排名位置和 trace 唯一性。归档未含全文，无法从文档 ID 重新生成匹配标签，文字包含关系是在采集时计算的。

```powershell
python -X utf8 -B scripts/test_replay18.py
python -X utf8 -B scripts/replay18.py all
```

可把 all 换成 rank、preview、strategy、answer、history 或 latency。后两项读历史归档。采集新数据时使用独立目录。下面是已有试点拓扑下的复现步骤，会产生调用费用和服务器追踪记录。不要把标注文件放入公共目录。

1. 本机在仓库根目录用 PowerShell 生成只供实验用的题卡。需要同版题集和权限映射。这里显式使用无 BOM 的 UTF-8。

```powershell
$fixture = python -X utf8 -B scripts/teach18.py --prepare
if ($LASTEXITCODE -ne 0) { throw 'fixture failed' }
$dir = New-Item -ItemType Directory -Path (Join-Path $env:TEMP ([guid]::NewGuid().ToString()))
[IO.File]::WriteAllText((Join-Path $dir.FullName 'fixture.json'), $fixture, [Text.UTF8Encoding]::new($false))
$dir.FullName
```

2. 在受信任的小主机新建私有工作目录，传入 `fixture.json` 和 `scripts/teach18.py`。使用已有权限可读 `/etc/rerag/demo/lab.users` 的试点执行身份。账号令牌只在主机本地读取。以 Bash 运行下列命令，任一失败保留部分输出，不覆盖原始档案。遇到 429 或连续三次错误采集器会停止。

```bash
umask 077
set -C
python3 -u teach18.py --run < fixture.json > paired.jsonl &&
python3 -u teach18.py --repeat < fixture.json > followup.jsonl
```

3. 将这两份 JSONL 取回本机独立目录。在根目录执行 `python -X utf8 -B scripts/replay18.py all --folder <新目录>`，替换含尖括号的路径。重新运行不会保证同样的时延、缓存状态、模型路由或语义结果。保留两份新文件和版本记录，再按题比较。

## 6　Milvus 独立实验与失败档案

[第 04 课](../../docs/rag-lab/04.md)用[独立采集器](../../scripts/ann18.py)在小主机 Docker 的 Milvus v2.5.5 上建立临时集合。使用种子 1804 生成 4096 个 32 维归一化随机向量和 24 个独立查询。没有读取现有集合或业务原文。每个集合名都带新 UUID，只清理本次创建成功的集合。四次运行共七份集合，均记录删除后不存在。合成试验与前面的 125 次应用请求分开统计。

|执行记录|现场观察|用途|
|---|---|---|
|[ann-trial](reports/s18/ann-trial.jsonl)|未主动 flush。60 次轮询内已加载但 indexedRows=0，主动停止并清理|负例，无有效查询|
|[ann-flush](reports/s18/ann-flush.jsonl)|主动 flush，建索引后立即请求加载，等状态再搜索。Strong。HNSW 最窄档三轮为 173、117、117，IVF 最窄档为 133、52、52，每轮分母 240|发现预热与加载顺序异常，保留 432 条，不用于推荐参数|
|[ann-bounded](reports/s18/ann-bounded.jsonl)|同样提前请求加载。Bounded 下小窗口也全中|保留 432 条异常高分。切换一致性时也重建了集合，两轮之间不能直接做因果推断|
|[ann-index-first](reports/s18/ann-index-first.jsonl)|明确记录索引类型、已建 4096 条、发起加载、加载成功，再逐档预热。Bounded|正式教学对照 432 条，另有 24 条同集合一致性配对|

正式组每种索引每档均有 24×3=72 次请求。三档顺序轮换，K=10，COSINE。HNSW 使用 M=8 与 efConstruction=64。IVF_FLAT 使用 nlist=64。每次的 exact、found、hits、ms 可以回算，P95 取排序第 69 个值。索引请求到确认可用含轮询和加载约 6.05 秒，不是纯建索引时间。

|算法|查询宽度|命中/720|三轮分别命中/240|中位数 ms|P95 ms|
|---|---:|---:|---|---:|---:|
|HNSW|10|351|117、117、117|1.815|2.485|
|HNSW|32|615|205、205、205|1.815|2.445|
|HNSW|128|714|238、238、238|1.942|2.625|
|IVF_FLAT|1|156|52、52、52|1.812|3.231|
|IVF_FLAT|8|456|152、152、152|1.793|3.148|
|IVF_FLAT|64|720|240、240、240|1.945|3.398|

同一已加载集合上，分别固定最窄档和查询 2、6、19，按 Strong、Bounded、Bounded、Strong 交替测。六组返回的近邻 ID 顺序相同。两种设置各 12 次，中位数分别 394.013 ms 和 3.175 ms。该数值包含服务等待及 REST 往返，未采集内部等待分解。静态小集合不能代表真实文本、并发写入、删除可见性或线上问答耗时。未改变试点服务配置。

**离线复核**　执行 `python -X utf8 -B scripts/check_ann18.py`。[核对脚本](../../scripts/check_ann18.py) 比较三份完整记录的输入摘要，重新构造向量，全量计算精确邻居并逐条核对。Windows 本地浮点序列化摘要和 Linux 主机不同，因此默认提示差异，仍须全部精确前十 ID 顺序一致。本机已通过逐条核对。相同 Python 环境可加 `--strict-digest` 强制原始字节也一致。

**在独立试点重做**　将 `scripts/ann18.py` 放到有权限的实验主机私有工作目录。确认可用空间和隔离策略，使用现有 Docker 试点的 vector 容器内网地址。以下为 Bash 命令。新运行只复现最后一种就绪顺序。脚本不需要模型密钥，默认使用本次正式组的 Bounded。它创建并回收自己的集合，异常停机时按 creating 与 removed 的差集逐一核实归属。

```bash
umask 077
set -C
addr=$(sudo -n docker inspect -f "{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}" rerag-demo-vector-1)
python3 -u ann18.py "$addr" > ann-new.jsonl
```

在本机仓库下执行 `python -X utf8 -B scripts/check_ann18.py <新文件路径>`。向量固定，近似索引重建后的图、时延及排名可能略有不同。

## 7　历史实验与本次验证范围

|实验|出处和边界|
|---|---|
|候选 14 到 30|[专题 09](../../docs/rag-lab/09.md)，52 道应答题，40 到 43 命中。与本轮 59 题不可直接相减|
|七道历史错题|[阶段 15](OPTIMIZATION.md)，完整任务 53/60 到 60/60，含退步版本|
|跨业务回归和裁判|[阶段 17](GENERALIZATION.md)，首次 J 组 18/24，v25 的 J、H 各 23/24。保留 J12、H02 和开发集 X04 失败|
|长时间压测|[点位和交互图](reports/s17/soak.html)，lab-v23 的 1352 次实发。这里只复算，未重新压测或测量 v25 容量|

本次还在本机用 JDK 21 运行 [Java 教学示例](../../docs/rag-lab/TinyRag.java)，定向执行 17 个 Java 测试类共 310 项，解析器 72 项，复算阶段 17 的 12 份结果。旧解析器虚拟环境指向已不存在的解释器，改用独立的锁定依赖环境验证。语料检查在有授权教材的工作区得到 14 章 1992 片、早期 7 份合成资料 13 片，原开发集 52 道应答题均能找到标注原文。该检查不统计后来加入的会议室资料。

[图册构建脚本](../../scripts/render18.cjs) 使用管理端已安装的 playwright-core 与独立 Mermaid 11.12.2 浏览器包。需要重建时，在根目录运行 `node scripts/render18.cjs "<Chrome 可执行文件>" "<mermaid.min.js 路径>"`。脚本直接渲染 18 课的 36 个图，并检查 1440 与 390 像素宽度的页面切换。日常打开[离线图册](../../docs/rag-lab/atlas.html)不需要这些依赖。
