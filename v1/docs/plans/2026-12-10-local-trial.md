# 本机试跑登录实施计划

**目标：**无需企业 SSO，在本机 MySQL 8 上跑通合成样例，保留生产 OIDC。

**实现：**显式 `local-trial` profile 使用 Spring Security 表单登录，仅允许回环地址和 DEMO 测试角色；默认配置继续使用企业 OIDC。控制器把已认证身份传给统一主体授权与审计逻辑。Vue 和 REST 由同一个本地 Spring Boot 进程提供。

1. `SecurityConfig`、`WorkbenchController`、`Workbench`：先定义本机登录与角色、审计约束，新增负向和正向 MVC 测试，再接入表单和身份适配；保留既有 OIDC、会话及 CSRF 检查。
2. `application.yml` 和 `application-local-trial.yml`：企业和本机配置分开；本机拒绝非回环绑定及转发头，固定试跑数据库地址，不内置口令。
3. `frontend/src/App.vue`、`api.js`：两种环境共用 `/login`，按钮不写死企业账号；跑前端测试并构建。
4. 仅在会话工作台准备 MySQL 8、凭据与应用数据。编译、打包，将前端静态文件放入 JAR；验证迁移、登录、CSRF、两份合成样例上传、生成、下载与历史查询。最后提供本地 URL、实测结果和未覆盖项。不提交或推送。
