# 64 · MCP OAuth2.0 基础学习(round 66)

> 学习记录(2026-09-08)
> 目的:理解 MCP OAuth2.0 发现流程,为未来实现做准备。

---

## 1. MCP OAuth2.0 概述

MCP OAuth 是 MCP 协议的可选认证层(官方 spec 支持):
- **Server-Initiated**: server 在响应中发送 `WWW-Authenticate: Bearer` 头
- **Client Discovery**: client 检测到 401 → 发现 authorization endpoint → 重定向用户授权
- **Token Exchange**: 用户授权后 client 用 code 换 access_token
- **后续请求**: 带 Bearer token 访问 MCP server

## 2. 当前项目状态

| 维度 | 现状 |
|---|---|
| MCP HTTP 传输 | 已实现(POST SSE + GET 下行流) |
| 认证 | 无——所有 HTTP 请求无 auth |
| OAuth 2.0 | 未实现(A1 级待办) |

## 3. 实现路径(草案)

| # | 步骤 | 复杂度 |
|---|---|---|
| 1 | HttpTransport 检测 401 + WWW-Authenticate 头 | 低 |
| 2 | 解析 authorization endpoint URL | 低 |
| 3 | 重定向用户到浏览器授权(pwntool 或 localhost callback) | 中 |
| 4 | 用 authorization code 换 access_token | 低 |
| 5 | 后续请求带 Bearer header | 低 |

## 4. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 范围控制 | 本轮只做学习笔记,不写代码(MCP OAuth 是大功能) |
| D2 | Token 存储 | 内存缓存(不落盘;用户退出即清除) |
| D3 | 回调方式 | localhost HTTP server 接收 code(PKCE flow) |
| D4 | 刷新 | access_token 过期时用 refresh_token 自动刷新 |

## 5. 学习收获

- MCP OAuth 是 MCP 协议的可选层,不是必须的
- 当前项目所有 MCP server 假设无认证(开发环境足够)
- 实现 MCP OAuth 需要浏览器交互,CLI 环境下需要 localhost callback
- 未来实现时,HttpTransport 是主要改造点(添加 Bearer header)
