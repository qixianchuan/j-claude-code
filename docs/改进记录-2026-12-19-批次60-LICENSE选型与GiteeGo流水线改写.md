# 第 60 批改进记录：LICENSE 选型（MIT）与 Gitee Go 流水线改写

- **日期**：2026-12-19
- **基线**：`6edc7db`（0.9.0，2874 例）
- **主题**：发布治理起步——补齐 LICENSE，把 `.gitee/workflows/build.yml` 从 GitHub Actions 语法改写为 Gitee Go YAML

> 后续变更：第 63 批按 owner 决定已将许可证从 MIT 切换为 Apache License 2.0（见 [第 63 批改进记录](改进记录-2026-12-19-批次63-切换Apache-2.0许可.md)）；本记录保留第 60 批的历史事实。

`LICENSE` 长期缺失，`README`/`README.en` 仅写“遵循原仓库模板许可”；`.gitee/workflows/build.yml` 仍是 GitHub Actions 语法（`on:`/`jobs:`/`runs-on:`/`actions/checkout`），Gitee Go 无法识别。用户已授权按工程判断收口这些发布治理项。

## 改动

1. 新增根目录 `LICENSE`：采用 **MIT License**（`Copyright (c) 2026 jClaudeCode contributors`），与项目轻量个人/开源工具定位一致；`README.md` 许可段与 `README.en.md` License 段同步指向 `[LICENSE](LICENSE)`，并注明第三方依赖遵循各自许可证。
2. `.gitee/workflows/build.yml` 改写为 Gitee Go YAML：
   - `triggers.push` 使用 `matchType: PRECISE` / `branch: master`（参考 Gitee Go 官方流水线样例）；
   - `stages[].stage.steps[]` 使用 `step: build@maven`（`jdkVersion: 21`、`mavenVersion: 3.9.9`）；
   - 构建命令保持原 CI 语义：`./mvnw -B test`（含 JaCoCo 门禁）→ `./mvnw -B -DskipTests package` → `target/jcc.jar --help` 退出码与 `jClaudeCode` 首行冒烟 → 校验 `target/site/jacoco/jacoco.xml`。
   - 顶部注释标明：Gitee Go 账号需提供支持 JDK 21 / Maven 3.9.x 的 `build@maven` 插件（旧版插件仅到 JDK 17/Maven 3.6.3）；若套餐不支持需在控制台切换构建环境。

## 验证

- `LICENSE`/工作流为纯文本/配置改动，不影响 Java 编译与测试；全量测试维持 **2874 例（2870 通过 / 4 跳过）**，JaCoCo 门禁通过。
- `README`/`README.en`/`docs/OPEN-ITEMS.md` 与文档索引测试通过。
- Gitee Go 流水线实际运行仍依赖 Gitee 平台引擎与账号套餐能力（本地无法触发云端执行）；`dist/jcc-0.9.0/` 仍为本地构建物，未挂 Gitee Release；native exe 仍待真实 Windows 终端重建签名。

## 剩余

- 提示词信任边界（项目 skills/commands/JCC.md）与 worktree 隔离；
- PIT 全三包分片基线刷新；
- Gitee Release 挂载、native exe 重建签名需平台/GraalVM+MSVC 环境。