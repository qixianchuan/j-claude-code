# jClaudeCode — Terminal AI Coding Agent (Java)

[![Java 21](https://img.shields.io/badge/Java-21-blue)](https://openjdk.org/projects/jdk/21/)
[![Maven](https://img.shields.io/badge/Maven-3.9+-orange)](https://maven.apache.org/)
[![GraalVM Native](https://img.shields.io/badge/GraalVM-Native-green)](https://www.graalvm.org/)

A **terminal AI coding agent written in pure Java** — a Java-flavored "Claude Code":
it works inside your local repository and autonomously loops over
"reason → call tools → observe results" to read code, make precise edits,
and run commands/tests for you.

> **Status**: v0.9 · 0.9.0 · 2926 tests (2922 passing / 4 skipped) · 430 study notes ·
> native exe 57.4MB (0.5.0 build, hot start 47-70ms)
>
> This is a **docs-first, learning-driven** project: requirements in the
> [SRS](docs/srs.md), design decisions in [ADRs](docs/design/),
> learning inputs in [study notes](docs/notes/), per-iteration details in the
> [engineering log](docs/工程记录-迭代过程.md).

## Feature overview

| Category | Capabilities |
|---|---|
| **Interaction** | REPL + fullscreen TUI · mid-run steering · multi-line input (Alt+Enter / bracketed paste / REPL continuation) · ESC cancels the current turn mid-run (instant in model stream; at tool boundaries for the tool phase — Bash can be interrupted and its process tree killed; partial output kept) |
| **Slash commands** | /rewind /restore /todo /tasks (with kill) /sessions (note/search/soft-delete) /export /effort /goal /models /status /usage /mode /history /init /theme /help and more, 28 in total (full list below) |
| **Input & knowledge** | @file mention expansion + image attachments (`@shot.png` / `@img:path`) · skills & custom commands · long-term memory · layered JCC.md conventions · permission audit log (off with JCC_AUDIT=0) |
| **Sub-agents & hooks** | task sub-agents (serial/parallel/custom roles) · lifecycle hooks, six events (PreToolUse block / PostToolUse / Stop / UserPromptSubmit / PreCompact / SessionStart) |
| **Protocol & integration** | headless 3 formats (text/json/stream-json) + --continue + --json-schema · --serve HTTP SSE · MCP (stdio/HTTP) · OAuth (PKCE+state) · WebFetch · WebSearch · Bash background tasks |
| **Safety & permissions** | permission modes (acceptEdits/sandbox) · Bash hardening · project-level hooks/MCP/prompts require two-step trust authorization (/trust-hooks /trust-mcp /trust-prompts) + subprocess env sanitization — configs shipped with a repo are NOT executed by default |
| **Robustness** | HTTP proxy · tiered timeouts + SSE idle watchdog + per-turn total-duration cap · usage/budget circuit breaker + prompt caching (JCC_PROMPT_CACHE) · file checkpoints /restore |
| **Quality & evolution** | external review P0/P1 and all P3 leftovers closed, multiple re-review rounds (R493~R502, R517~R520) · **whole-project staged batch re-review closed out (four faces) plus two follow-up rounds** — R541~R544: security & permissions / loop & tools / LLM·network·MCP / interaction & session, P0×2 + P1×10 + P2×22 + P3×23 all fixed, every batch with mutation verification; R545~R546 collapsed four disciplines into single exits enforced by `SingleExitDisciplineTest` in CI · phases 10-12 complete (notes/378~395) + candidate-pool promotion batch (notes/396; only PreToolUse rewrite and REPL history recall remain in pool) |

---

## Table of contents

- [Feature overview](#feature-overview)
- [Quick start](#quick-start)
- [Installation & build](#installation--build)
- [Usage](#usage)
  - [Interactive mode](#interactive-mode)
  - [Headless mode](#headless-mode)
  - [Slash commands](#slash-commands)
  - [Permissions](#permissions)
  - [Model switching](#model-switching)
- [Core features](#core-features)
  - [14 built-in tools](#14-built-in-tools)
  - [Extension mechanisms](#extension-mechanisms)
  - [MCP integration](#mcp-integration)
  - [Session management](#session-management)
  - [Auto compaction](#auto-compaction)
  - [Fullscreen TUI](#fullscreen-tui)
- [Known limitations](#known-limitations)
  - [Coverage is not verification](#coverage-is-not-verification)
  - [Project content trust gates](#project-content-trust-gates)
- [Configuration reference](#configuration-reference)
  - [Environment variables](#environment-variables)
  - [Project configuration](#project-configuration)
  - [Exit codes](#exit-codes)
- [Architecture overview](#architecture-overview)
- [Documentation map](#documentation-map)
- [Roadmap](#roadmap)
- [License](#license)

---

## Quick start

### Prerequisites

- **JDK 21+** (OpenJDK or GraalVM 21.0.12+ recommended)
- **Maven 3.9+**

### Three steps

```bash
# 1. Build
cd j-claude-code
# Uses the repo's own Maven Wrapper (no pre-installed Maven needed; on Windows use mvnw.cmd)
./mvnw -q -DskipTests package

# Integrity check (optional): release bundles ship sha256sums.txt
# Linux/macOS/Git Bash:
sha256sum target/jcc.jar
# Windows PowerShell: Get-FileHash target\jcc.jar -Algorithm SHA256
# Windows cmd:         certutil -hashfile target\jcc.jar SHA256

# 2. Set API key (pick one)
export OPENAI_API_KEY=sk-xxx        # OpenAI-compatible
export OPENAI_BASE_URL=https://...  # compatible endpoint
export ANTHROPIC_BASE_URL=https://...  # custom Anthropic endpoint (gateway/proxy, optional)
export OPENAI_MODEL=gpt-4o-mini
export JCC_PROVIDER=openai

# 3. Launch
java -jar target/jcc.jar
```

### Quick examples

```bash
# Interactive mode: type tasks directly after launch
java -jar target/jcc.jar

# Show version
java -jar target/jcc.jar --version

# Headless: single task, JSON output
java -jar target/jcc.jar -p "list Java files under src/main"

# Headless streaming event stream (jq-friendly; event shapes aligned with Claude Code)
java -jar target/jcc.jar -p "analyze code quality" --output-format stream-json \
  | jq -r 'select(.type=="result") | .result'

# Continue the most recent session of this project
java -jar target/jcc.jar --continue

# Resume an existing session
java -jar target/jcc.jar --resume <session-id-or-path>

# Read-only plan mode (no file modifications)
java -jar target/jcc.jar --plan "analyze project architecture"

# Custom system prompt (overrides the built-in default)
java -jar target/jcc.jar --system-prompt ./my-prompt.txt

# Run commands directly (skips permission prompts)
java -jar target/jcc.jar -p "run mvn test" --dangerously-skip-permissions
```

---

## Installation & build

### From source

```bash
git clone https://gitee.com/qixianchuan/j-claude-code.git
cd j-claude-code

# Build the JAR (shaded, ~5.30MB; measured 5,296,585 B)
./mvnw -q -DskipTests package

# Run tests (2926 cases, 4 skipped)
./mvnw test
```

> **About `mvnw`**: this repo ships the Maven Wrapper; the Maven version is pinned
> by `.mvn/wrapper/maven-wrapper.properties` (3.9.11). Using `./mvnw` (Windows:
> `mvnw.cmd`) instead of a bare `mvn` means no local Maven install is required and
> results can't diverge by Maven version. If Maven is already installed, `mvn test`
> works just as well. On Linux/macOS, run `chmod +x mvnw` once if you get
> `Permission denied`.

### GraalVM native binary

```bash
# Requires GraalVM JDK (native-image) + VS2022 Build Tools (Windows) / gcc (Linux)
./mvnw -Pnative -DskipTests package
# Produces target/jcc.exe (~57.4MB, hot start 47-70ms)
```

> Windows one-shot helper (sets up MSVC env + native-image + Maven):
> `build-native.bat` at repo root (pure ASCII on purpose — see docs/notes/346).

### Environment template

```bash
# Copy the template and fill in keys
cp .env.example .env
source .env
```

Full variable reference under [Configuration > Environment variables](#environment-variables).

---

## Usage

### Interactive mode

After launch you get an interactive REPL:

```bash
# Type a task directly
you> optimize the formatting of README

# Show all commands
you> /help

# Show current model
you> /model

# Switch model
you> /model gpt-4o-mini

# Manually compact context
you> /compact

# Exit
you> /exit
```

**UI notes**:
- **Block mode** (default): one colored section per message, tool lines indented
- **Fullscreen TUI** (real tty): JLine3 fullscreen rendering, ↑↓/PgUp/PgDn scrolling; ESC quits when idle, cancels the current turn when busy
- Mid-run steering: while a task is running, type a line — it lands in the steer
  mailbox and takes effect on the next reasoning turn
- Disable color: `JCC_ANSI=0`
- Disable fullscreen TUI: `JCC_TUI=0`

### Headless mode

For CI/CD or scripting:

```bash
# Basic usage
java -jar target/jcc.jar -p "analyze project structure and generate architecture doc"

# When autonomous file edits are needed (dangerous!)
java -jar target/jcc.jar -p "fix the typo in README" \
  --dangerously-skip-permissions

# Choose model
java -jar target/jcc.jar -p "task" --model gpt-4o-mini
```

**Output formats** (`--output-format`): `text` (default) / `json` / `stream-json`
(line-delimited events: `system/init`, `assistant`, `result`, `error` — shapes
aligned with Claude Code for `jq` interop). Plus `--continue` (resume latest
session of this project) and `--json-schema` (validate the final answer against
a local JSON Schema).

### Slash commands

| Command | Usage | Description |
|---|---|---|
| `/exit` | `/exit` | Quit interactive mode (`/quit` is an alias) |
| `/model` | `/model` | Show current model, token usage, available models |
| `/model` | `/model <name>` | Switch model (session & history preserved) |
| `/models` | `/models` / `/models <name>` | Fetch available models from endpoint / switch (same as `/model <name>`) |
| `/compact` | `/compact` | Manually compact context (summary + token stats) |
| `/clear` | `/clear` | Clear session context and reset the transcript (irreversible) |
| `/rewind` | `/rewind [N]` | Rewind the last N user turns and all their artifacts (default 1; irreversible; whole tool_use/tool_result chains) |
| `/goal` | `/goal <condition>` | Start continuous execution (default cap 10 iterations; `/goal status\|pause\|resume\|stop` to control — control commands stay available while it runs; `JCC_GOAL_VALIDATE_CMD` for an objective validation command) |
| `/status` | `/status` | Status overview (provider/model, permission mode, session, context usage; goal progress when active) |
| `/usage` | `/usage [--detail [all] \| --rebuild]` | Session usage & cost (measured/estimated split; costs need `JCC_PRICE_*_PER_MTOK`); per-call records persist in the session transcript, `--detail [all]` lists them and `--rebuild` regenerates the per-session derived ledger view (under the global data dir; unknown token fields show `?`) |
| `/mode` | `/mode [mode]` | Permission mode: `default` / `acceptEdits` (edits auto-approved, Bash still asks) / `sandbox` (read-only + workspace writes) |
| `/plan` | `/plan` | Enter/exit plan mode (read-only exploration) |
| `/theme` | `/theme [plain\|default]` | Switch theme and persist it to `.jclaudecode/settings.json` (works in both REPL and TUI; TUI applies immediately) |
| `/init` | `/init` | Create the `.jclaudecode/` skeleton (`settings.json` + `skills/` `commands/` `agents/`) and `.mcp.json` |
| `ToolSearch` | `ToolSearch <keyword>` | Search tool capabilities (by name/description) |

### Permissions

**Interactive four-way decision**:
| Key | Meaning |
|---|---|
| `y` | Allow once |
| `s` | Allow for this session (same command + main-arg combo) |
| `p` | Allow permanently (Bash only, written to project settings) |
| `n` | Deny |

**Rule layering**:
```
<JCC_HOME|home>/.jclaudecode/settings.json   # global
<project>/.jclaudecode/settings.json         # project-level (lists merged, deny wins)
```
Reads prefer the new locations and fall back to the legacy `~/.jcc/settings.json` /
`<project>/.jcc/settings.json`; writes always go to `.jclaudecode/` (dual-read, single-write).

**Rule format**:
```json
{
  "permissions": {
    "deny": ["Bash(rm -rf *)"],
    "allow": ["Bash(git commit*)", "Bash(npm test*)"]
  }
}
```

**Skip permissions**: `--dangerously-skip-permissions` (CI / trusted environments only!)

### Model switching

```bash
# At startup
java -jar target/jcc.jar --model gpt-4o-mini

# In-session
you> /model claude-sonnet-4-6
you> /model gpt-4o-mini

# Current model + token usage
you> /model
```

After switching, the current token usage percentage is shown so you can gauge
context-window pressure.

---

## Core features

### 14 built-in tools

| Tool | Description | Key params |
|---|---|---|
| `Bash` | Run shell commands | `command` (req), `timeout` (default 120s, max 600s), `background` (true = background: returns task id + log path immediately, not bound by timeout) |
| `Read` | Read file / list dir | `file_path` (req), `offset`, `limit` |
| `Edit` | Exact string replacement in file | `file_path`, `old_string`, `new_string` |
| `Write` | Create/overwrite file | `file_path`, `content` |
| `Glob` | Find files by pattern | `pattern` (req), `path` |
| `Grep` | Regex search file contents | `pattern` (req), `path`, `max_results` |
| `RepoMap` | Repository structure map (ordered by last-modified; truncated at whole-file granularity, first block always kept) | `path` (default "."), `max_tokens` (default 1024, max 8192; truncated with a marker when exceeded) |
| `memory` | Long-term memory read/write | `action` (read/append), `scope` (project/global), `content` |
| `Todo` | Task list maintenance (add/update/list/remove; three states pending/in_progress/completed) | `action` (req), `text`, `id`, `status` |
| `WebFetch` | Fetch web page as plain text (strips scripts/styles/tags; network egress asks by default; loopback/intranet/metadata endpoints denied, redirects re-checked per hop) | `url` (req), `maxChars` (default 20000, max 100000) |
| `WebSearch` | Web search (keyless DuckDuckGo by default; `JCC_WEBSEARCH_BASE_URL` for self-hosted; egress asks by default) | `query` (req) |
| `task` | Dispatch read-only sub-agent subtask | `prompt` (req), `subagent` (role name, default `explore`) |
| `Goal` | /goal continuous-execution checker (registered when goal mode activates; checks exit condition each turn) | `status` (req: status/pause/resume/stop) |
| `ToolSearch` | Search tool capabilities | `query` (req) |

`memory` and `ToolSearch` come from the built-in registry; `task` is registered
once the provider is ready.

**Parallel execution**: multiple read-only tools in one turn run concurrently on
virtual threads, write tools stay serial, results are filled back in original order.

### Extension mechanisms

Three file conventions; global dir `~/.jclaudecode/`, project dir
`<project>/.jclaudecode/` (**project overrides global on name clash**):

| Capability | Path | Effect |
|---|---|---|
| Skills | `skills/<name>/SKILL.md` | frontmatter carries `name`/`description`; catalog injected into the system prompt, body Read on demand by the model |
| Custom commands | `commands/<name>.md` | body is the prompt template; typing `/<name> [args]` expands it into a user message |
| Sub-agent roles | `agents/<name>.md` | frontmatter carries `description`, body is the role's extra instructions; selected via the `task` tool's `subagent` param |

Sub-agent role example:

```markdown
---
description: Strict code reviewer — only points out problems, never praises
---
You are a strict code reviewer. List problems one by one (file:line + reason +
suggestion); mark uncertain ones as "to confirm". No praise, no code changes.
```

```bash
# The model can then dispatch:
#   task(subagent="reviewer", prompt="review PermissionGate for bypass risks")
```

Parsing is fault-tolerant: missing dirs / broken files are skipped, never fatal.
Custom roles **change prompts, not capabilities** — sub-agent toolsets are
always statically restricted to read-only Read/Glob/Grep/RepoMap; a role file
cannot escalate privileges.

### MCP integration

jClaudeCode supports full MCP (Model Context Protocol) integration:

```json
// .mcp.json
{
  "mcpServers": {
    "github": {
      "command": "npx",
      "args": ["@modelcontextprotocol/server-github"]
    },
    "filesystem": {
      "url": "http://localhost:8080/mcp",
      "headers": {"Authorization": "Bearer xxx"}
    }
  }
}
```

**OAuth**: protected endpoints returning 401 trigger the OAuth authorization
flow — localhost callback captures the code, exchanges tokens, attaches Bearer
headers; refresh_token is used for silent refresh. PKCE + `state` CSRF
validation on the authorize/callback pair.

**Transports**:
- **stdio**: process stdin/stdout
- **Streamable HTTP** (new): POST SSE stream, mid-stream notifications tolerated
- **HTTP+SSE** (legacy): auto-downgraded on probe

**MCP features**:
- ✅ Tools — tool calls (auto-wrapped as local tools)
- ✅ Resources — resource reads (wrapped as read-only tools)
- ✅ Prompts — prompt consumption (wrapped as tools)

**Config**: `.mcp.json` at project root; `/init` generates the template.

### Session management

**Auto persistence**: every message is written to JSONL first:
```
~/.jcc/projects/<project>/<session>.jsonl
```

**Resume**:
```bash
java -jar target/jcc.jar --resume <session-id-or-path>
```

Output: `[resumed] path: N messages (M compactions), session age: D days`

**Auto segment hint**: when the transcript exceeds the threshold
(`JCC_SESSION_MAX_LINES`, default 500), it prompts for `/compact`.

**Stale session hint**: sessions older than `JCC_SESSION_OLD_DAYS` (default 30)
prompt `/compact` or a fresh session on resume.

### Auto compaction

When the context window is exceeded, compaction triggers automatically
(micro-compaction → full LLM summary):

```
[compacted] 1234 → 567 tokens (54% saved)
  before: implemented MCP HTTP transport and SSE downgrade...
  after:  project has full MCP transport (both legacy and new HTTP modes)...
```

Manual trigger: `/compact`

### Fullscreen TUI

Default on real tty:
- **Keys**: ↑↓/PgUp/PgDn scroll, Ctrl+L redraw, ESC quits when idle (cancels the current turn when busy);
  while a goal is running, `/goal status|pause|stop` stays available and typed text steers the run
- **Permission prompts**: approval panel pops up on tool calls
- **Goal progress**: persistent status segment in the header line
  (`goal:PURSUING 3/10`) while a goal is active
- **Theme**: `/theme` switches palette, persisted to `.jclaudecode/settings.json`
- **Fallback**: `JCC_TUI=0` or non-tty auto-falls back to block CLI

---

## Known limitations

### Coverage is not verification

All 2926 tests run green (2922 passing, 4 skipped) and the JaCoCo gate enforces BUNDLE ≥75% (89.6% instruction coverage), yet the
2026-10-01 review still found a defect that left **every** Anthropic streaming
tool call without its arguments (`e305787`).

`AnthropicProvider` concatenated the `input:{}` from `content_block_start`
(official docs call it a **placeholder**) with the following
`input_json_delta` fragments, producing `{}{"path":"a.txt"}`. Jackson's
`readTree` does **not** reject that — it parses the leading `{}` and silently
ignores the trailing content.

It stayed green because `input_json_delta` / `thinking_delta` appeared **0
times** in the test suite. All 82 existing `"tool_use"` assertions live
**downstream** (AgentLoop constructs objects directly), so nothing ever
exercised the **upstream** "parse into a ContentBlock" path.

So do not judge a blind spot by a class's coverage percentage — check whether
the **protocol literals at the assembly points** ever appear in tests.

A sibling failure mode found while fixing one (R546): **a test that can never go red**.
A test written for "a stream frame with a missing `index` must not be merged into
block 0" stayed green no matter how the implementation was broken — Jackson's
`readTree` takes the first JSON value and ignores trailing content, so the polluted
and clean shapes were indistinguishable. The fix was to drop a level and assert the
semantics of `requireIndex` directly (missing / non-numeric ⇒ -1), which then failed
under mutation immediately. **Before trusting a new test, ask what would make it red.**

Four such disciplines are now enforced by `SingleExitDisciplineTest`, which scans
`src/main` line by line (comments excluded) and fails `mvn test` on raw forms:
no `writeValue(...toFile())` and no fixed `.tmp` names (use `PathSafety`), no raw
`substring` truncation for display/send text (use `TruncateService.safeCut`/`safeTail`),
no `Charset.defaultCharset()` for child-process output (use `ShellRunner.outputCharset()`).
It caught 5 pre-existing violations on its first run. Background and trade-offs:
[notes/449](docs/notes/); the exit list lives in the contributor guide (§4.6).

Conversely, "class name has 0 references" is not proof of a defect: distinguish
direct calls from indirectly covered behaviour (`EventStreamGuard` and
`Transports` both checked out fine). Method and results:
[docs/code-review-2026-09-30.md](docs/code-review-2026-09-30.md), stage 6.

### Project content trust gates

Project content comes in two categories — **executable** and **prompt text** —
and both now require explicit trust (the global layer is never gated):

| Category | What it is | Needs explicit trust |
|---|---|---|
| **Executable** | `settings.json` → `hooks` | ✅ `/trust-hooks` |
| **Executable** | `.mcp.json` → `mcpServers` | ✅ `/trust-mcp` |
| **Executable** | `settings.json` → `permissions.allow` | ✅ `JCC_TRUST_PROJECT_PERMISSIONS` |
| **Prompt text** | `.jclaudecode/skills/*/SKILL.md` — **names & descriptions** | ✅ `/trust-prompts` (per-file fingerprint) |
| **Prompt text** | `.jclaudecode/commands/*.md` — **body** | ✅ `/trust-prompts` (per-file fingerprint) |
| **Prompt text** | project-root and nested `JCC.md` | ✅ `/trust-prompts` (per-file fingerprint) |
| **Prompt text** | `.jclaudecode/agents/*.md` and project `settings.json` → `systemAppend` | ✅ `/trust-prompts` (per-file fingerprint) |

**Since batch 67** untrusted project prompt files are skipped file by file at
load time (not injected into the system prompt, not expanded as commands, not
registered as sub-agent roles, not overriding the global `systemAppend`). Trust
is per file: editing one file revokes only that file's fingerprint. Two-step
consent: `/trust-prompts` previews the file list and fingerprints without
writing the ledger; `/trust-prompts confirm` records them (TUI refuses blind
confirm). Headless environments can set `JCC_TRUST_PROJECT_PROMPTS=1`, and
`/doctor` reports how many project prompt files were skipped as untrusted. The
ledger is shared with `/trust-hooks` and `/trust-mcp` at
`<JCC_HOME>/.jclaudecode/trust.json` (`-Djcc.trust.file` relocates it). The
batch 62 model-side content trust-boundary note remains as defense in depth.

---

## Configuration reference

### Environment variables

| Variable | Description | Default |
|---|---|---|
| `ANTHROPIC_API_KEY` | Anthropic API key | (required) |
| `OPENAI_API_KEY` | OpenAI API key | (required when provider=openai) |
| `OPENAI_BASE_URL` | OpenAI-compatible endpoint URL | — |
| `ANTHROPIC_BASE_URL` | Custom Anthropic endpoint (relay/proxy gateway; host root / with /v1/ / full /messages all accepted) | official `https://api.anthropic.com/v1/messages` |
| `OPENAI_MODEL` | OpenAI model name | — |
| `JCC_PROVIDER` | Provider: `anthropic` / `openai` | `anthropic` |
| `JCC_MODEL` | Default model name | `claude-sonnet-4-6` |
| `JCC_CONTEXT_LIMIT` | Context window token limit | 200000 |
| `JCC_AUTO_COMPACT_BUFFER` | Compaction safety margin (tokens) | 20000 |
| `JCC_BASH_DEFAULT_TIMEOUT_MS` | Bash default timeout | 120000 |
| `JCC_BASH_MAX_TIMEOUT_MS` | Bash timeout ceiling | 600000 |
| `JCC_HTTP_PROXY` / `JCC_HTTPS_PROXY` | Outbound proxy (also honors `http_proxy`/`HTTPS_PROXY`; unconfigured scheme falls back to JVM default) | unset (JVM default) |
| `JCC_NO_PROXY` | Proxy bypass list (comma-separated; `host`/`.domain`/`*`) | unset |
| `JCC_API_CONNECT_TIMEOUT_MS` | LLM connect timeout | 30000 |
| `JCC_API_RESPONSE_TIMEOUT_MS` | LLM response-header timeout | 600000 |
| `JCC_API_IDLE_TIMEOUT_MS` | Max no-data time while reading a response stream/body (SSE, web fetch, MCP HTTP POST, OAuth & model discovery; 0 = watchdog off) | 120000 |
| `JCC_MCP_STDIO_TIMEOUT_MS` | MCP stdio per-line read timeout (0 = unlimited) | 120000 |
| `JCC_PRICE_INPUT_PER_MTOK` / `JCC_PRICE_OUTPUT_PER_MTOK` | Unit price (USD/million tokens) for `/usage` & budget | unset (no money reported) |
| `JCC_MAX_BUDGET_USD` | Session cost ceiling, stop on exceed (exit code 4) | unset (unlimited) |
| `JCC_HTTP_TOKEN` | Required for `--serve`. `POST /run` requires a Bearer token; `GET /health` does not. | Missing or blank: exit 2 before creating a session |
| `JCC_GOAL_VALIDATE_CMD` | Objective validation command for `/goal` (e.g. `mvn test`) | unset (no-op validator) |
| `JCC_REASONING_EFFORT` | o-series / gpt-5 reasoning effort `minimal\|low\|medium\|high` | unset (not sent) |
| `JCC_OPENAI_TOKEN_FIELD` | Force output-limit field name (dialect escape hatch) | auto by model |
| `JCC_OPENAI_INCLUDE_USAGE` | Stream usage reporting: official endpoint on by default, self-hosted gateways need `1` | official only |
| `JCC_MAX_DIRECT_TOOLS` | Direct tool-send limit (beyond → ToolSearch) | 50 |
| `JCC_TUI` | TUI mode: 1=fullscreen / 0=block | 1 |
| `JCC_ANSI` | ANSI color: 1=on / 0=off | 1 |
| `JCC_SESSION_OLD_DAYS` | Stale-session age threshold (days) | 30 |
| `JCC_SESSION_MAX_LINES` | Transcript line threshold (triggers compaction hint) | 500 |
| `JCC_MCP_GET_STREAM` | MCP GET downstream stream: 1=on / 0=off | 1 |
| `JCC_TRUST_PROJECT_HOOKS` | Headless trust for project hooks: 1=trust | unset (untrusted) |
| `JCC_TRUST_PROJECT_MCP` | Headless trust for project MCP servers: 1=trust | unset (untrusted) |
| `JCC_TRUST_PROJECT_PROMPTS` | Headless trust for project prompts (JCC.md/skills/commands/agents/systemAppend): 1=trust | unset (untrusted) |

Full template in [`.env.example`](.env.example).

### Project configuration

**`.jclaudecode/settings.json`**:
```json
{
  "permissions": {
    "deny": ["Bash(rm -rf *)"],
    "allow": ["Bash(git commit*)"]
  },
  "systemAppend": "You may reply in Chinese unless the user specifies English."
}
```

**`.mcp.json`**:
```json
{
  "mcpServers": {
    "github": {
      "command": "npx",
      "args": ["@modelcontextprotocol/server-github"]
    }
  }
}
```

### Exit codes

| Code | Meaning |
|---|---|
| 0 | Success |
| 1 | Internal error |
| 2 | Shell misuse |
| 4 | Budget exceeded (`JCC_MAX_BUDGET_USD`) |
| 5 | Upstream rate limit / retryable failure after retries exhausted |
| 126 | Permission denied |
| 127 | Command not found |
| 130 | Ctrl+C interrupt |
| 137 | Force killed |
| 255 | SSH connect failure / code out of range |

---

## Architecture overview

```
┌─────────────────────────────────────────────┐
│  Main.java → Cli.java                       │
│  (entry → CLI parse → REPL/headless/resume) │
├─────────────────────────────────────────────┤
│  AgentLoop                                   │
│  (main loop: LLM call → tool exec → gate)   │
│  + parallel exec (read-only concurrent /    │
│    writes serial)                           │
│  + auto compaction (micro → full LLM)       │
├─────────────────────────────────────────────┤
│  ChatProvider ← Anthropic / OpenAI adapter  │
│  (LLM abstraction + WithRetry)              │
├─────────────────────────────────────────────┤
│  10 Tools: Bash/Read/Edit/Write/Glob/Grep/  │
│  RepoMap/memory/task/ToolSearch + MCP wrap  │
├─────────────────────────────────────────────┤
│  MCP: McpClient + Transport (stdio/HTTP)    │
│  (handshake + tools/resources/prompts)      │
│  + OAuth (PKCE + state)                     │
├─────────────────────────────────────────────┤
│  Session: JSONL persistence + atomic writes │
│  + rewind (anchor-based rewrite)            │
├─────────────────────────────────────────────┤
│  TUI: Fullscreen (JLine3) / BlockUI         │
└─────────────────────────────────────────────┘
```

Zero third-party runtime dependencies at the LLM layer (JDK HttpClient);
JLine3 is the only dependency, and only on the interactive/TUI path.

Layered details, data flow and key invariants: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

---

## Documentation map

| Doc | Description |
|---|---|
| [docs/README.md](docs/README.md) | Layered docs index (authoritative state / iteration logs / topic notes) |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | Architecture: layering, data flow, concurrency model, invariants |
| [docs/srs.md](docs/srs.md) | SRS (functional + non-functional requirements) |
| [docs/design/](docs/design/) | ADR design decisions (001-012) |
| [docs/notes/](docs/notes/) | Study & iteration notes (01-361, one per iteration round) |
| [docs/工程记录-迭代过程.md](docs/工程记录-迭代过程.md) | Complete per-iteration log (the canonical history) |

---

## Roadmap

- **v0.9 (current)**: post-0.8.0 quality closure (batches 26-77): graceful `--serve` shutdown, zero `-Xlint:all` warnings, single-source slash-command routing plus output-slot/shared-handler abstraction for 26 commands and the first `Cli` split steps (help text, `--serve`/`--resume` wiring and report/trust/session/status helpers moved out), a persisted usage ledger (per-call `usage` records plus `/usage --detail/--rebuild` per-session derived views; batch 65 tightened ordering, isolation and unknown-token reporting, batch 66 added boundary tests and notice/Javadoc polish, batch 67 added a per-file project-prompt trust gate under /trust-prompts, batch 68 hardened ledger session-id collisions/orphan usage anchors and moved Gitee Go CI to .workflow/master-pipeline.yml, batch 69 bounded derived-view filenames for long ids and Windows reserved device names), batch 71 moved the local `jclaude-batch-doc` improvement-note pipeline and 23 Python tests into `scripts/jclaude-batch-doc/` (Coze canvas factory/runner and other pipelines remain external), batches 72-73 added `OAuthTrigger` default-timeout overload, blocked-interrupt and normal-return coverage (67/67 instructions, 100% branches), batch 74 hardened `PathSafety` with targeted PIT tests (mutation detection 40%→87%) plus a fix for read-only temp leftovers on failed atomic replace, batch 75 redacted API-key logging and limited draft retries to token truncation (25 Python tests), batch 76 added staged document validation and no-clobber publication (30 Python tests), test/mutation hardening, and layered docs governance (2926 Java tests / 89.6% instruction coverage)
- **v0.8**: v0.7 feature surface plus 25 batches of staged code review (all code-review technical items closed)
- **v0.7**: ✅ fullscreen TUI ✅ GraalVM native build ✅ MCP (stdio/HTTP, dynamic tools/list_changed) ✅ MCP resources/prompts ✅ plan mode ✅ parallel tools ✅ error auto-retry ✅ mid-run steering ✅ /rewind ✅ /goal continuous execution ✅ task sub-agents (serial/parallel/custom roles) ✅ skills & custom commands ✅ long-term memory ✅ lifecycle hooks (six events, project-level requires /trust-hooks) ✅ file checkpoints /restore ✅ image input ✅ WebSearch/WebFetch ✅ Todo ✅ background Bash ✅ model discovery ✅ OAuth state CSRF ✅ headless 3 formats + --continue + --json-schema ✅ --serve HTTP SSE
- **Next**: TUI polish (model panel, goal progress deepening) / packaging & signing / MCP push consumption (server-initiated requests) / dogfooding pass on restored API account

---

## License

This project is licensed under the Apache License 2.0; see [LICENSE](LICENSE) and [NOTICE](NOTICE). Third-party dependencies remain under their own licenses.
