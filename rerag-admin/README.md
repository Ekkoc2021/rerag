# ReRAG 管理平台

Vue 3、TypeScript、Vite。管理端与 Java 后端一起发布，使用独立于学习者代理的用户身份。[使用教程](../docs/learn/22-企业管理平台从登录到上线验收.md) · [验收记录](../evaluation/lab/ADMIN.md)

## 从工作台打开管理平台

本机用 IDEA 运行 Java，直接打开[管理平台](http://127.0.0.1:18080/admin/index.html)。请先按[账号管理手册](../docs/quickstart/登录与账号管理.md)设置个人密码。同一浏览器的 18080 问答前台和后台共享登录，权限由账号决定。按 Ctrl / ⌘ + K 查找可用功能，用方向键选择，按 Enter 跳转。

历史试点可以双击仓库根目录的 [start-rerag.cmd](../start-rerag.cmd)，从工作台左侧打开[管理平台](http://127.0.0.1:18180/admin/index.html)。仅提供访问令牌的旧部署使用兼容登录，令牌仅在页面内存中使用。

- **本机构建**　首次使用请在仓库根目录运行 `npm.cmd --prefix rerag-admin ci` 和 `npm.cmd --prefix rerag-admin run build`，再启动工作台。启动器在 18181 提供 [dist 预览](http://127.0.0.1:18181/admin/index.html)，源码更新后重新构建并刷新。首次构建前已经打开工作台时，需要先重启启动器。
- **小主机发布版**　缺少构建产物、Vite 不可用或 18181 被占用时，工作台会打开 [18080 上的版本](http://127.0.0.1:18080/admin/index.html)。已有手工转发时可以直接使用该地址，请避免重复占用端口。
- **数据范围**　两个版本都连接同一套试点 API，写操作对试点生效。本地预览只绑定回环地址，管理端独立登录，不能使用自动学习者身份。关闭启动器会同时关闭预览和 SSH 通道。

## 会议服务与运维

打开[会议工作台](http://127.0.0.1:18080/admin/index.html#meeting)。前台咨询、人工交接与派单，维修人员受理，报修人复核。角色权限见[业务教程](../docs/learn/29-从会议咨询到故障交接.md)。同题实验不写工单。[真实双账号回归](tests/meeting.mjs) 会提交一张试点单，纯学习可以先从[离线复盘页](../evaluation/meeting/reports/s25/index.html)开始。仓库根目录执行 `node rerag-admin/tests/meeting-report.mjs` 可检查离线页面。

## 构建与检查

在仓库根目录用 Node 24、JDK 21 和 Maven 执行。以 PowerShell 为例，每步成功后继续。

```powershell
npm.cmd --prefix rerag-admin ci
npm.cmd --prefix rerag-admin test
npm.cmd --prefix rerag-admin run build
mvn.cmd -B -ntp -f rerag-app/pom.xml clean package
node rerag-admin/tests/bundle.mjs
```

构建顺序很重要。Vite 将资源写到本目录的 dist，Maven 会先清理 target 下旧的 static/admin，再复制新构建。只运行 Maven 无法从 Vue 源码生成前端。CI 额外验证 JAR 中的文件列表和后端静态资源白名单。

修改 Vue 源码时，先在 IDEA 启动 Java，再执行 `npm.cmd --prefix rerag-admin run dev`，访问终端打印的 127.0.0.1 地址。Vite 将登录、账号页和业务接口转发到本机 18080，写入当前开发环境。单独启动的 Vite 端口有自己的登录会话。要验证前后台共享登录，请从 18080 的 `/` 和 `/admin/index.html` 进入。浏览器测试依赖和写入范围见[登录回归记录](../docs/quickstart/登录回归记录.md)。

## 模型与智能体

管理员在 [Governance.vue](src/views/Governance.vue) 管理版本和发布状态。[AgentEditor.vue](src/components/AgentEditor.vue) 负责表单，[agents.ts](src/agents.ts) 共享可选策略、预览、版本排序和请求头组装。[Studio.vue](src/views/Studio.vue) 从已发布清单选取具体版本。页面访问和 API 授权分别由 visiblePages 和 AccessRoutes 检查。

试点专项回归用 `./deploy/lab/check-admin-ui.ps1 -Suite agents`，会调用真实模型并保留不可变版本。详见[第 13 阶段验收记录](../evaluation/lab/AGENTS-PLATFORM.md)。

## 质量评测

[Quality.vue](src/views/Quality.vue) 负责视图切换和请求，题集、运行、门禁和复核表单位于 [quality](src/quality/)，[quality.ts](src/quality.ts) 提供类型与可测试的纯函数。只有后端计算正式分数、判定放行。前端展示的门禁依据限于列表中可见的最近 100 个任务，发布接口检查完整记录。

专项 `-Suite quality` 会创建独立的测试助手、题集和门禁，调用真实模型并保留验收历史。`-Suite quality60` 会提交 60 道真实开发题。两个任务均不在常规 `all` 内。详见[第 14 阶段验收](../evaluation/lab/QUALITY.md)。

## 自动化

```powershell
node scripts/check-ui.mjs
./deploy/lab/check-admin-ui.ps1
```

验证本地成品时，在启动器提示 18181 已就绪后，执行 `./deploy/lab/check-admin-ui.ps1 -Desktop`。默认只读，额外检查手机知识库、前后台往返、趋势切换、空间筛选、快捷导航和示例填入。启动器回退到发布版时，这条命令会停止并提示重新构建。

需要验证检索结果时执行 `./deploy/lab/check-admin-ui.ps1 -Desktop -RankExample`。它会使用管理台里的 HyDE 问题做一次四路检索，调用真实检索服务并保存一条 RANK 实验记录，不请求生成回答。

避免连续快速运行多轮。试点的 [LabAccess](../rerag-app/rerag-boot/src/main/java/com/rerag/boot/api/LabAccess.java) 对每个账号按自然分钟限流 120 次，并限制并发。若出现 HTTP 429，先停止重复操作，等到下一个分钟窗口再运行一次，持续出现时检查服务负载。

后台回归脚本在 Windows 上使用受信的 SSH 主机指纹，默认只读。需要安装 Chrome，默认路径见 [live.mjs](tests/live.mjs)，可用 RERAG_CHROME 覆盖。本机需先建立受信的 18080 转发。不要在端口来源不明时使用验收账号。命令用管道将五个试点身份传给 Node，勿将输出原始凭据的 SSH 子命令单独执行。

`-Suite all` 会写数据、消费模型额度、更新目录并同步向量。可以单独选择 qa、publishing、approval、directory、vectors。单独的 extended 补测链路诊断、PDF、新版本、撤回冲突和向量同步。只对专用试点使用，执行前确认其他管理员没有同时修改目录。测试文档会撤回，保留审计、任务记录、审批记录、归档会话、反馈和停用的浏览器探针用户。

## 维护入口

- [domain.ts](src/domain.ts) 定义纯规则和菜单映射，[api.ts](src/api.ts) 负责令牌、请求、取消和权限复核。
- [App.vue](src/App.vue) 管理导航、页面装载和快捷键。页面在 [views](src/views)，共享表格、对话框、上传表单和趋势图在 [components](src/components)。
- [domain.test.mjs](tests/domain.test.mjs) 检查纯规则。[live.mjs](tests/live.mjs) 验证真实页面，[workflows.mjs](tests/workflows.mjs) 负责跨角色操作。
- API 权限以 Java 端 [AccessRoutes](../rerag-app/rerag-boot/src/main/java/com/rerag/boot/iam/AccessRoutes.java) 和业务层资源检查为准。
