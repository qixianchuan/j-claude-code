# 375 - WebFetch 工具(轮 R438,阶段十 G57)

> 学自 Claude Code WebFetch 与 Gemini CLI Web Fetch。动机:模型能自己查文档/issue/博客,
> 不再依赖用户贴内容。

## 1. 落地面

| 组件 | 职责 |
|---|---|
| `tool.WebFetchTool`(新) | GET 拉取 → HTML 粗提取 → 限额输出;readOnly=false(出网默认询问,allow 规则可放行常用域) |
| 复用基建 | 代理(ProxySettings)/连接与响应头超时(Timeouts)——G12/G13 的直接受益者,本工具零新增网络配置 |

## 2. 设计口径

- **零依赖粗提取,不承诺保真**:正则剥 script/style → 块级标签转行 → 剥剩余标签 →
  解码常用实体(具名+数字/十六进制,未知实体保留原样不吞内容)→ 折叠空行。
  文档/博客/issue 这类正文为主的页面够用;重脚本渲染页如实报"无可提取正文"
- **体积三道防线**:响应体最多读 2MB;正文输出默认 20000 字符(maxChars 可调,下限 200
  防无意义微抓取,上限 100000);超限截断带标注
- **非 2xx 可读报错**:状态码+响应体前 500 字符进 ToolException(模型能看到 404 页面说什么)
- **仅 http/https**:file: 等scheme 明确拒绝(HttpClient 本也不支持,给可读错误而非堆栈)

## 3. 验收

- WebFetchToolTest 6 例(本地 HttpServer 全链路):HTML 提取(script/style 剥离、
  实体解码、title 提取)/纯文本直通/非 2xx 可读报错/非 http scheme 拒绝/
  空页可读错误/maxChars 截断
- 工具总数 11 → 12(defaultTools 10 + task + todo)
