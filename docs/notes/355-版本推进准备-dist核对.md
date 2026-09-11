# 355 - 版本推进准备:dist 新鲜度核对(轮30)

> 阶段七轮 2。notes/353 候选 3。正式版本推进(0.4.0→0.5.0)是用户级决策,本轮只做"准备":让 dist 产物追平 HEAD 并核对就绪度。

## 1. 触发条件核查(notes/308 节律 + notes/316 先例)

- 版本推进轮的触发规则:SRS bump 任何版本号时,native 必须与发布版本语义一致(产物=jar+exe 同版本)
- notes/316 先例:v0.35 由"新能力面接入"(Bash 安全加固)触发,跑 release.sh native 官方重建
- 当前事实:notes/316 之后又积累了大量用户可见能力(OAuth state CSRF、TUI /models+/goal、
  goal 进度常驻段、REPL goal 行、/rewind、steer)——**0.5.0 版本推进条件实质已满足**,
  但 pom 版本号与正式包命名是用户级决策,本轮不擅自推进

## 2. dist 新鲜度核对(本轮动作)

| 项 | 结果 |
|---|---|
| release.sh 重跑 | EXIT=0,jar 5,107,397B(上轮 5,107,362B,差值=轮 29 goal 进度行)✅ |
| HEAD 覆盖 | c741318..HEAD 的 src/ 提交数=1,已含入本次构建 ✅ |
| 校验链 | sha256sum -c → jcc.jar: OK ✅ |
| dist 归档 | dist/jcc-0.4.0/{jcc.jar, README.md, sha256sums.txt}(gitignore 内,照旧不入库)✅ |

## 3. 就绪度结论

- jar 路径:随时可出正式包(dist 已追平 HEAD)
- native 路径:build-native.bat 就绪,正式推进时跑一次 `release.sh native` 即可(约 3 分钟,先例 2m56s)
- 推进时四件套修正清单(SRS 头/SRS 状态行/README L10/工程记录当前位置)已在 notes/316 §3 有模板

## 4. 教训

"准备"与"推进"分开是刻意的:版本号变更牵动 pom/SRS/README/发布命名四处语义一致性,
且属于用户可见的对外承诺——先把产物追平、把流程模板备好,推进本身留给用户决策点。
