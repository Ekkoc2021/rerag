# 第 40 阶段试点部署与恢复手册

[学习教程](../../../docs/learn/41-加强思考与主备切换及用量对账.md) · [完整记录和复算](../../../evaluation/lab/reports/s40/README.md) · [基础设施准备](../README.md)

## 先确认范围

以下步骤在已有 ReRAG 试点上验证。主机运行 Linux、systemd、Docker Compose v2、Bash、Node 22，操作者已有获准的 Docker 与主机管理权限。主机使用 PostgreSQL 16 Alpine 和 Nginx 镜像，应用使用已有的 Java 21 镜像。请核对主机指纹，文件按 LF 传输。不要把密钥放进 Git、命令行、聊天、运行日志或压测输出。

这是一台主机上的独立数据库演练区。`rerag-demo-pg-demo-1` 仅用作初次只读快照源。新建两个空的数据库卷，使用独立的内部网络、复制用户及随机复制口令。应用登录沿用试点既有配置。网关及应用均绑定主机回环。应用仍复用现有的检索、向量、缓存和模型服务。压测期间暂停导入、发布、重建索引和参数变更。不能把试点当成可任意写入的完全隔离租户。

| 进程 | 入口 | 资源和说明 |
|---|---|---|
| rerag40-edge-a、b | 127.0.0.1 上共用 18092 | 每只 48 MiB、只读文件系统、UID 101、无附加能力。使用 Linux 主机网络，需可信镜像 |
| rerag40-app-a、b | 127.0.0.1 的 18093、18094 | 每只 560 MiB 上限，堆 230 MiB，最多 12 条池连接 |
| rerag40-pg-a、b | 仅 rerag40-db 网络的 5432 | 每只 260 MiB，32 MiB 共享缓冲区。应用账号没有复制权限 |
| rerag40-db.timer | systemd 本地任务 | 运行受 root 保护的副本，按容器 ID 和标签验证，约两秒检查一次 |
| 第 39 阶段 | 18089 | 独立旧入口，保留作对照，连接旧库 |

**检查机器是否还能承载这些进程**。关注 `free -m`、`df -h /opt`、`cat /proc/pressure/memory`、`docker stats --no-stream` 和数据库连接数。故障演练会为重建副本创建新卷，旧卷保留。空间要能放下额外的全量副本和 WAL。测试机已有其他应用，避免启动无关栈。检查 `ss -ltn`，端口已有未知监听进程时应中止。只有同一个项目、相同配置的两个边缘进程才能共用监听端口。

## 安装一次

1. 在仓库根目录按[基础手册](../README.md)构建管理端和 Java 21 应用，运行 `node rerag-admin/tests/bundle.mjs`。把最终可执行的 Boot 包复制为 `s40.jar`。构建机用 `sha256sum s40.jar > s40.sha256` 或等效的 PowerShell 命令生成摘要，使用小写十六进制、两个空格和文件名。校验摘要应来自可信构建，不得仅凭目标机同目录的文件信任来源。
2. 在试点运维用户家目录创建权限 0700 的 `~/rerag40`。将该目录下的应用包和摘要、本文同目录的 db.sh、guard.sh、rerag40-db.service、rerag40-db.timer、deploy.sh、compose.yaml 和 edge.conf 放到同一层。不要覆盖已在运行的证据文件。测试客户端另按下节保持仓库相对路径。
3. 下面的初始化只在新环境执行一次。先检查 `/opt/rerag40`、`rerag40-db` 网络、同名容器和 systemd 单元是否已经存在。已存在的试点直接执行 `status`，禁止重复初始化。

```bash
cd ~/rerag40
sudo -n bash db.sh init
sudo -n bash db.sh status
bash guard.sh
systemctl is-active rerag40-db.timer
bash deploy.sh all
for p in 18092 18093 18094; do
  curl -fsS --max-time 4 "http://127.0.0.1:$p/actuator/health"
done
```

初始状态中 `ha40_b|streaming|sync|0` 表示 B 为同步副本且采样时没有回放积压。最后一个字段可以短暂大于零，单位是字节。判断健康还要查看连续变化。首次复制过程中导出的数据仅在主机内通过管道进入新库。`pg_basebackup -R` 在新卷创建物理备库。数据库密码及复制文件留在主机受控目录，不能把此目录作为普通报告保存。

既有双实例升级按 `bash deploy.sh a`、健康检查、`bash deploy.sh b`、健康检查的顺序。仅修改网关时运行 `bash deploy.sh edge`。两个可选参数控制课程复核输出和毫秒预算，例如 `bash deploy.sh a 1408 8000`。同步部署两只应用。快照原库与新库之间没有持续复制，回退程序与切换数据库是两个不同操作。程序回退优先部署同库兼容 JAR，切回旧库前要明确对话与账本差异如何处理。

Windows 上先关闭旧启动器，然后双击 [start-ha.cmd](../../../start-ha.cmd)。本机 18080 转发到 18092。使用[前台](http://127.0.0.1:18180/)和[运行监控](http://127.0.0.1:18181/admin/index.html#operations)。导入账单需要 OPERATE 权限。旧版入口可用 [start-cluster.cmd](../../../start-cluster.cmd) 恢复。不要同时启动两个桌面代理。

## 复测和采集

将 `deploy/lab/ha40/run.sh`、`deploy/lab/ha40/soak.sh`、`rerag-app/rerag-boot/src/main/resources/static/live.js` 放在 `~/rerag40` 下的对应相对路径。`rerag-admin/tests` 里需有 stream-client.mjs、stress-live.mjs、stream-live.mjs、bill40.mjs、outage40.mjs、crossover40.mjs。Node 脚本只在主机内接收特定测试身份。浏览器实际打包的协议解析器与试验脚本版本应一致。所有普通测试文件名需为新的小写字母、数字或短横线组合。

```bash
cd ~/rerag40
umask 077
bash deploy/lab/ha40/run.sh max trial-max.jsonl
bash deploy/lab/ha40/run.sh burst trial-burst.jsonl
bash deploy/lab/ha40/run.sh stream-live trial-contract.jsonl
bash deploy/lab/ha40/run.sh bill40 trial-bill.jsonl --summary
# 需要旧版 18089 也处于可用状态，先后顺序按题目轮换
bash deploy/lab/ha40/run.sh crossover40 trial-pairs.jsonl
```

**一小时运行**。确保模型预算允许，清空其他压测流量，等待分钟配额刷新。正常节奏为每 15 秒 12 个请求，共 240 批，预热另计。按一次性单元运行，断开 SSH 后任务仍由小主机监督。观察日志只需要汇总，不要回传主机私有日志。

```bash
bash deploy/lab/ha40/run.sh bill40 trial-pre.jsonl --summary
sudo -n systemd-run --unit=rerag40-trial --uid="$(id -un)" --working-directory="$PWD" \
  --property=RuntimeMaxSec=4200 /bin/bash deploy/lab/ha40/soak.sh trial-hour
systemctl show rerag40-trial -p ActiveState -p Result
wc -l trial-hour.jsonl trial-hour.csv
tail -1 trial-hour.csv
# 客户端写 end 帧后等待最后一次资源采集与版本核对
sudo -n journalctl -u rerag40-trial --no-pager | grep SOAK_OK
bash deploy/lab/ha40/run.sh bill40 trial-post.jsonl --summary
```

中途出现持续内存压力、其他业务受影响、磁盘或配额不足时，停止**本次**单元，例如 `sudo systemctl stop rerag40-trial`。保留不完整文件和结束原因，另起新文件重测。没有结束记录的请求文件不得计为完整的稳定性试验。不要在一小时窗口内执行下面的演练和夹具测试。

## 真实故障演练

在独占窗口核对六只容器的名称、标签、同步复制、应用摘要和系统时间，确认 `rerag40-db.timer` 正常。源数据库不参与故障注入。演练会停止入口 A 和**当前主容器**，有短暂不可用及模型调用成本，只有试点允许使用下列参数。

```bash
cd ~/rerag40
sudo -n bash db.sh status
systemctl is-active rerag40-db.timer
bash deploy/lab/ha40/run.sh outage40 trial-failover.jsonl --pilot-only
sudo -n journalctl -u rerag40-db.service --no-pager | grep -E 'FENCED|PROMOTED|SYNCHRONOUS' | tail -6
sudo -n bash db.sh status
```

请逐个确认旧主已隔离、新主可写、同请求重放无多余消息、能新增对话、复制已重建。第二次测试会反向切回。脚本只负责制造故障和观察，不执行提主。若演练客户端中断，核对 `rerag40-edge-a` 的标签和 ID，必要时仅恢复该网关。不能启动旧数据卷为第二个可写主库。

| 现象 | 优先检查与恢复条件 |
|---|---|
| 只有一台网关收到请求 | 用多条独立 TCP 连接观察 X-Rerag-Gateway，复用单连接不会均衡。检查两台的进程、UID、端口和只读配置 |
| 后端出现 503 | 检查数据库角色及连接池失效连接。尊重 Retry-After，查询会话确认写入结果。没有请求编号的写操作禁止直接重放 |
| 复制落后或暂停 | 检查接收位置、回放位置、磁盘和日志。不能证明旧主已停时不提主 |
| 看护失败或两只数据库均停止 | 停止试点流量，暂停 timer，保留两卷及日志。由数据库管理员核对系统标识、时间线、最后提交和 `/opt/rerag40/state`。确认唯一权威数据源后再恢复，重建同步副本并验证后才重新开放。整机重启后同样要检查，数据库容器刻意禁用了自行重启 |
| 提主后克隆失败 | 先隔离旧卷，确认新主是唯一写入端，限制写流量，核对可用空间和复制认证。使用新主的完整备份重建，禁止用原库旧快照覆盖新写入 |

## 账单联调与回收

`GET /api/v1/answers/reconciliation` 返回本租户内部汇总、外部匹配状态、按币种原值合计和最近 20 个异常。`POST` 导入一批 1 至 200 行标准化 JSON，使用同一试点的授权请求头。浏览器文件上限 128 KiB。先在供应商侧按租户拆分并确认请求编号与调用返回值相同。仅有按日总价无法精确对应每个请求。模型名按供应商回执原值填写，已结算金额原样保留。负数冲销或多行拆分账单需在上游处理成单条净额，当前导入器不支持覆盖修订。

```json
{"reference":"vendor-2026-12-30","lines":[
  {"id":"example-request","model":"example-model","input":100,"output":30,"reasoning":20,"currency":"CNY","amount":0.0012}
]}
```

示例编号和金额为虚构。试点独占时执行 `bash deploy/lab/ha40/run.sh bill40 trial-import.jsonl --fixture`。脚本抽取两条实际回执，在内存中构造一致、差一 token 和无本地请求三个测试行，故意提交一份冲突批次，最终仅清理本次随机 reference。它对试点库有测试级别的维护权限，禁止在生产执行。正式账单只能经授权接口追加。无法核实的记录保留差异，禁止用估算数填平。

退出试点时先关桌面代理与一次性压测，停用 `rerag40-db.timer`，核对标签后先停两台入口、再停两台应用，最后由数据库管理员确认复制追平，先关闭主库再关备库。只停止本阶段的资源，不要对共享的 `rerag-demo` 执行 `compose down`。磁盘回收时按卷 ID 确认归属和保留要求，完整备份与恢复验证在前。
