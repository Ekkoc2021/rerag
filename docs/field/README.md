# 从 RAG 后端源码到项目答辩 · 第 29–36 阶段

[先讲业务](../interview29/defense.md) · [模拟三轮连续追问](../interview29/drill.md) · [离线抽题](../interview29/index.html) · [115 个公开考点对应表](coverage.md) · [18 节源码与断点课](../backend28/README.md) · [最终验收](36.md)

你负责的是检索、证据和回答核验这段后端。遇到一条投诉，先还原用户身份、业务时点和资料版本，再找最早出错的步骤。用下面这三条路线练到能把 “为什么做、改了什么、如何证明、还不能做什么” 连起来。

|业务|从哪道问题入手|自己去改的地方|如何解释失败|
|---|---|---|---|
|客服与营业厅|[渠道同名价格](../interview29/index.html#Q006)|把[第 31 阶段](31.md)里月租引文改成另一页，再加一个相同的金额|金额正确也可能引错政策。看 T102 怎样把价格错当办理流程|
|宽带装维|[能承诺几点到场吗](../interview29/index.html#Q091)|为[第 32 阶段](32.md) K10 添加撤单修订|手册负责解释制度，派工系统负责当前状态，转人工必须有原因|
|网络运维协同|[三跳怎么防走错](../interview29/index.html#Q073)|在[第 35 阶段](35.md)连错一条线，再看 T119 少了哪份责任证据|引用真实、关系成立、所有子问都答完是不同条件|

## 按阶段读

|阶段|核心问题|证据入口|
|---|---|---|
|[29 面试课](../interview29/README.md)|150 题、240 次追问、30 个故障案例、20 张实验卡和 10 道设计题怎么练|[九题真实后端回放](../../evaluation/interview29/reports/replay29.jsonl)|
|[30 检索表示](30.md)|片段失去标题，补背景还是后池化|[48 题分数与排序](../../evaluation/field/reports/stage30.jsonl)|
|[31 生成核验](31.md)|模型答对却被误拒，压缩是否更快|[18 次真实调用](../../evaluation/field/reports/stage31.jsonl)|
|[32 业务路由](32.md)|个人订单、统计、制度分别由谁回答|[18 条授权和路由](../../evaluation/field/reports/stage32.jsonl)|
|[33 模型适配](33.md)|要不要训练，负样本如何选|[样本、权重、损失、开发集](../../evaluation/field/reports/stage33.jsonl)|
|[34 容量规划](34.md)|过滤、图索引、分区、量化各有什么损失|[近邻、耗时和执行计划](../../evaluation/field/reports/stage34.jsonl)|
|[35 视觉取证](35.md)|同样的文字为何指向不同设备|[图区域和路径](../../evaluation/field/reports/stage35.jsonl)|
|[36 留出评估](36.md)|验收为何停在 21/24，满分方案为何还要复验|[主比较回答](../../evaluation/field/reports/answers36.jsonl)|

### 使用边界

第 29 和 32 阶段直接访问试点正式问答接口。第 30、31、36 阶段使用已配置的模型接口或本地向量模型。第 32、34 阶段的 PostgreSQL 为新建临时容器。第 35 阶段复用解析镜像。合成业务资料、实验代码、真实输出和设计推演在各章分开说明。这里提供可独立复跑的学习与验证环境，在服 Java 应用与管理台保留原版本。面试讲个人贡献以自己能实际复现的部分为准。

### 不访问服务器也能做的自测

在仓库根目录使用 Python 3.10 或更高版本。以下命令仅需标准库，不读取真实模型凭据。

```powershell
python -B -X utf8 evaluation/interview29/build.py --check
python -B -X utf8 evaluation/field/audit.py
python -B -X utf8 -m unittest discover -s evaluation/field -v
```

第一条检查离线题库、题数、源码链接和九题评分。第二条用归档逐阶段复算。第三条故意塞入越权字段、重复结果、错误路径、伪造引文，验证能否发现。最后单独运行 `python -B -X utf8 evaluation/field/audit.py --gate` 检查预先设定的业务阈值，本轮仍应退出 1。原第 27 阶段的门槛另见[历史记录](../../evaluation/telecom/README.md)。

### 需要重跑时

按每章末尾的材料清单建立独立工作目录，保持脚本和 JSON 为 UTF-8、LF。CPU 镜像与模型权重只需准备一次。宿主脚本由授权管理员执行，容器内只放当前实验所需的合成资料。原始输出在主机的 records 下，拉回本地副本的 evaluation/field/reports 后复核。部分测试绑定本次历史结果，比较新版本时保留旧包，再把变化作为新观察审查。不要把密钥、订单原件或未脱敏日志放进报告。
