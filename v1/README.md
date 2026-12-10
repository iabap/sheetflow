# 询证函工作台 V1

企业内测源码，和原便携版独立。只使用合成数据，不连接 SAP、不使用正式函号、不发函。

- [技术交付文档](docs/01-技术交付文档.md)：业务规则、模板限制、数据与接口、权限及验收。
- [Docker 部署教程](docs/02-Docker部署教程.md)：由企业 IT 配置测试域名与统一登录后，在测试服务器部署。
- [Compose 配置](docker-compose.yml)：固定镜像、MySQL、应用、数据和日志挂载。

### 当前版本：JXLS 3 工作台（2026-12-10）

Windows 本机双击 [启动新版隔离工作台.cmd](启动新版隔离工作台.cmd)，在浏览器打开窗口显示的新地址，以 `trial` 和本次临时密码登录。不要访问 18766 来判断新版是否更新。需要 Java 17、Node（本机验证为 26）、MySQL 8 可执行文件及 `backend/target/confirmation.jar`。未自动识别时设置 `JAVA_HOME`、`XZF_ISOLATED_MYSQLD`。仅复用软件，不复用已有数据库；按回车正常停止后清理此次临时数据，需保留的样张请先下载。

先到「方案设置 → 母版与主体」，下载 JXLS 标准母版，选择同一文件做校验、核对 0/1/3 行样张后发布，再到「新建批次」使用两份合成样例。详见 [JXLS 母版标注速查表](docs/04-JXLS母版标注速查表.md)。下文旧锚点指南仅适用于 `ANCHOR_V1`。

本次验收：后端 24 项、前端 11 项通过；前端生产构建和 Maven 打包成功。在真实 Edge + 本地 JAR + 隔离 MySQL 下测试了错误母版拦截、三种行数样张下载、样本映射、发布 JXLS v2，以及正常、余额不平、混客户、缺参考、临时纠偏五种批次。按业务号筛选后重新下载的历史 ZIP 与生成时逐字节一致。[结果](backend/target/ui-evidence/result.json) · [设置页](backend/target/ui-evidence/settings.png) · [阻断报告](backend/target/ui-evidence/blocked.png) · [历史](backend/target/ui-evidence/history.png)。

重跑：在 `frontend` 运行 `npm ci`、`npm test`、`npm run build`；构建含该 dist 的 JAR（参考 Dockerfile），运行后端测试以生成 `target/ui-fixtures`；本机执行 `tools/start-isolated.ps1 -TestUI`。浏览器测试使用 `playwright-core` 和已安装的 Edge，可用 `XZF_BROWSER_CHANNEL=chrome` 选择 Chrome。尚未实测企业 OIDC、Docker 环境和桌面 Excel 打印，不可作为正式上线或发函授权。

### 上一版 POI 锚点工作台的基线（2026-12-10）

- [财务母版制作指南](docs/03-财务母版制作指南.md) · [可对照的双表样张](backend/samples/m2-api/双表回函样张.xlsx) · [本次构建：含前端的 JAR](backend/target/confirmation.jar)。已打开的静态母版预览不是完整工作台；已有本机试用服务不自动更新。
- **设置**：按 `xzf:<主体>:publisher` 授权创建指定主体、选择方案历史版本、配置母版/科目/规则/表头，再发布新版本。内测账号不因此获得其他主体的权限。样本显示表头及最多三行预览，不留存原文件。
- **新建批次**：按表头归位、临时映射、预检差额与异常原行定位；由锁定方案决定可否部分生成。内测 ZIP、包内原台账及异常清单可分别下载。未知发货拆分不按零展示。
- **历史**：新批次号按主体和创建日（上海时区）递增，不是正式函号。列表按授权主体、状态、批次号或备注检索，最多返回最近 100 条。旧记录不补造编号；历史版本和已生成的文件仍使用原键。

### 验证与复现

本次前端 `npm test` 9 项通过，`npm run build` 成功；后端 `mvn -o package` 21 项通过、无跳过。`IsolatedFlowTest` 以随机端口、自建临时数据目录启动真实 MySQL 8.4.9，先建立 V1 历史记录与 ZIP，再验证升级 V2/V3、发布新方案后旧记录不变。通过 MockMvc、真实业务服务和数据库验证正常、余额不平、混客户、明细缺参考、改列表头纠偏五种情形。复跑前设置 `XZF_ISOLATED_MYSQLD` 为本机 MySQL 8 的 mysqld 可执行文件绝对路径；不设置则隔离数据库用例会跳过。它不接受现有库的 URL 或密码。测试源码见 [IsolatedFlowTest](backend/src/test/java/com/company/confirmation/IsolatedFlowTest.java)。

未部署到现有 18766，未联调企业 OIDC，未执行浏览器逐项端到端验收或桌面 Excel 打印验收。要体验完整工作台，应使用独立数据库与产物目录启动此构建；不要把它指向正在使用的试跑库（Flyway 会自动迁移）。旧部署教程的环境变量及权限边界仍适用。

### 本机试跑不依赖 SSO

仅在开发工作站显式启用 `local-trial`，应用监听 `127.0.0.1:18766`，连接 `127.0.0.1:13306` 上独立的 MySQL 试跑库 `confirmation_local`。`trial` 仅有 `DEMO` 主体权限；启动需注入独立的 `APP_TRIAL_PASSWORD`（16–64 个非空格 ASCII 字符）及数据库凭据，不提供默认密码。应用和数据库不得用于企业部署或上传真实数据。默认配置与 Docker 部署仍走企业 OIDC；不得将本机试跑配置放到反向代理后面。
