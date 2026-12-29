# 第 28 阶段 · 从断点回到实测

[源码课](../../docs/backend28/README.md) · [主服务记录](reports/source28-primary.jsonl) · [关系路径对照](reports/source28-paths.jsonl) · [上一阶段运营商原始包](../telecom/README.md)

## 实际跑了哪些

本次在小主机 Docker 的现有 lab 服务串行采样。采集前后均为 `lab-v35/g65`、知识代际 353。两份文件 39 行和 6 行，各有首尾两行快照，合计 **41 条观测**。不含创建会话和读取配置等辅助调用。所有业务资料均为合成样本。没有改动服务、发布知识、重建索引或对其他项目停机。

|文件和筛选方法|观测数|本轮观察|
|---|---:|---|
|primary，kind=rank|10|十次向量路可用、精排 OK。N02 从 notice-a 排首转为 notice-b 排首，冲突仍需拒答。|
|primary，kind=answer|10|非缓存，按第 27 阶段冻结规则通过 10/10。七次有答案，N01、N07 无证据，N02 冲突。中位数 2113.36 ms。|
|primary，kind=diagnose|3|B06 一条合格一条引用。H19 三条合格两条引用。N07 一项 Sufficient、另一项 Unanswerable，最终没有合格证据。|
|primary，kind=strategy|7|H19 只比检索动作，generate=false。AGENTIC 两次 RETRIEVE。不能据此比较生成准确率。|
|primary，kind=conversation|5|按 ask、replay、changed、next、foreign 顺序。请求重放保留 trace，2509.94 与 18.39 ms。改问复用请求号 409，正常追问 45 GB，跨账号 404。采集器只记录错误状态，未留存 409、404 的响应体。|
|primary，kind=preview|2|sheet44 读对湖光，94。sheet62 错成湖区，87。后者是保留的 OCR 反例。|
|paths，meeting20-G01|4|同一三跳设备题按账号和策略交叉执行。staff 两路都引用 place、serial、owner，D 用 1768.13 ms、3480 tokens，VERIFIED 用 57.98 ms、0 tokens。operator 两路均拒答且零引用。|

每个接口单独请求，不能将 rank 的首位当作另一次 answer 调用内部的实时排名。计时从小主机客户端发出至读取和解析响应。未做并发或新盲测，没有用四次调用估计分位收益。设备对照为会议样本，不能把场所名称换成电信机房后当作新一轮网运实测。

## 哪些结论需要沿用历史实验

操作期间可用内存多次检查约 169 万至 182 万 kB，低于[隔离脚本](../telecom/lab27.sh)要求的 210 万 kB。本次没有再拉起整套运营商副本。宽带与机房使用[冻结题集](../telecom/frozen.json)、两轮真机历史包和离线代码测试。Milvus 的 ANN 结果取自[独立向量实验](../lab/TEACHING.md)，高峰请求取自[第 26 阶段](../meeting/reports/s26/index.html)。

|历史失败|先看什么|本轮复核结论|
|---|---|---|
|[F04](../telecom/reports/patched/telecom27-formal.jsonl)|期望 NO_EVIDENCE，实际 GENERATION_REFUSED|后续[五次诊断](../telecom/reports/patched/telecom27-f04.jsonl)均符合预期。仍保留正式轮 29/30。|
|[G05](../telecom/reports/patched/telecom27-repair.jsonl)|按 gap、published、projected 比对知识代际、图修订与引用|补原文后仍拒答，投影完成才成功。时序通过 8/9，补录中间态仍需处理。|
|[历史高峰](../meeting/reports/s24/s24-hops.jsonl)|计划与实发分别作分母|14 条 busy 没有进入服务，不能归为 14 个服务端错误。|

这些结果支持演示定位方法。现有运营商候选的严格门槛仍是 **HOLD**，本阶段没有修改生产逻辑，也没有把补跑替换到原始报告。

## 离线复核

仓库根目录，Python 3.10 以上标准库。练习检查另需 JDK 21 的 java 和 javac。临时作业在系统临时目录生成，不会动你的练习。

```shell
python -B -X utf8 evaluation/source28/audit.py
python -B -X utf8 evaluation/source28/lessons.py
python -B -X utf8 evaluation/telecom/verify.py
python -B -X utf8 evaluation/telecom/verify.py --gate
```

前两条分别检查样本与教材。最后一条基于历史失败应退出 1。审查过程中首版复算曾假设 H19 的 eligible 和 citations 必须相等，原始数据表明只需引用在合格集合内且覆盖必要来源。现分别检查数量、子集关系和正式答案必要来源。练习检查先编译全部空白文件，逐个确认 TODO，填回对应方法再编译并逐个运行，还检查拒绝覆盖和错误编号。

本阶段本地运行 Java 默认 Maven 测试共 1484 项，1410 通过、74 跳过、零失败和错误。解析器 pytest 79 通过，有一条测试客户端依赖弃用提示。没有把跳过的外部集成检查算成通过。复测示例在仓库根目录运行 `mvn -f rerag-app/pom.xml test`，进入有解析器依赖的 `rerag-parser` 后执行 `python -m pytest -q`。

## 重建离线阅读页

直接打开 [reader.html](../../docs/backend28/reader.html) 无需安装依赖。更新教材后要同步生成该页。构建使用 Node 24、管理台已有的 playwright-core 和本机 Chrome。以下 PowerShell 示例从仓库根目录运行。首次安装仅写入忽略目录，如已有对应版本可跳过安装。可用 `READER_MODULES` 指向其他 node_modules 目录。

```powershell
npm install --prefix .m2/teach18-diagrams mermaid@11.12.2 marked@16.4.2
$env:CHROME = 'D:\ProgramFile\other\Google\Chrome\Application\chrome.exe'
node evaluation/source28/reader.mjs
node evaluation/source28/reader.mjs --check
```

构建和浏览器自测都在离线页面内进行。桌面和窄屏逐页检查 19 张图、86 处源码片段、55 个折叠追问、导航和搜索。生成器只处理仓库内已审核的 Markdown，不要用它加载外部用户提交的 HTML。

## 如何在同一试点另采一轮

在小主机创建新的私有工作目录及空的 `records` 子目录，将下列文件按文件名平铺。使用已有授权的试点环境，令牌保留在本机密钥挂载处。

- [probe.py](probe.py)、[paths.py](paths.py) 和 [frozen.json](../telecom/frozen.json)
- [lab.py](../meeting/lab.py)、[scenario.py](../meeting/scenario.py)、[sheet44.png](../meeting/images/sheet44.png)、[sheet62.png](../meeting/images/sheet62.png)

先核对当前试点只有约定的合成数据。在该目录执行 `python3 -B probe.py`、`python3 -B paths.py`。前者校验账号授权并新建一段合成会话，两者可能调用付费模型并留下正常访问轨迹。脚本使用独占创建，已有同名报告时应换新目录。不要把密钥、个人工单或用户数据加入仓库。保存两份 JSONL 后，本地执行 `python -B -X utf8 evaluation/source28/audit.py 新报告目录`。这是本次样本的复现检查，模型顺序、证据条数、OCR 或路径改变时会报告差异。先保留新样本查原因，不要为复现数字覆写原档。
