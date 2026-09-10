# 319 · dogfooding:sensenova 网关全链路验证(R379,round 379)

> 自用轮(2026-09-10)。依据:用户提供 sensenova 中转网关(notes/318 修复后的首次真机验证)。
> 凭据不入库:key/URL 仅会话内 env,笔记只记结论。

---

## 1. 验证结果:全链路可用 ✅

| 测试 | 配置 | 结果 |
|---|---|---|
| 纯对话 | `JCC_PROVIDER=openai` + `OPENAI_BASE_URL=https://token.sensenova.cn/v1` + `OPENAI_MODEL=sensenova-6.8-flash-lite` | ✅ "连接成功",JSON 契约正确(stopReason/text),耗时 ~2.4s |
| 工具调用 | 同上,任务="读 pom.xml 前 5 行报 artifactId" | ✅ 模型正确发起 Read 工具→执行→读结果→答对 `j-claude-code`(exit=0) |

- **定性**:jcc 的 OpenAI 兼容路径(含工具调用 function calling)在第三方网关上真实可用;此前 403 谜底=该 key 是 sensenova 格式,发往官方 api.anthropic.com 自然被拒——与 notes/318 修复形成完整闭环(正确用法=JCC_PROVIDER=openai,而非 ANTHROPIC_BASE_URL);
- dist 里 R316 旧 jar 即可跑通,无需重建。

## 2. 新摩擦点(记录,不本轮修)

| # | 现象 | 初步定性 |
|---|---|---|
| G1 | **工具轮极慢**:单轮工具调用 203s(纯对话仅 2.4s) | 需分辨:网关侧慢(sensenova-6.8-flash-lite 推理/排队)vs jcc 侧(工具结果回传后流式读取等待)。下一轮用 curl 直连网关测同请求即可定位;若为网关固有则记录"模型选择建议",非代码缺陷 |
| G2 | flash-lite 模型对工具 schema 的遵循度尚可,但多轮复杂任务建议换更强模型再测 | 使用建议,非缺陷 |

## 3. 验证

- mvn test 452/0 全绿(纯记录轮);真机两测 exit=0。
