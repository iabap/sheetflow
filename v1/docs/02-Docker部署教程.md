# 02 — Docker 部署教程

> **状态：未部署。** 本教程提供生产部署和验收步骤，不代表镜像已构建、企业入口已开通或 OIDC 已联调。

## 1. 准备主机与企业身份平台

- 使用全新或已完成安全更新的 Linux Docker 主机（amd64/arm64；建议 Docker Engine 28 或更新版本，配套 Docker Compose v2）。应用容器监听 `8080`，仅映射到主机回环地址，供同主机企业反向代理使用；MySQL 不发布主机端口，仅应用可通过私有 Compose 网络访问。防火墙也应阻止外部访问应用端口和数据库端口。
- 申请企业 HTTPS 域名和受信任的 TLS 证书，例如 `sheetflow.example.com`。用户只通过企业 HTTPS 入口访问。容器需要能解析并使用 HTTPS 访问实际 OIDC issuer 的 Discovery、Token、JWKS 等端点；如使用企业 CA，应在企业基础镜像中配置信任链，不要关闭证书验证。
- 在企业身份平台注册 OIDC 机密 Web 客户端，使用授权码流程；登记**准确**回调 `https://sheetflow.example.com/login/oauth2/code/company`（将域名替换为实际入口；不要配置通配回调）。使用平台公布的 HTTPS `issuer`，不要填写登录页面 URL；在 OIDC 声明中发送组值。默认读取 `groups`，若企业采用其他 claim，需同步配置 `APP_OIDC_GROUP_CLAIM`。
- 单位 DEMO 的组名为 `sheetflow:DEMO:operator`、`sheetflow:DEMO:publisher`（同时兼容旧前缀 `xzf:`），请原样配置。至少准备分别对应两个组的测试用户和不在业务组的测试用户。没有本地账号、默认密码或匿名业务入口；健康探针仅供容器运维检查。
- 构建需要拉取固定版本官方镜像，以及 npm/Maven 依赖。可在 `.env` 通过 `NODE_IMAGE`、`MAVEN_IMAGE`、`JAVA_IMAGE`、`MYSQL_IMAGE` 换成企业镜像仓库中的对应镜像，指定固定版本，优先带摘要；替换 Java 镜像时需保留 Java 17 JRE、`curl` 及 Dockerfile 使用的 Linux 用户管理工具。镜像仓库和 npm/Maven 依赖仓库是两回事；隔离网络须分别准备经批准的镜像和依赖代理。Vite 由 `npm ci` 使用提交的 `frontend/package-lock.json` 构建，不能用浮动安装代替。

## 2. 准备配置与持久目录

以下命令在发布包的 `v1/` 中执行，仅用于首次准备，不要覆盖在用的 `.env` 或外置配置：

```bash
cp .env.example .env
chmod 600 .env
cp config/application.example.yml config/application.yml
sudo install -d -m 0750 -o 10001 -g 10001 data logs
```

编辑 `.env`，为 `DB_PASSWORD` 与 `MYSQL_ROOT_PASSWORD` 分别生成不同随机密码（例如分别运行 `openssl rand -hex 32`），填入真实 `APP_OIDC_ISSUER`、`APP_OIDC_CLIENT_ID`、`APP_OIDC_CLIENT_SECRET`，并确认数据库名 `DB_NAME`、应用账号 `DB_USER` 和组声明 `APP_OIDC_GROUP_CLAIM`；`DB_USER` 不得使用 `root`。若 OIDC 密钥含 `$` 等字符，使用 Compose `.env` 的单引号字面量格式，避免插值。不要提交 `.env`、复制带密钥的配置输出，或让无关人员访问 Docker 主机/守护进程。

Compose 将 `./data`、`./logs` 分别挂载至应用的 `/data`、`/logs`，应用以 UID/GID `10001:10001` 运行。若使用已存在的目录，须核对其中需要读写的路径对该 UID/GID 可用，不要为省事放宽为全局可写。数据库存放于 `mysql-data` 命名卷。

- Spring 仍加载 jar 内置配置，`SPRING_CONFIG_ADDITIONAL_LOCATION=optional:file:/app/config/application.yml` 只追加只读挂载的部署配置。样例仅追加优雅停机设置；代理转发头、Actuator 暴露范围和文件日志轮转已由项目内置配置定义。不要覆盖内置的数据库、目录、Flyway 或 OIDC 注册配置，不要改用 `SPRING_CONFIG_LOCATION` 替换默认加载路径。
- 默认 JDBC 连接到同一 Compose 项目的 `mysql` 服务和 `DB_NAME`，要求 TLS 加密 (`sslMode=REQUIRED`)，但不验证服务端身份，仅适用于隔离后的本机数据库网络。若改用企业数据库，配置 `DB_URL` 和经验证的 CA/主机名，使用 `sslMode=VERIFY_IDENTITY`，并另行核对 MySQL 数据库服务与探针是否仍应保留。Compose 固定 `APP_DATA_ROOT=/data`、`APP_LOG_DIR=/logs`、`APP_COOKIE_SECURE=true`。
- `MYSQL_*` 初始化变量只对空数据库卷生效。已有卷的密码不能靠编辑 `.env` 重置，必须通过数据库维护流程同步修改。应用使用数据库普通账号（初始化为指定库级权限，供 Flyway 迁移和业务使用），数据库 root 只允许容器内本地连接。

## 3. 配置企业 HTTPS 入口

将专用域名的 HTTPS 流量代理到同一主机 `http://127.0.0.1:8080`；如果设置了 `APP_PORT`，同时修改代理上游端口。只开放该域名的 HTTPS 入口。代理必须清理客户端自己提供的转发头，用配置好的外部域名、协议和端口重写；不对外转发 `/actuator`。OIDC 回调路径必须原样转发，不要把应用发布在额外 URL 前缀下。示例 Nginx 配置片段，放在对应域名的 `listen 443 ssl` 服务块里，并使用企业实际域名和证书：

```nginx
location ~ ^/actuator(?:/|$) { return 404; }
location / {
    proxy_pass http://127.0.0.1:8080;
    proxy_set_header Host sheetflow.example.com;
    proxy_set_header Forwarded "";
    proxy_set_header X-Forwarded-Host sheetflow.example.com;
    proxy_set_header X-Forwarded-Proto https;
    proxy_set_header X-Forwarded-Port 443;
    proxy_set_header X-Forwarded-For $remote_addr;
    proxy_set_header X-Forwarded-Prefix "";
    proxy_set_header X-Forwarded-Ssl "";
}
```

如果企业代理不在 Docker 主机上，不要把应用改绑到 `0.0.0.0`；由运维设计仅允许可信代理访问的网络或同机桥接方案，并单独验收。上线前还需核对代理上传体积限制满足业务文件大小要求。

## 4. 构建、启动与验收（待执行）

从 `v1/` 执行，确保企业入口和 `.env` 准备就绪，再继续：

```bash
docker compose --env-file .env config --quiet
docker compose --env-file .env build --pull app
docker compose --env-file .env up -d
docker compose --env-file .env ps
docker compose --env-file .env exec -T app curl -fsS -w '\nHTTP %{http_code}\n' http://127.0.0.1:8080/actuator/health
```

镜像构建先产出 `frontend/dist`，复制到后端构建阶段的 `backend/src/main/resources/static`，然后 Maven 打包为 `backend/target/sheetflow.jar`；最终应用镜像基于 Java 17 JRE，不包含 Node、Maven 或源码。镜像构建跳过 Maven 测试执行，应用和安全测试须另行运行。

上线验收至少包括：

1. 应用与 MySQL 均达到 `healthy`；应用容器内 `/actuator/health` 返回 HTTP `200` 且为 `UP`。企业 HTTPS 入口不能访问 Actuator；从外部无法直连应用端口或 MySQL。容器检查健康失败后用 `docker compose logs --tail=100 app mysql` 定位；`unhealthy` 不等同于容器退出，不会由重启策略自动修复。
2. 未登录时可加载静态登录页及其资源，但不能获取业务接口数据或文件；点击登录后跳转到企业 OIDC，回调地址与平台注册值逐字一致，HTTPS 下会话 Cookie 有 `Secure`。使用两个授权组和无组账号，按实际业务权限逐项验证授权与拒绝，并检查应用未把错误信息、凭据或令牌输出到外部。
3. 核对应用能读写 `/data`、能写入 `/logs`，检查数据库迁移成功。两服务容器标准输出使用 `json-file` 轮转（单文件 10 MB、最多 5 个）；Spring Boot 内置配置为应用文件日志设置 10 MB 单文件、保留 14 个周期、归档总上限 200 MB。在测试环境验证重建服务后 MySQL 和业务文件仍可读取。

变更前请备份数据库和 `/data`（必要时连同合规要求保留的 `/logs`），并验证还原。不要把 `docker compose down -v` 当作常规维护命令，它会移除数据库卷。需回退时还要评估已执行的数据库迁移，不能仅回退应用镜像。
