# 318 · dogfooding:ANTHROPIC_BASE_URL 自定义端点支持(R378,round 378)

> 自用轮(2026-09-10)。依据:用户选定"实际自用找需求";首个 dogfooding 实测(jar headless)。

---

## 1. 实测过程与摩擦清单

| # | 摩擦/发现 | 定性 |
|---|---|---|
| F1 | `-p` 任务实测报 **HTTP 403 Request not allowed**(当前 key 被官方端点拒绝——中转/受限 key 场景) | 环境限制,非缺陷 |
| F2 | 403 后退出码核验:jcc 实际 **exit=1**(CI 正确);首轮"exit=0"是审查命令自身管道取 tail 退出码所致,**误报排除** | 无缺陷 |
| F3 | **Anthropic 端点硬编码**(`API_URL` 常量,fromEnv 无覆盖),而 OpenAI 侧早有 `OPENAI_BASE_URL`——中转 key 用户无法自用 | **真需求,本轮修复** |
| F4 | help 版本横幅自称"v0.5 亮点"(jar 内旧文案 vs pom 0.4.0/SRS v0.35) | 观察项:jar 是 R316 旧产物,重建后自然消除;顺手核对下次 release 覆盖 |

## 2. 修复(F3):ANTHROPIC_BASE_URL 支持

- `AnthropicProvider.endpointFor(String)`(包私有静态,可测):三种兼容写法——主机根补 `/v1/messages`、含 `/v1` 补 `/messages`、完整 `/messages` 端点原样;尾斜杠剥离;null/空白回落官方 API_URL;
- `fromEnv` 读 `ANTHROPIC_BASE_URL`(与 `OPENAI_BASE_URL` 配置对称,命中 notes/317 候选 C2 的中转网关场景——C2 就此关闭);
- private 带端点构造器复用既有测试注入构造器(零重复建 HTTP 客户端逻辑);
- 守护测试 `endpointForResolvesBaseUrls`(6 断言:null/空白/主机根/含 v1/完整端点/多尾斜杠);
- 测试基线:451→**452**(+1),全绿 BUILD SUCCESS。

## 3. 文档同步

- SRS 状态行补"ANTHROPIC_BASE_URL 自定义端点(notes/318)";README 环境变量段补一行;笔记实测 297→298(写入 318 后)。

## 4. 验证

- mvn test 452/0 全绿;真机 403 复现路径保留(等中转端点可用后再验全链路对话)。
