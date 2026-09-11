# 371 - hooks 用例固化与一致性同步(轮 R433/R434 合轮,阶段十)

> R433(配方固化)与 R434(一致性同步)合为一轮——与阶段三同款"同主题合轮"压缩,编号连续。

## 1. 配方固化(README「Hooks 自动化」节)

| 场景 | 配置要点 |
|---|---|
| auto-lint(Aider 反馈闭环的本仓等价物) | PostToolUse + matcher `Edit\|Write` + lint 命令;失败仅告警(不回滚)——lint 修复交给模型下一轮 |
| 安全兜底 | PreToolUse + matcher `Read` + 校验路径脚本,exit 2 阻断(例:禁读 .env);阻断理由从 stderr 回给模型 |
| 收口提醒 | Stop + 空 matcher + 提醒/统计脚本(如"提醒跑测试") |

**教学口径**:hooks 能做的三件事——加限制(PreToolUse exit 2)/ 做副作用(PostToolUse)/
收口提醒(Stop);不能做的两件事——放行权限门该拦的操作 / 在工具结果落盘后反悔。

## 2. 一致性同步清单

- README:状态行(+hooks);新增「Hooks 自动化」节(配置 schema+三条配方+边界说明);
  环境变量表 +`JCC_HOOK_TIMEOUT_MS`
- SRS v0.70 覆盖制状态行:能力面 +生命周期 hooks
- 工程记录:节奏表 360~363;当前位置行更新
- notes/369(学习)/370(实现)/371(本篇)

## 3. 验证

- mvn -o test:**651 绿(2 skipped 既有)**;639 → 651,+12 用例,无用例删减
- mvn -o package -DskipTests:BUILD SUCCESS
- 提交纪律:R431~R434 合入阶段十段二单次提交(用户指示攒提交)
