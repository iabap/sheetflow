# SheetFlow V1 前端

仅用于合成数据内测，不接真实 SAP、不生成正式函号、不正式发函。截止日期用于展示，不筛选数据。

## 构建与部署

在本目录执行（Node.js 22 LTS 或更新版本）：

```bash
npm ci
npm test
npm run build
```

`dist/` 是部署产物。由 Spring 在站点根路径同源提供 `index.html` 和 `/assets/*`，与 `/api/*`、`/oauth2/authorization/company` 使用同一登录会话。无需启动或部署 Node 服务。

若构建终端从外部应用继承了 `ESBUILD_BINARY_PATH`，且出现 `Expected ... but got ...` 的 esbuild 版本不一致错误，请只在当前终端清除该变量后重新运行构建。例如 Bash 可用 `env -u ESBUILD_BINARY_PATH npm ci` 和 `env -u ESBUILD_BINARY_PATH npm run build`。

前端测试使用模拟 Fetch，不连接公司 OIDC，也不调用实际批次或版本发布接口。部署后仍需用合成数据和受限测试账号核验登录、预检、生成、ZIP 下载及方案发布权限。

## 锁定版本与审计

按要求固定 Vue `3.4.38` 和 Element Plus `2.7.8`。当前 npm 审计报告指出了 Vue 的 SSR 渲染器及 Element Plus `ElLink` 组件的公告；本前端仅客户端渲染，且未使用该组件。版本升级应在扩大使用范围前评估，不应对锁定版本直接执行 `npm audit fix --force`。
