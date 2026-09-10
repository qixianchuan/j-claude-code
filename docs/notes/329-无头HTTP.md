# 329 - 无头 HTTP SSE 服务(soloncode-ref 精读)

> 轮 I 学习输入。参照:`soloncode-ref/soloncode-cli/docs/run-headless-mode-http.md`
> (/web/run 端点设计)与 `run-headless-mode.md` 的 stream-json 事件形态。

## 1. 参照设计的本质

1. **同内核不同边界**:HTTP 版与 CLI 无头版共享同一执行内核,只是"写 stdout"换成
   "写 SSE emitter";事件体与 CLI stream-json 逐字节一致,客户端解析层零改动
2. **SSE 契约**:`data: {json}` 一行一个事件,事件序 system/init → assistant… → result;
   result/error 后连接关闭(一次性执行的 HTTP 映射)
3. **安全五条**:默认只绑 127.0.0.1、Bearer token 必须(无关闭选项)、permission-mode
   只能收紧、workspace 白名单、审计日志——"可远程驱动的执行引擎"边界先于功能
4. **退出码语义映射**:执行结论(超轮次/超预算)保持 200 + is_error,请求故障才 4xx/5xx

## 2. 落地到本项目(裁剪:单用户本机服务,不建 workspace 体系)

| 参照 | 本项目 |
|---|---|
| /web/run + PrintMode | `POST /run`:prompt(+可选 model),复用 `HeadlessRunner` 同一执行内核(headless -p 与 HTTP 逐字节同链路) |
| stream-json SSE | `data: {"type":"delta","text":...}` 逐段 → `data: {"type":"result",...}` 收尾关闭(简化事件模型,与 HeadlessRunner 回调同形) |
| loopback + token | `--serve` 只绑 127.0.0.1;token 取 `JCC_HTTP_TOKEN`(未设置则拒绝启动——不提供无鉴权模式,与参照口径一致) |
| 退出码映射 | 执行异常 → 200 + `{"type":"result","is_error":true}`;协议错(缺 prompt/鉴权失败)→ 400/401 |
| interrupt 端点 | 不做(单用户一次性执行,轮10 评估) |
| 并发/会话锁 | 单请求串行(synchronized):本机服务定位,避免多执行上下文交叉 |

## 3. 设计

- `cli/HeadlessHttpServer`(零依赖 JDK httpserver):`/health` GET 探活;
  `/run` POST `{"prompt":...}`,SSE 响应(`Content-Type: text/event-stream`),
  复用 `runHeadlessOnce` 的 provider/loop 组装;执行在独立虚拟线程,交换句柄回写
- 鉴权中间件:`Authorization: Bearer <JCC_HTTP_TOKEN>` 恒等校验,失败 401
- 与 headless -p 的复用:抽取 `headlessOnce(...)` 共用(print 模式写 stdout,serve 模式写 SSE)

## 4. 验收口径

- 无 token 未配置 → 启动拒绝;token 错 → 401
- `/run` 返回 SSE 流:delta 若干 + result 收尾;prompt 缺失 → 400
- `/health` 探活;测试用真实 httpserver 随机端口全链路覆盖
