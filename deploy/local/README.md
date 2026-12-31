# 在 IDEA 里启动 ReRAG

当前电脑已配置完成。小主机提供开发数据库和其他中间件，本机运行一个 Java 进程。日常使用无需 SSH、端口转发或启动远端双实例。

## 只用前台和管理后台

1. 用 IDEA 打开仓库根目录 `E:\workspace\java\rerag`，保持 [rerag-app/pom.xml](../../rerag-app/pom.xml) 已作为 Maven 工程加载，项目和运行配置使用 JDK 21。
2. 在 [ReragApplication.java](../../rerag-app/rerag-boot/src/main/java/com/rerag/boot/ReragApplication.java) 的 main 方法旁点 Run 或 Debug。工作目录用仓库根目录。无需填写 Program arguments，也可以选择 [ReRAG Local](../../.run/ReRAG%20Local.run.xml)。
3. 等待控制台出现 `Started ReragApplication`，打开下表的链接。关闭 IDEA 中的 Java 进程，两张页面对应的服务一起停止。

|用途|入口|如何登录|
|---|---|---|
|问答前台|[http://127.0.0.1:18080/](http://127.0.0.1:18080/)|点左下角「登录工作台」，账号 `learner`。双击 [copy-local-learner.cmd](../../copy-local-learner.cmd) 复制访问令牌，粘贴后登录|
|管理后台|[http://127.0.0.1:18080/admin/index.html](http://127.0.0.1:18080/admin/index.html)|账号 `curator`。双击 [copy-local-admin.cmd](../../copy-local-admin.cmd) 复制该账号的令牌|
|健康检查|[http://127.0.0.1:18080/actuator/health](http://127.0.0.1:18080/actuator/health)|应显示 `UP`|

体验第 42 至 45 阶段时，前台进入「运营商业务台」，后台进入「问答运营 → 运营商策略对照」。单号留空可查合成手册，点「联查示例」或「体验联查」会填入匹配的单号和问题，再点击查询。只输入教学数据。

登录后清空剪贴板。两个页面分别登录，访问令牌只在当前页面使用。不要填写小主机密码或模型 API Key。

Spring Boot 直接提供前台和编译好的管理页面。当前工作区已有管理端产物。改过管理页面或重新拉取代码后，在根目录执行 `npm.cmd --prefix rerag-admin run build`（首次缺依赖时先执行 `npm.cmd --prefix rerag-admin ci`），再用 Maven 的 `process-resources` 或重新构建刷新 rerag-boot 的资源。资源映射见 [模块 pom](../../rerag-app/rerag-boot/pom.xml)。

## 需要学习中心时再用启动器

- 已在 IDEA 启动 Java 时，额外双击 [start-idea.cmd](../../start-idea.cmd)。它只启动桌面工作台、学习中心和管理端预览。也可以先开窗口，等 IDEA 的 Java 就绪。调试时能保留窗口重启 Java。
- 如果希望脚本连 Java 一起启动，直接双击 [start.cmd](../../start.cmd)。此时不要再从 IDEA 启动第二次。脚本按需编译，首次构建需要 Node 22.13+、npm、JDK 21 和 Maven。
- 两种脚本均提供[学习中心](http://127.0.0.1:18180/learn/)、[自动登录 learner 的工作台](http://127.0.0.1:18180/)和[管理端预览](http://127.0.0.1:18181/admin/index.html)。窗口按 Ctrl+C 结束。只想离线学习可用 `.\start.cmd --offline`。

## 本机配置和网络

Spring Boot 从工作目录读取 `config/application.properties`，默认启用 `lab`，再导入 `.m2/local/application-lab.yaml`。两份文件均为本地配置，Git 忽略。Java 对浏览器只监听本机 `127.0.0.1:18080`，对下列四个地址直接发起连接。

|服务|小主机地址|数据范围|
|---|---|---|
|PostgreSQL|192.168.1.8:15441|独立开发库 `rerag_local`，用户 `rerag_dev`|
|解析和 OCR|192.168.1.8:15442|独立开发解析容器|
|Redis|192.168.1.8:15443|独立开发缓存|
|Elasticsearch|192.168.1.8:15444|复用集群，开发账号仅用于 `rerag-local-evidence-v1` 索引|
|运营商手册编码|192.168.1.8:15445|第 42 阶段，独立鉴权|
|合成业务调度|192.168.1.8:15446|第 45 阶段，独立鉴权，只读查询|

数据库及索引来自初始化时的一次快照。开发环境修改、上传和反馈不会自动同步到历史试点。当前默认 Elasticsearch 混合检索，未接入试点的 Milvus 集合。模型服务需要外网，密钥仍从同级项目 `bitguild-deeprag-engine-main/config/stage4.yml` 引用。开发令牌和服务密码都在受保护的 `.m2/local` 内，切勿提交或当作普通 Maven 缓存清理。

小主机上的 [lan.sh](lan.sh) 用一个 Nginx 容器 `rerag-local-lan` 限制开发端口的来源，保留原有 Docker 服务的回环监听。当前仅允许开发机 `192.168.1.2`。应用数据在此局域网段没有额外的传输加密，仅限可信内网，切勿把这些端口映射到公网。建议在路由器中固定开发机地址。小主机上的应用双实例及其网关仍可保持停止。

## 连接失败时

- 启动成了 8080 或出现模型配置缺失时，检查工作目录和启动配置是否覆盖了 lab。优先试 [ReRAG Local](../../.run/ReRAG%20Local.run.xml)。不要同时开两个 Java 进程。
- 访问 [解析服务健康检查](http://192.168.1.8:15442/health) 应返回 200。地址变动时先检查 `ipconfig`。开发机换 IP 后，从新地址执行一次 `ssh ekko@192.168.1.8 "bash ~/rerag45/lan.sh"` 更新白名单，旧地址的连接会断开。此命令只用于维护。
- 启动器显示「可达」表示收到了服务协议响应。实际验证请再登录、查询课程目录、提问并检查引用。登录失败先确认令牌与账号对应。
- 移动仓库或更换同级配置后，在仓库根目录执行 `node --input-type=module -e "import {configure} from './scripts/local/config.mjs'; configure()"` 重新生成应用配置。若指定了 `RERAG_LOCAL_MODEL_CONFIG`，脚本会使用该路径。

[prepare.mjs](../../scripts/local/prepare.mjs) 仅供首次创建独立环境使用，当前电脑无需执行。首次初始化需要已确认的 SSH 主机指纹、授权的 sudo、现有数据源及本地私有目录权限。它会生成独立账号，在小主机上创建开发容器和索引，并配置来源地址限制。已有环境请保留原凭据，避免重复克隆或交给其他开发机共用。

### 第 49 阶段 · 从首页联查

使用上面的独立开发库和已配好编码、调度地址的 lab 配置。在项目根目录执行 `node --input-type=module -e "import {configure} from './scripts/local/config.mjs'; configure()"` 合并教学资料生效版本，再用新打包的 JAR 执行 `node rerag-admin/tests/telecom-ui.mjs --publish`。该命令需要本地测试浏览器和已安装的管理端依赖。只给本地开发库补入缺少的合成文档，已存在的 ID 直接跳过。它会临时使用 18096 并在结束时退出，日常用 IDEA 启动原来的 ReragApplication 即可。

用 learner 登录，保持默认 RERAG 与 ES，点击运营商业务台的“去普通问答联查”后发送，也可直接输入任意一句。

- 银杏卡营业厅续费月租多少，当前订单 S100 状态如何？
- 海棠宽带城区报修多久回电，当前工单 F100 进度如何？
- 青石汇聚环主路由抖动报谁，当前工单 N100 状态如何？

真实状态只在当前回复展示，打开旧会话需重新查询。教学单号和调度系统均为模拟，切勿输入生产客户信息。
