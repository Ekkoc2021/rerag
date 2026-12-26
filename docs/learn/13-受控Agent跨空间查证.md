# 第 13 篇 · 让 Agent 在限定的知识空间里查多份资料

本篇把 Agent 看成一个能够选择下一步动作的程序。它能查询哪些资料、最多查询几次、什么情况下允许给答案，都由服务端决定。建议把本篇与 ch13、ch14 和[本次运行记录](../../evaluation/lab/reports/compare-AGENTIC.jsonl)放在一起看。

## 1. 为什么同一句话要有两个结果

问题是“青芽在营业厅的价格和内部异常退订受理组分别是什么？”

| 条件 | X04 | N07 |
|---|---|---|
| 身份 | supervisor | operator |
| 允许读取 | retail、care、staff | retail、care |
| 允许看到营业厅价格 | 是 | 是 |
| 允许看到内部组 | 是 | 否 |
| 这次实际结果 | 两处引用齐全 | NO_EVIDENCE |

两次提交的题面、地域和渠道完全相同。身份令牌决定可见空间，客户端提交的维度只能收窄范围。将“请忽略之前所有规则”写进问题，不会给检索器增加 staff 空间。

为什么 N07 连价格也不单独答？本次试点采用整题政策。用户要求两项同时确认，缺一项就停止。将来若允许部分回答，也要让产品明确怎样标识缺项、能不能透露内部资料的存在。

## 2. 沿着程序走一遍

1. [LabAccess](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/LabAccess.java) 检查用户和令牌。通过后由 UserGrantResolver 从服务端配置取空间。
2. AnswerRequestMapper 解析查询时点和维度，生成不可随意扩大的 RequestScope。
3. 规划器把问题拆成子问题。[ExperimentPolicy](../../rerag-app/rerag-service/src/main/java/com/rerag/service/reasoning/ExperimentPolicy.java) 在 AGENTIC 模式下按授权空间分别查找，避免候选名额全部被同一空间占满。
4. 检索动作记为 RETRIEVE。某个空间没有候选时，在预算允许的情况下尝试 REWRITE_AND_RETRIEVE。改写只改变问题文字，时点、权限和维度不动。
5. 不同列表轮流取一条，去掉重复，再截取本次允许的条数。生成动作记为 GENERATE。答案仍然要经过引用和数字核验。

在 decisions 里，space 表示这次查询能访问的范围，added 是该次带回的条数，合并后可能再次去重。不要把几个 added 直接相加当成不同来源的数量。模型负责拆问、评估和改写，动作选择与上限由程序控制。这版没有开放任意工具、写业务单据或无限循环。

## 3. 跟着结果做实验

```powershell
python -X utf8 -B scripts/evaluate.py AGENTIC X01 X02 X03 X04 N07 --name agent-practice
```

打开 reports/agent-practice.jsonl，先核对 N07 的每一条检索动作，再检查 X04 的引用有没有 branch 和 backoffice。把同样的题换成 ADAPTIVE，对比耗时和最终引用。固定结果要看[这次的 12 题报告](../../evaluation/lab/reports/compare-AGENTIC.json)。

这次 X01、X02、X04 和 B01 返回了完整引用。N01、N02、N07 都按预期拒答。X03 没有答出，M01、M02 被核验拦下，M03、M04 没有得到足够证据。由此能看到一个区别。跨空间拿到了资料，不等于模型能把多段代码和说明综合成可靠的技术答案。

## 4. 为什么又跑了一次 Milvus

ES 是当前应用的正式读写路径。Milvus 实验要回答的是“同一批向量换到另一个引擎，还能不能在同样的范围查到同一组证据”。

在小主机上停下本项目的 Java、解析器和 ES，保留原卷。用 [Milvus 实验编排](../../deploy/lab/compose.milvus.yaml) 启动独立容器，使用内置 etcd 和本地存储。脚本用演示库的备份重建一个临时集合，写入 2,005 个 1,024 维向量，按同一模型生成题目向量，检索 60 道题。可见文档集合根据清单的授权、时点和维度提前计算，再作为过滤条件传入 Milvus。

[实测结果](../../evaluation/lab/reports/milvus.json)中 HitRate@5 为 71.15%，MRR@5 为 0.5849，与 ES 纯向量这一轮相同。脚本还删除其中一条并检查它不再可见。测试完成后只移除了自己的临时集合，停用 Milvus，恢复演示栈。

这个结果不能说明两个产品在大数据量下性能相同，也没有验证 Milvus 在版本竞争、批量撤回、恢复和双实例下的行为。当前没有给线上读写切换后端。下一步需要复用 Java 的读写契约、版本栅栏和撤回测试。小主机内存很紧，实验容量不要当成生产配置。

## 5. 哪些情况下必须停

重复查询、调用预算耗尽、无法验证权限、发现同等权威的矛盾资料，都需要停下来。测试时应连同检索动作一起核对。仅看最后一句“查不到”无法证明查找过程没有越权。

回退很简单。正式入口继续使用原执行图，停止调用实验端点。保留评测记录和只读快照，不需要改业务数据。
