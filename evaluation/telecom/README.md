# 运营商业务验收与面试练习

[学习入口](../../docs/learn/36-运营商坐席与装维协同实战.md) · [练习页](reports/index.html) · [冻结资料](frozen.json) · [历史包](reports/) · [监控修复候选包](reports/patched/)

## 不接触服务器也能验证

从仓库根目录运行，Python 3.10 以上标准库即可。离线 HTML 不发网络请求，浏览器自动化需要管理台开发依赖及 Chrome。

```powershell
python -B -X utf8 evaluation/telecom/verify.py
python -B -X utf8 -m unittest discover -s evaluation/telecom
python -B -X utf8 evaluation/telecom/practice.py
node rerag-admin/tests/telecom-report.mjs
```

`verify.py` 检查材料和题目与源码是否一致、套件摘要、部署包、首尾快照、请求顺序、授权、时效、轨迹与引用，然后分组打印。普通模式检查归档可复算。执行 `python -B -X utf8 evaluation/telecom/verify.py --gate` 还要求候选包的正式题、两轮对照和资料变更实验全部符合预期。本次预期退出 1，显示 HOLD。回归测试特意断言这两个偏差被保留，不能把单测通过误读成业务全部通过。

| 操作 | 校验内容 | 首轮 | 候选包 |
| --- | --- | ---: | ---: |
| seed | 7 份仓库资料、8 份新增合成资料 | 15 份 | 15 份 |
| formal | B01–08、N01–08、H19、H23、F01–06、G01–06 | 30/30 | 29/30 |
| paired、reverse | 同 6 题各两组，反序再跑一次 | 24/24 | 24/24 |
| repair | 3 个状态各查 G05、G06、G02 | 9/9 | 8/9 |
| paths、repair-paths | 对接上述正式和补录请求的数据库回执 | 39 条 | 39 条 |
| monitor | 无独立向量库的巡检与状态页 | 500、0 行 | 200、1 行 |
| f04 | 独立诊断，补录完成后原问题再跑 5 次 | 未执行 | 5 次均无证据 |

两个包的主流程、对照、补录一共 126 次 HTTP 问答或实验请求，另有 5 次诊断。**只有 30 道固定业务题**。接口调用和模型调用分开统计，不能把重复请求当成独立盲测。组合顺序和结论见[情境复盘](../../docs/telecom/01-从资费咨询到机房协同.md)。

## 怎样读原始记录

- [cases.py](cases.py) 从 [corpus](../lab/corpus/)、[cases.jsonl](../lab/cases.jsonl)、[holdout-v1.jsonl](../lab/holdout-v1.jsonl) 取材。只使用合成信息。上一阶段的 G01 与本轮同编号题的语义不同，必须带目录定位。修改样本请另建实验目录，勿用改后的标准覆盖本轮。原有题换成这里的输出评分后，不能直接比较跨阶段总分。
- [live.py](live.py) 只发问题、时间、维度，用 [lab.py](../meeting/lab.py) 从主机本地读取试点账号。应用按认证身份解析空间。归档保留合成引文、内部试点 trace、耗时和决策名。没有外部订单号或原始请求头。
- 有效回答要求目标词、引用文档集合、文档版本 1、原文片段、行锚、引用编号符合规则。负例要求拒答码一致且不带答案和引文。仅检查出现“电子”这样的词不能证明否定方向，须人工读 B06。该评分没有语义裁判，也不能证明一个答案里的全部主张都正确。
- G05 只有在 repair 加入新型号之后才改为期望三条引用。这个新增事实单独写在 [变更记录](reports/telecom27-repair.jsonl)，没有回填原始题。审计按 UUID 过滤连接两个数据库表，不导出业务库内容。
- 延迟为客户端毫秒数。中位数取中间值，P95 用向上取整的顺序统计量。未排除拒答。对照成本只用受控接口返回的对话调用数和 Token。每包内同一批业务题按一个固定知识快照执行。补录期间代次按实验步骤变动。
- [候选包的 F04](reports/patched/telecom27-formal.jsonl) 生成器拒绝回答，[五次诊断](reports/patched/telecom27-f04.jsonl)均回到无证据拒答。另一个差异来自[中间状态的 G05](reports/patched/telecom27-repair.jsonl)。两者都没有被删除。两个版本只改监控读取方式，不能据单次结果推断它导致了语义差异。

## 在已授权的试点小主机复现

以下脚本只用于该仓库的隔离实验。需要现有 [lab 部署](../../deploy/lab/README.md)和 Docker 权限。主机原有服务名、镜像、网络、模板、解析服务、合成账号和模型设置必须可用。查询会调用已有模型。不要在生产主机或共享客户库运行。

1. 在开发机打包前先完成管理台构建和 Maven 测试。当前 [部署包验证](../meeting/reports/s26/validation.json) 记录旧包摘要。候选 JAR 由本阶段源码构建，摘要见[巡检回执](reports/telecom27-monitor-fixed.jsonl)。即使源码相同，重新打包的时间戳也可能改变摘要。始终核对你实际传输的文件。
2. 在试点主机新建独立工作目录，把本目录 `lab27.sh`、`live.py`、`monitor.py`、`repeat.py`、`frozen.json` 与 `evaluation/meeting/lab.py` 放在同一层。需要复现对照时另放候选 JAR。脚本依赖已验证的本机 compose 配置并要求空闲 18089，启动前检测约 2 GiB 可用内存。记录使用独占模式创建，不覆盖同名文件。
3. 在该目录分别运行下面两段。第一段默认使用主机现有包。要重建历史故障，须使用对应历史包。若主机已升级，可像第二段一样显式传入已核验的历史 JAR 与摘要。

```bash
set -eu
mkdir records
bash lab27.sh start
trap 'bash lab27.sh stop' EXIT
python3 -B monitor.py without
for phase in seed formal paired reverse paths repair repair-paths
do
  python3 -B live.py "$phase"
done
bash lab27.sh stop
trap - EXIT
```

```bash
set -eu
# CANDIDATE_JAR 和 EXPECTED_SHA256 分别使用实际文件路径与开发机核对过的摘要
mkdir -p patched/records
bash lab27.sh start "$CANDIDATE_JAR" "$EXPECTED_SHA256"
trap 'bash lab27.sh stop' EXIT
python3 -B monitor.py fixed
(
  cd patched
  for phase in seed formal paired reverse paths repair repair-paths
  do
    python3 -B ../live.py "$phase"
  done
  python3 -B ../repeat.py
)
bash lab27.sh stop
trap - EXIT
```

4. 实验容器名称、会话标识与挂载路径均单独检查。临时 ES、Redis、PG 使用新口令，应用副本沿用试点模型和身份配置，仅被测数据存储隔离。停止脚本只停止匹配标识的容器并清理本次所建临时文件，保留 records。如果脚本被打断，先核对会话，执行同一脚本的 stop。主机试点的版本和代次应保持不变。
5. 新结果保存到实验副本的 `reports`，把主机 `patched/records` 里的文件放入该副本 `reports/patched`。不要覆盖仓库这次的证据。先运行 verify，再生成练习页。原归档测试固定了本次发现的偏差，不适合作为新版本的评分规则。

## 验证与审查结果

Java 主构建共 1,484 项，先执行 1,410 项。独立 PG 16 和 ES 8.19.14 容器补跑 74 项，均通过。新增两项状态测试验证可选组件开关。管理台原有 23 项测试、生产构建及 26 个打包资源检查通过。离线 Chrome 测试使用 1440 和 390 两种宽度，遍历全部 30 题并检查折叠、原文、偏差跳转及外部请求。独立练习页不改变线上管理台。

审查中修正了只查 lab_run 导致漏掉 24 条基线记录的问题。无独立向量库的状态接口和质量巡检已在隔离包验证。正式题 F04 和资料补录的中间状态 G05 仍保留为待复核项，主试点未被替换。
