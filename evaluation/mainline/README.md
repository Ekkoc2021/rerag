# 普通问答与 SSE 冻结评测

试点只用自编、无客户信息的合成业务。所有端到端请求都用现有 HTTP 鉴权。没有把评测题送到运营商业务台 /telecom/search。应用包不读取这里的标注或题号。

- [题库](blind.jsonl) 有 60 个不同对象，每个对象 5 个不同任务，营业厅、装维、网络运维各 100 题。180 单项、60 双项、27 三项、30 超范围、3 实时状态。数据由同一作者按模板生成，问题独立于应用和训练数据，不满足第三方双盲。统计显著性应按 60 个资料族抽样。三个工单对象复用前阶段模拟器。揭晓后全部作为回归。
- [资料](documents.jsonl) 每份四条事实，按正式文档接口发布，共 240 条。来源为 [manual.txt](manual.txt)，问题构造见 [freeze.py](freeze.py)。在 Windows 根目录运行 `python.exe -B -X utf8 evaluation/mainline/freeze.py` 可比对文件并重建摘要。运行器会检查 [冻结摘要](frozen.json)。保留 UTF-8 和 LF。
- [run46.py](run46.py) 用于小主机受保护的临时试点，依赖同目录的两份 JSONL 和 frozen.json。先执行 `sudo -n python3 -B run46.py publish 60 3`，核对 60 次成功和每份四条。执行 `sudo -n python3 -B run46.py test 300 4 > 新文件.jsonl`，奇数题 SSE FAST，偶数题 JSON。inverse 交换通道。每个请求记录 HTTP 用时、来源、覆盖字段序号、拒答类型、阶段、追踪编号。429 按服务端要求等待，耗时记录最后一次 HTTP 尝试。不得在真实客户空间执行造数。
- 判分用严格抽取口径。正例必须回答，全文包含预期原句且正确来源提供相同原句，实时题还要求含状态短语。拒答题要求 NO_EVIDENCE。正确改写可能被计错，额外不受支持的主张未必被发现。这个分数衡量出处与原句覆盖，不能当通用语义正确率。首轮不登记多主题版本的失败单独留档。每条 HTTP 路径的分母包含失败和超时。
- 根目录执行 `python.exe -B -X utf8 evaluation/mainline/audit.py baseline46.jsonl control46.jsonl`。部分抽样文件额外传 --partial。每次换 JAR 先检查运行版本、服务健康与缓存隔离，勿覆盖原始归档。
