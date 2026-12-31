# 运营商专题评测规则（在第 42 阶段冻结）

- 语料来自第 30、36 阶段各 6 页和新编 G、H、J 共 6 页。全是可供课程账号使用的合成案例，每页 3 条可引用的原文。生成背景、测试问题、答案标注分别存放。读取合成资料无需业务生产权限。
- 训练只取 A、B、C 这 6 页的原问题和标注。老 D、E、F 题属于回归。新 [frozen.json](frozen.json) 只有 24 个问题，按页隔离，每个条线 8 道，题中显式提供场景。G、H、J 的原文可被检索，问题和答案不放进运行包、背景生成器或训练器。作者同源、语料小，不是第三方双盲。
- 比较统一使用每场景 18 条候选和 Top 3。每题标注集合全部出现才计一次通过。观察首位和完整性，不将所有三条都当做正确。新方案达到至少 23/24，且任一条线不能低于原第 42 阶段 MMR，才具备下一步放量资格。未通过时保留为对照，默认不替换原排序器。揭晓后重跑只算回归。后续答案校验和跨源题另起分母。
- 根目录执行 `python -B -X utf8 evaluation/telecom42/audit.py` 复核历史结果。小主机重放用 [replay.py](replay.py)，依赖独立验证端口 18095、原试点账号文件和同目录的 field 题库，仅限授权维护者。对照接口只接受场景和问题，服务端从发布包构造候选。请勿复制账号或外传真实问题。
## 43 · 排序训练与验收

训练机在第 42 阶段 worker 目录中准备 [train.sh](train.sh)、[train.py](train.py)、上版 pages.json 和 [school.json](../field/school.json)、[school.labels.json](../field/school.labels.json)。运行 bash train.sh。只选择 A1–C2 的 24 题，挂载受限文件而非整个工作区。保留 current-training 下的 [挖掘日志](mining.json)和[权重](../../rerag-app/rerag-boot/src/main/resources/telecom/ranker.json)。发布前按新 JAR 重新构建。小主机分别用 replay.py frozen 与 replay.py unseen 重放两组，保留全部排序。仓库根执行 `python -B -X utf8 evaluation/telecom42/gate43.py --gate`，校对冻结输入并复算是否可以继续对照。
## 44 · 逐项核验

小主机在 replay.py、两组题及标签同目录，以已有验证服务和授权身份运行 `sudo -n python3 -B proof.py > 新文件.jsonl`。会额外请求三次模型。只用合成手册，不要覆盖三份历史记录。仓库根运行 `python -B -X utf8 evaluation/telecom42/audit44.py` 核对最终 75 条。分别加 `--first` 和 `--verbatim` 可复算两轮失败。检查最终出处集合、草稿拒绝和澄清，单报可波动的模型结果。
