# SheetFlow MCP

## 远程接入（Streamable HTTP）

从「系统设置 → 个人账号 → MCP 访问令牌」复制远程地址和配置。无需 Node.js，使用 HTTPS 和个人令牌。示例中的域名和令牌需替换。

```json
{"mcpServers":{"sheetflow":{"url":"https://example.com/api/mcp/rpc","headers":{"Authorization":"Bearer YOUR_TOKEN"}}}}
```

此端点通过 POST 收发 JSON-RPC，通知返回 202，不提供独立 GET 事件流。调用 sheetflow_get_schema 检查主体。通过 sheetflow_list_drafts 和 sheetflow_get_draft 选取本人的草稿，再向探查、试算工具传 code 和 draftId。试算还需 plan。同步时传 draftId 会更新原草稿，未替换的文件保留。新建默认 PRIVATE，检查返回的 verified 后再使用。

若要用本人已上传的附件另存个人草稿，先确认 tools/list 的 sheetflow_sync_draft 支持 copyFromDraftId。传 code、title、description、plan 和 copyFromDraftId，省略 draftId，保持源分组顺序和数量。默认复制底稿、版式与参考文件，按新 ID 独立存储，不复制对话。不需要将已有附件编码进请求。该选项仅适用于远程 MCP。首次上传仍受请求大小限制。

远程不能直接读取电脑路径。可传小文件对象 `{"name":"data.csv","base64":"..."}`，整个 JSON 请求最多 4 MiB。探查使用 file，试算和同步使用按来源分组的 sourceFiles 和可选 layoutFile。大文件建议在网页上传并保存草稿或使用本地脚本。只对授权文件进行探查，样本会返回客户端。

## 本地接入（stdio）

本地 stdio 服务需要 Node.js 18 或更高版本，无需安装 npm 依赖。先在 SheetFlow 的「系统设置 → 个人账号 → MCP 访问令牌」创建令牌。令牌只展示一次，请保存在本地私有配置中，勿提交到仓库。远程服务使用 HTTPS。

## Codex

在用户配置 `~/.codex/config.toml` 中加入以下内容。将脚本路径改为本机绝对路径。

```toml
[mcp_servers.sheetflow]
command = "node"
args = ["/absolute/path/v1/mcp/sheetflow-mcp.mjs"]

[mcp_servers.sheetflow.env]
SHEETFLOW_URL = "http://127.0.0.1:8080"
SHEETFLOW_TOKEN = "sf_pat_替换为令牌"
SHEETFLOW_SUBJECT = "DEMO"
```

## WorkBuddy 和 Claude Desktop

在客户端的 MCP 配置中加入以下服务，也可以从令牌创建页面复制 JSON。已有其他服务时，将 sheetflow 合并到 mcpServers。桌面客户端找不到 node 时，请填写 node 的绝对路径。

```json
{
  "mcpServers": {
    "sheetflow": {
      "command": "node",
      "args": ["/absolute/path/v1/mcp/sheetflow-mcp.mjs"],
      "env": {
        "SHEETFLOW_URL": "http://127.0.0.1:8080",
        "SHEETFLOW_TOKEN": "sf_pat_替换为令牌",
        "SHEETFLOW_SUBJECT": "DEMO"
      }
    }
  }
}
```

重启客户端并调用 `sheetflow_get_schema` 查看可用主体及方案示例。默认地址为本机 8080 端口。默认主体可省略，此时在每次调用中指定 code。

检查源文件和版式会上传本机文件并将样本返回给客户端，请只选择允许共享的文件。试算和同步使用按数据源顺序排列的 `sourceFiles`，例如 `[["/data/订单.csv"],["/data/客户.xlsx"]]`。同步只保存个人草稿。更新时传入 draftId，未重新上传的槽位默认保留，同一槽位新上传的文件替换整组。打开返回的链接，用令牌所属账号核对后再发布。

## WorkBuddy 技能

本地模式下工作台地址只填到 `SHEETFLOW_URL`，不要附加 `/login` 或 `/api/mcp`。连接器选择本地 stdio，使用 Node 运行下载的脚本。远程模式请使用上方的专用端点。

在个人账号页下载 SheetFlow Skill，在 WorkBuddy「技能 → 添加技能 → 上传技能」导入 ZIP。源码位于 [SKILL.md](skills/sheetflow/SKILL.md)。连接器和技能需要分别配置。先发送“调用 sheetflow_get_schema，列出可用主体，不上传文件”，再用获准上传的样例试算。若只希望核对结果，请明确说“仅试算，不保存草稿”。

## 明细替换与成品核对

本地与远程均提供以下工具。沿用 dry_run 的 code、plan 和文件参数，分文件时传从 0 开始的 previewIndex。远程可以复用本人的 draftId。工具只读，不发布模板，不消耗正式流水号。

| 工具 | 用途 |
| --- | --- |
| sheetflow_analyze_regions | 参数同 inspect_layout，返回连续表头与合计标记推断的候选区、可疑合计范围 |
| sheetflow_render_preview | 按实际导出逻辑重建单份文件并预览每页前 100 行 |
| sheetflow_validate_formulas | 渲染时重算，检查公式错误与简单 SUM 合计范围，不能证明业务口径正确 |
| sheetflow_compare_reference | referenceFile 传单份历史 xlsx，远程也可用草稿的参考文件。按工作表名、坐标和缓存值比较，列出前 100 项及差异总数，不比较字体、公式文本和打印效果 |
| sheetflow_export_sample | 返回一份预览用 xlsx 的 Base64，文件最多 2 MiB |

原版式第 8 到 33 行为连续动态区且第 30 行为小计样式时，示例标注如下。保留原始坐标，区域覆盖整行，首行是明细样式，内部不能再标注其他位置。只支持无合并单元格的明细区。无数据保留一行。只有明确指定 replaceFormula 的标注才会覆盖该格原公式。总计应绑定到插入小计前的净额，避免重复汇总。

```json
[
  {"sheet":"往来明细","cell":"B8","mode":"rows","input":"流水","field":"摘要","endRow":33,"subtotalRow":30},
  {"sheet":"往来明细","cell":"E8","mode":"rows","input":"流水","field":"滚动余额","replaceFormula":true},
  {"sheet":"往来明细","cell":"E34","mode":"sum","input":"净额明细","field":"净额","replaceFormula":true}
]
```

## 大表迭代试算

先读 get_schema 的 limits 和 formula.functions。原有请求默认返回 full。推荐给 sheetflow_dry_run 传 preview="none"，只返回阶段和输出的名称、行数及核对报告。preview="selectedSheet" 需传 sheet 原名，rowLimit 限定每页前 1–100 行，含标题。validate=true 在同一份渲染样本上检查公式。传 referenceFile 可同时比较单份历史成品，远程可用 compare=true 读取草稿中的参考 xlsx。ok、audit.status、formulas.issueCount、comparison.differences 分别代表执行、数据核对、公式风险、值差异。

dry_run 和远程 get_draft 返回临时 planRef。下例在第 4 步更新筛选值，并只看一页。调用仍需 code 和草稿编号或原文件。后续工具可沿用最新返回的引用，无须重复发送完整方案。

```json
{
  "code": "DEMO",
  "draftId": "替换为个人草稿编号",
  "plan": {
    "baseRef": "替换为 planRef",
    "patch": [{"op":"replace","path":"/steps/3/arg","value":"01,11"}]
  },
  "preview": "selectedSheet",
  "sheet": "往来明细",
  "rowLimit": 34,
  "validate": true
}
```

patch 仅支持 steps、bindings、outputs 的数组、元素和元素字段，最多 64 个 add、replace、remove 顺序操作，索引从 0 开始。引用不包含文件权限，不直接保存草稿。每个服务进程最多保留 128 个引用，10 分钟过期，被淘汰或服务重启后请重传完整方案。

阶段缓存在内存中按账号、主体、日期、来源定义、文件顺序、文件名和内容摘要隔离。命中时复用源表和首个改动步骤之前的连续前缀，重新计算下游、输出、分文件和版式。reusedSources 与 reusedSteps 可用于判断实际命中。至多缓存两组、每组限 250 万个计算单元格，闲置 10 分钟或内存紧张时可被回收。文件仍需读取并校验摘要。

## 中文业务命名

本地和远程 MCP 的 dry_run 返回 namingIssues，列出从零开始的字段路径。试算成功仍可能有命名问题。同步时来源、步骤、if／calc／formula／reconcile 的新增列名和 group 汇总别名须包含中文，不能使用“步骤1”“筛选2”等占位名。业务代码可保留在中文名称中，如“筛选收款凭证（ZR）”。原表头、工作表名和 ledger 小计后缀不受此检查影响。

sync_draft 返回 NAMING_REQUIRED 时没有写入。按字段路径改名并同步修正引用，重跑试算，核对行数与金额后再用新 planRef 保存。已有草稿仍可打开和试算。
