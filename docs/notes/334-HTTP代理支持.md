# 334 - HTTP 代理支持(soloncode-ref 精读)

> 阶段三 轮2。参照:`soloncode-ref` 的 `ProxyConfig` 与 `GeneralGroupDo.proxy*`
> (`UPDATE_LOG` 中"HTTP 代理支持"条目)。

## 1. 参照设计的本质

1. **代理是企业内网的一票否决项**:soloncode 把 proxy 放在 `GeneralGroupDo` 的通用配置里,
   与重试/超时同层——说明它被当成"出网基础设施"而不是某个功能的附属选项
2. **区分 http / https 两套代理**:不是配置一个"全局代理"了事
3. **有 NO_PROXY 白名单**:内网域名直连,否则所有流量都绕代理会变慢甚至不通

## 2. 落地到本项目(`dev.jclaudecode.net.ProxySettings`)

| SolonCode 概念 | 本项目对应 |
|---|---|
| `GeneralGroupDo.proxy*` | 环境变量 `JCC_{HTTP,HTTPS,NO}_PROXY`,兼容通用 `http_proxy`/`HTTP_PROXY`/`no_proxy` |
| 代理作用面 | LLM 两个 Provider + `/models` 模型发现 + MCP HttpTransport + MCP OAuth 换 token(共 6 处 HttpClient) |
| NO_PROXY | 逗号分隔;支持精确主机名、`.后缀` 域后缀、`*` 全直连 |

**刻意取舍**:

- **回环地址恒直连(硬规则,不受 NO_PROXY 影响)**:`--serve` 的 127.0.0.1 与
  MCP OAuth 的 localhost 回调如果被代理拦下会直接连不通。这类"配了代理反而把本机搞挂"
  的事故不值得让用户自己发现。
- **未配置时回落 `ProxySelector.getDefault()`**:不配置 ≠ 强制直连,
  JVM 自带的 `-Dhttp.proxyHost` 之类系统属性应继续生效。
- **不支持代理认证**:`user:pass@host` 形式能解析(不至于报错),但凭据会被丢弃——
  本仓库的纪律是凭据不落任何地方,与其半吊子支持不如明确不支持。
- **不引入第三方依赖**:JDK `HttpClient.Builder.proxy(ProxySelector)` 原生支持,零依赖。

## 3. 验收

- 解析形态覆盖 `host:port` / `scheme://host:port` / 带凭据 / 带路径 / IPv6 字面量;
  非法输入(非数字端口、只有凭据、端口越界)返回 null 而不是抛异常
- https 目标走 https 代理、http 目标走 http 代理;只配 http 时 https 目标**不被**硬塞
- 回环(127.0.0.1 / localhost / [::1])恒直连;NO_PROXY 精确 + 后缀 + `*` 生效
- 未配置 → 返回 JVM 默认选择器;`JCC_` 前缀优先级高于通用名
- +10 用例(`ProxySettingsTest`)
