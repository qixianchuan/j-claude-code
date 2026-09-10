# 343 - Dogfooding:三件套真机验证(轮17)

> 阶段四轮 2。对象:`--continue` / `--output-format stream-json` / `--json-schema` 真机链路。

## 1. 验证结论(真机,Anthropic 端点)

| 能力 | 命令 | 结果 |
|---|---|---|
| stream-json 协议 | `-p "只回复两个字:正常" --output-format stream-json` | ✅ 协议正确:`{"type":"system","subtype":"init",...}` 先行(session_id/model/version/tools 十工具全字段),后续事件按契约逐行;遇 HTTP 429 时发 `{"type":"error","error":...}` 事件而非崩溃退出——错误也走协议通道 |
| --continue 互斥 | `--continue -p "测试"` | ✅ 保护到位:明确报错"`--continue 与 -p/--print 暂不能同时使用: 请改用 --resume <id> -p <任务>`",不静默吞参 |
| --json-schema 本地校验 | `--json-schema "not-a-schema"` | ✅ 本地拒绝:"JSON Schema 文件不存在"(不发起网络请求);合法 schema 正常进入执行链(init 事件照发) |

## 2. 环境事实(如实记录)

- 测试中模型调用全部返回 HTTP 429:账户 org 余额耗尽(insufficient balance)——**环境问题,非代码缺陷**;错误信息完整透传到协议/输出,反向验证了错误路径
- 首轮 stream-json 调用在 429 前已产出合法 init 事件,协议面验证不受影响

## 3. 待续项

- 模型实际响应的完整三件套流(正常 case 的 assistant/result 事件)待账户充值后补验
- `--continue`(交互续聊)的会话复用同批补验

## 4. 教训

错误路径也是 dogfooding 的收获:429 期间恰好验证了"错误进协议通道(init 后 error 事件)、
本地校验先于网络请求、互斥参数明确报错"三条健壮性设计——不依赖账户状态就能完成大半验证。
