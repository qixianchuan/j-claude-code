# jClaudeCode

A **terminal AI coding agent written in Java** — a Java-flavored "Claude Code":
it works inside your local repository and autonomously loops over
"reason → call tools → observe results" to read code, make precise edits,
and run commands/tests for you.

> **Status: v0.1 skeleton (compiles and runs locally).**
> This project is docs-first and learning-driven: requirements live in the
> SRS, design decisions in ADRs, and the learning inputs in study notes.
> See [docs/PLAN.md](docs/PLAN.md) for the roadmap.

## Features (v0.1)

- **Agent loop**: streaming conversational loop where the model calls tools
  until the task is done; `max_turns` guard and Ctrl+C interruption
- **Six tools**: `Bash`, `Read`, `Edit` (read-before-write + mtime check),
  `Write`, `Glob`, `Grep`
- **Permission gate**: read-only actions auto-approved; writes/commands ask
  by default; `--dangerously-skip-permissions` to bypass (with a warning)
- **Session persistence**: every message is appended to a JSONL transcript
  under `~/.jcc/projects/...` before the next turn
- **Provider abstraction**: `ChatProvider` interface (Anthropic and
  OpenAI-compatible adapters; the latter works with DeepSeek/local Ollama via
  `JCC_PROVIDER=openai` + `OPENAI_BASE_URL`)
- **Headless reserved**: `-p` runs one task and prints JSON (writes denied
  by default), ready for CI

## Quick start

Requires JDK 21+ and Maven 3.9+.

```bash
mvn -q -DskipTests package            # builds target/jcc.jar
export ANTHROPIC_API_KEY=sk-ant-...   # API key from env only
java -jar target/jcc.jar              # interactive mode
java -jar target/jcc.jar -p "summarize this repository"
java -jar target/jcc.jar --dangerously-skip-permissions
```

Env vars: `ANTHROPIC_MODEL` (default `claude-sonnet-4-6`), `JCC_PROVIDER`
(`anthropic` | `openai` with `OPENAI_API_KEY`/`OPENAI_BASE_URL`/`OPENAI_MODEL`).

## Documentation

New here? Start with [ARCHITECTURE](docs/ARCHITECTURE.md) → [Development guide](docs/开发指南.md) → [SRS](docs/srs.md) → [ADRs](docs/design/).

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — layering & package duties, full request/data flow,
  concurrency model, key invariants, known trade-offs
- [docs/开发指南.md](docs/开发指南.md) — build/test/debug, how to add a tool / provider / transport /
  slash command, coding standards, pre-commit checklist *(Chinese)*
- [docs/srs.md](docs/srs.md) — Software Requirements Specification (v0.8)
- [docs/design/](docs/design/) — ADR-001..011 (data model, provider abstraction, tool/permission
  framework, compaction, MCP client, GraalVM, fullscreen TUI, MCP HTTP transport, MCP
  resources/prompts, system-prompt layering)
- [docs/notes/](docs/notes/) — study notes 00..31 (concepts, compaction & tool contracts, official
  permissions, MCP transports, TUI testing, bash timeout, tool search, parallel tool execution, …)
- [docs/代码审查报告-2026-09-07.md](docs/代码审查报告-2026-09-07.md) — code review: JDK 21
  compatibility, test coverage, coding standards *(Chinese)*

## Layout

`Main` / `cli/` console + headless + resume · `loop/` agent loop, compaction, token estimation ·
`llm/` `ChatProvider` + Anthropic & OpenAI-compatible adapters · `model/` neutral messages ·
`session/` JSONL persistence · `tool/` tool framework + permission gate + 8 built-in tools ·
`mcp/` MCP client (stdio / Streamable HTTP / legacy HTTP+SSE) · `tui/` fullscreen renderer.
