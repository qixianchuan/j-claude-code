# native-image 元数据(jcc)

本项目全部 JSON 处理均为 **Jackson tree-model**(JsonNode/ObjectNode 手工构建与 readTree),
不做任何 POJO 反射绑定 → 无需手写 reflect-config 条目。

- **守护测试**(NativeConfigTest,round 26 补强):① 配置存在且为合法 JSON 数组;
  ② 主代码若出现显式反射调用(Class.forName/getMethod/newInstance 等)而配置为空 → 测试红,
  强制在引入 POJO 绑定/反射时同步补配置,防 native 静默回归。
- 若将来引入 POJO 绑定,用 tracing agent 实测生成:
  `mvn test -DargLine="-agentlib:native-image-agent=config-output-dir=target/native-config"`
  然后把 target/native-config/{reflect,resource,proxy}-config.json 合并到本目录提交。
- 构建:`mvn -Pnative -DskipTests package`(需 GraalVM JDK 21,native-image 内置)。