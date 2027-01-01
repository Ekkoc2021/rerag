# 可选附录 · Kafka 本机环境

阅读[消息模型](73.md)不需要准备环境。下文仅供希望复现历史记录的读者使用。

## 准备一次，后续断网也可以运行

本机需 JDK 21、Node 22.13+、Kafka 3.9.1 的 Scala 2.13 二进制包。Windows 当前开发机使用项目忽略目录 .m2/classroom/kafka_2.13-3.9.1。其他机器可以在仓库根目录用下面命令准备。官方包下载较慢时也可以自行准备同版发行包，RERAG_KAFKA_HOME 指向包含 libs 的目录。仅供本机隔离实验。

```powershell
$pkg='kafka_2.13-3.9.1.tgz'
$base='https://archive.apache.org/dist/kafka/3.9.1'
New-Item -ItemType Directory -Force .m2/classroom | Out-Null
curl.exe -fL "$base/$pkg" -o ".m2/classroom/$pkg"
curl.exe -fL "$base/$pkg.sha512" -o ".m2/classroom/$pkg.sha512"
$hash=(Get-FileHash ".m2/classroom/$pkg" -Algorithm SHA512).Hash
if (((Get-Content ".m2/classroom/$pkg.sha512" -Raw) -replace '\s','') -notmatch $hash) { throw '摘要不符' }
tar.exe -xzf ".m2/classroom/$pkg" -C .m2/classroom
node scripts/field78/kafka.mjs 01
```

## 在本机如何运行

运行编号 01 至 15 的命令各自从空白环境开始。线上实践请勿把个人账号、生产地址或原始资料带进本实验。首次没网时先用第 08 至 10 讲页面演示。完成所有实验可直接执行下文的 all。

## 我点运行后到底发生了什么

脚本在 .m2/classroom/kraft-随机后缀 创建一次性目录，生成新的集群编号，格式化三个节点，启动三个独立 Kafka JVM。每个节点同时承担 broker 和 KRaft 控制器。默认只监听 127.0.0.1 的 29092 至 29094、29102 至 29104。端口占用时换 RERAG_LAB_PORT。第四个 JVM 运行 KafkaCourse.java。首次选主可能稍慢。运行完只关闭自己启动的进程，保留数据和日志。每次重跑都会新建一套，不能用上一次的位点推断这一次的结果。

```powershell
node scripts/field78/kafka.mjs all
```

一次运行可做完全部实验。每个实验都使用自己的主题。先做 01 至 04 理解写入，再做 05 至 10 理解消费，最后做故障。输出 PASS 表示程序检查过必要条件。查看控制台显示目录中的 result.json、observed.txt、client.log 和 1.log 至 3.log。没有 result.json 时检查最后一项成功编号，按实验号单独重跑。网页中的结果摘自已有真机记录，浏览器不会执行你的命令。

## 在 IDEA 自己写

先打开 scripts/field78/KafkaCourse.java。构造方法里的 producer 负责发送，reader 返回一位消费者。主流程 run 的 case 1 至 15 对应课程。先复制一份做修改。应用使用字符串编解码，连接参数来自脚本生成的 brokers，禁止填共享环境地址。单独写业务应用时 Maven 依赖是 org.apache.kafka:kafka-clients:3.9.1。按次序练习 new ProducerRecord、send、subscribe、poll、处理、commitSync、close。每一个 consumer 保持单线程访问。本实验测试程序用超时退出保证进程回收。
