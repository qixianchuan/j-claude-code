# 364 - Anthropic 提示词缓存语义(轮 R426,阶段十 G53 学习)

> 阶段十段一。参照:Gemini CLI 的 Token Caching 文档、Aider 的 `--cache-prompts` +
> `--cache-keepalive-pings`、Anthropic 官方 prompt caching 文档口径(notes/363 §1)。

## 1. 参照设计的本质

1. **缓存的是"前缀"**:Anthropic 的 prompt caching 按**前缀匹配**命中——请求的
   system + tools + 消息历史中,从开头起未变化的部分才可能命中。会话越长,
   固定前缀占比越大,省得越多。
2. **断点必须显式声明**:在内容块上标 `cache_control: {"type":"ephemeral"}`,
   最多 **4 个断点**。断点处之前的全部前缀参与缓存。默认不标 = 完全不缓存。
3. **计费三档**(官方公布比率,随单价表走):
   - `input_tokens`:未缓存的输入,全价
   - `cache_creation_input_tokens`:写入缓存的输入,**1.25×** 输入价
   - `cache_read_input_tokens`:命中缓存的输入,**0.1×** 输入价
   - 三个字段**互不包含**:命中 1M token 的请求,`input_tokens` 不含这 1M。
4. **TTL 5 分钟**:5 分钟内同前缀再次请求才命中;Aider 的 keepalive pings
   就是为续命——本仓不做 ping(长会话本身就在持续请求),记录取舍。
5. **最小可缓存长度**:太短的前缀不缓存(官方 1024/2048 token 起)。
   短请求开了也白开,但无害——由"默认关"规避误导。

## 2. 落地到本项目

| 项 | 决策 |
|---|---|
| 开关 | `JCC_PROMPT_CACHE=1` 显式开启,**默认关**——严格网关可能对未知字段 400(notes/337 的 stream_options 先例),不能把既有可用配置搞挂 |
| 断点位置(共 3 个 ≤ 4) | ① system 文本块;② 最后一个 tool 定义;③ 最后一条消息的最后一个内容块——静态前缀(system+tools)+ 滚动前缀(对话历史)各覆盖到 |
| OpenAI 侧 | **不加任何字段**:OpenAI 的缓存是服务端自动的(按前缀,>1024 token),无需协议改动——双 Provider 中立不破 |
| usage 解析 | `message_start` / `message_delta` 的 `cache_read_input_tokens` 与 `cache_creation_input_tokens` → `Usage` 新字段(未知态 -1,与既有口径一致) |
| 成本 | 命中 0.1×、写入 1.25×(官方比率,代码里是**乘数常量**不是价目表——价目仍走 JCC_PRICE_*_PER_MTOK 可配置) |

## 3. 刻意取舍

- **不做 keepalive pings**:后台定时发空请求续缓存,省的钱可能抵不过 ping 本身的费用与复杂度
- **不做 TTL/断点数量可配**:4 断点/5 分钟是服务端语义,配置了也改变不了
- **默认关而不是默认开**:见上,网关兼容优先;文档里写清"官方端点建议开"
- **估算路径不带缓存**:供应商没回 usage 时(估算),缓存命中无从得知,只记实测侧
