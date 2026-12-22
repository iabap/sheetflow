# 设计阶段的 Python 辅助核算

这个可选服务只在网页助手设计或修改方案时使用。正式模板仍由 FlowEngine 运行。关闭服务后，已保存模板照常执行。脚本不作为模板字段，也没有面向 MCP 或浏览器的执行脚本接口。

## 启用和验收

从 v1 目录操作。先按主项目部署说明配置 .env 和数据目录。已有独立 Compose 的实例须保留自己的数据库、域名、应用镜像及挂载配置，合并覆盖文件并检查 app 使用 UID 10001。不要用仓库的默认配置覆盖生产实例。

```sh
docker compose -f docker-compose.yml -f compose.analysis.yaml config -q
docker compose -f docker-compose.yml -f compose.analysis.yaml up -d --build --wait analysis
docker compose -f docker-compose.yml -f compose.analysis.yaml exec -T analysis python -IB - < analysis/smoke.py
docker compose -f docker-compose.yml -f compose.analysis.yaml up -d --build --wait app
```

在模型设置中选择受信任且允许读取脱敏样本的模型。重新打开 Excel 合成，导入合成数据，在聊天区勾选「Python 辅助核算」。自动路由时只有实际选中的模型支持才执行。可先用常规核对方式验证。

例如导入三行金额 10.25、1、20.50，客户依次为甲、乙、甲。提供一个单页模板，要求「汇总甲客户的金额，写到第一张表 F10，用这个格子独立核对」。预期为 30.75。检查核验过程和标准筛选、求和标注。再保存模板，关闭辅助核算、更换底稿重跑，确认金额随输入改变。

在运行应用的同一 Linux 环境内，设置 SHEETFLOW_ANALYSIS_SOCKET 为可连接的 Unix 套接字路径后，可在 backend 目录用以下命令运行模拟模型和真实沙箱的集成测试。测试仅使用合成数据。

```sh
SHEETFLOW_TEST_ANALYSIS=true mvn -Dtest=AgentToolsAndLoopTest#liveSandboxRepairsScriptAndHandsOnlyEvidenceToPlanner test
```

停用时去掉 app 的 SHEETFLOW_ANALYSIS_SOCKET 和套接字挂载，重建应用容器并停止 analysis。无需删除数据库或数据卷。

## 数据边界

- 只传递当前已授权工作区各来源的表头和全部行的显示字符串，按模型脱敏词替换。未配置的值仍然可见。单次请求上限 24 MiB，超出后跳过，不静默抽样。没有文件路径、底稿目录、数据库连接、外网或 Docker 套接字。原始 Excel 文件、版式与历史成品由 Java 解析。
- 模型生成的临时代码可访问这些表。服务仅返回一个数值或错误类别和行号。数值也可能包含敏感信息，不能保证必为总计。仅向获准处理该数据的模型开放。代码可能出现在模型服务的请求记录中。沙箱限制不等于虚拟机隔离，不建议在不受信任的多租户主机上直接运行。
- 每次新建受限子进程，预载 Pandas、NumPy、Decimal 后启用 Linux seccomp 系统调用白名单。未能启用时不运行脚本。默认单并发、1 CPU、768 MiB 容器内存、6 秒 CPU 和 10 秒进程时限。部分延迟加载、依赖额外文件或线程的函数不可用。部署到其他 CPU 架构须重新执行 smoke.py。
- 每轮选取一个候选指标，结合用户要求、已确认规则及锁定口径生成。脚本错误或参考值不匹配可纠正，最多三次。超时、容量限制或无法得到可靠结果时继续标准流程并提示复核。脚本结果只作辅助证据，不能作为业务口径的唯一依据。
- 指定工作表序号和坐标时，核对单份历史 XLSX 和标准试算工作簿的数值，按十进制数值比较，金额应按业务精度先舍入。无坐标、空白、文本、无法计算的公式及分文件任务不做三方一致承诺。历史成品的完整差异报告继续由原有比对工具生成。未自动学习或跨用户复用脚本。
