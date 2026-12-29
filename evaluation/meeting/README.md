# 会议业务试点的复现方法

[从第 29 篇开始](../../docs/learn/29-从会议咨询到故障交接.md) · [冻结清单](suite.jsonl) · [故障原图](images/sheet62.png)

## 先离线看结果

[本地打开逐题复盘页](reports/s25/index.html)。从根目录运行 `python -B -X utf8 evaluation/meeting/brief.py` 可从报告重新构建。页面不发起在线推理，所有引用文档编号与答复都来自仓库归档。

从项目根目录运行，分析脚本使用 Python 3.10 以上的标准库。使用普通模式运行，保留一致性断言。应用代码在 Java 后端和 Vue 管理台。这里的脚本只负责实验。

```powershell
python -B -X utf8 -m unittest discover -s evaluation/meeting
python -B -X utf8 evaluation/meeting/verify.py
python -B -X utf8 evaluation/meeting/report.py evaluation/meeting/reports/s20/s20-baseline.jsonl
python -B -X utf8 evaluation/meeting/paired.py evaluation/meeting/reports/s21/s21-1.jsonl evaluation/meeting/reports/s21/s21-2.jsonl
python -B -X utf8 evaluation/meeting/report24.py
```

`report.py` 验证计划数、重复记录和首尾快照。`report24.py` 另外检查清单摘要、覆盖的题号和组别、每道题用到的候选及文档权限。`complete` 统计目标文档齐全的次数。`correct` 还要求事实词、版本、扫描页锚点或正确拒答。脚本不能判断每个数字对应的主体是否正确，须另做复核。

## 要重跑时先准备独立环境

按[试点手册](../../deploy/lab/README.md)启动带 lab 配置的 Docker 服务，使用测试用户与合成资料。当前共享小主机已经装好，以下步骤包含写入、建图、模型调用和压测，不要对已初始化的同一命名空间重复播种。HTTP 客户端只访问小主机回环地址，从宿主机已有凭证文件读取令牌，报告不保存请求头。

1. 复制本目录的 Python 文件、清单和 images 中的三个 PNG 到主机同一新工作目录。创建空的 `records` 子目录，文件以独占模式创建。需要重绘图片时可在有 Pillow 与相应中文字体的 Windows 上运行 `fixtures.py`。换字体可能影响识别结果。
2. `python3 -B seed.py scan44.png sheet44.png` 核对角色、OCR 后写入首批 16 份资料。企业管理平台打开会议服务，正式问答使用会议维度与示例时点。`python3 -B measure.py my-baseline` 跑 30 题两组。`python3 -B trials.py my-trials` 测对照。历史版本的回执只在原版本、模型与当时知识快照下成立。
3. `python3 -B assets.py` 要求空台账。`python3 -B orders.py` 依赖前一步的两台设备和版本，写入隔离工单再发布已复核的经验。浏览器回归另见 [meeting.mjs](../../rerag-admin/tests/meeting.mjs)，会实际提交并关闭一张试点单。
4. `python3 -B scale.py` 只在九个扩展命名空间都空时运行，写入 99 份资料再启动 900 次推理。导入遇限流时检查最后一条已完成记录。只有确认某份关系资料已写入、尚未构图，前缀和版本都正确时，才可用园区序号和该文档 ID 作为两个参数从构图恢复。其他中断保留原日志，勿猜测状态。
5. `quality_run.py` 单独驱动质量平台与语义裁判。`boundaries.py` 检查旧课程、换人和非法台账变更。`deadline.py` 需要 Docker 和额外内存，临时副本仅绑定回环 18089，结束后关闭。`pressure.py` 只能在对照结束后运行，会在新维度发布一份扫描件并同步向量。
6. 在独立的工作副本按阶段把本次 `records` 对应输出归档到各自目录。需要对比历史结果时保留原副本，不用新结果覆盖旧基线。模型与数据版本、限流和机器负载都会影响复测。
