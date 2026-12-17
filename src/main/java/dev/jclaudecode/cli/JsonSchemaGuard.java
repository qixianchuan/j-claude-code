package dev.jclaudecode.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 结构化输出约束(notes/339,学自 soloncode-ref {@code run --json-schema})。
 *
 * <p><b>做到什么程度,以及没做到什么</b>:本仓不允许引入 JSON Schema 校验库(零依赖红线),
 * 也不可能在不改协议的前提下做"受约束解码"。因此这里实现的是
 * <b>提示词约束 + 结果严格校验</b>:把 schema 明确写给模型,跑完立刻校验,
 * 不合规就以独立退出码失败。CI 拿到的是确定的通过/失败信号,而不是"可能不是 JSON"的猜测。</p>
 *
 * <p><b>校验范围(刻意保守)</b>:{@code type}(object/array/string/number/integer/boolean)、
 * {@code required}、以及 schema 为对象时的顶层字段类型。不做 {@code $ref} / {@code oneOf} /
 * 嵌套深层校验——覆盖不到就明确说"未校验",不假装通过。宁可漏报,不可虚报。</p>
 */
public final class JsonSchemaGuard {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JsonSchemaGuard() {
    }

    /**
     * 读取 schema:参数既可以是文件路径,也可以是以 {@code {} 开头的内联 JSON。
     *
     * @param spec 命令行传入的取值
     * @return schema 文本
     * @throws IOException 文件不存在/不可读
     */
    public static String readSchema(String spec) throws IOException {
        if (spec == null || spec.isBlank()) {
            throw new IOException("--json-schema 需要一个 JSON Schema 文件路径或内联 JSON");
        }
        String s = spec.strip();
        if (s.startsWith("{")) {
            return s;
        }
        Path p;
        try {
            p = Path.of(s);
        } catch (java.nio.file.InvalidPathException e) {
            // 第 24 批:非法路径字符曾抛未检查的 InvalidPathException,绕过调用方
            // catch(IOException) 的「退出码 2 + 可读报错」口径;统一转 IOException。
            throw new IOException("无效的 JSON Schema 路径: " + s + " (" + e.getReason() + ")", e);
        }
        if (!Files.isRegularFile(p)) {
            throw new IOException("JSON Schema 文件不存在: " + s);
        }
        return Files.readString(p, StandardCharsets.UTF_8);
    }

    /** 注入系统提示词的约束段(要求"只输出一个 JSON 对象,不要任何其它文字")。 */
    public static String instruction(String schemaText) {
        return "## 结构化输出要求(强制)\n\n"
                + "本次必须**只输出一个 JSON 值**,不要输出任何解释文字、不要用 Markdown 代码块包裹。"
                + "输出必须符合以下 JSON Schema:\n\n```json\n" + schemaText.strip() + "\n```";
    }

    /**
     * 校验模型输出是否符合 schema。
     *
     * @param rawText    模型最终答复文本(允许被 ```json 围栏包裹,会自动剥离)
     * @param schemaText schema 文本
     * @return {@code null} = 通过;否则返回人类可读的失败原因
     */
    public static String validate(String rawText, String schemaText) {
        if (schemaText == null || schemaText.isBlank()) {
            return null;
        }
        String text = stripFence(rawText);
        if (text.isBlank()) {
            return "模型未输出任何内容";
        }
        JsonNode actual;
        // R541(P1-5)：readTree 只读**第一个** JSON 值并忽略其后一切 ——
        // `{"a":1} 好的，结果如上` 会被判为通过，而消费点把含尾随文字的原文交给
        // 下游解析（退出码 0 但产物不可解析，比直接报错更难查）。
        // 类注释自订“宁可漏报，不可虚报”，故用 parser 显式检查“JSON 之后是否还有内容”。
        try (com.fasterxml.jackson.core.JsonParser p = MAPPER.createParser(text)) {
            actual = p.readValueAsTree();
            if (p.nextToken() != null) {
                return "JSON 之后还有多余内容（模型输出了额外文字）";
            }
        } catch (IOException e) {
            return "输出不是合法 JSON: " + e.getMessage();
        }
        JsonNode schema;
        try {
            schema = MAPPER.readTree(schemaText);
        } catch (IOException e) {
            return "schema 本身不是合法 JSON: " + e.getMessage();
        }
        if (!schema.isObject()) {
            return null;   // 非对象 schema(如 {"type":"array"} 之外的裸布尔)不校验
        }
        List<String> problems = new ArrayList<>();
        checkType(actual, schema, "$", problems);
        if (!problems.isEmpty()) {
            return String.join("; ", problems);
        }
        if (schema.has("required") && schema.get("required").isArray()) {
            for (JsonNode req : schema.get("required")) {
                String name = req.asText();
                if (!actual.isObject() || !actual.has(name)) {
                    problems.add("缺少必填字段 " + name);
                }
            }
        }
        if (schema.has("properties") && schema.get("properties").isObject() && actual.isObject()) {
            var it = schema.get("properties").fields();
            while (it.hasNext()) {
                var e = it.next();
                if (actual.has(e.getKey())) {
                    checkType(actual.get(e.getKey()), e.getValue(), "$." + e.getKey(), problems);
                }
            }
        }
        return problems.isEmpty() ? null : String.join("; ", problems);
    }

    /** 顶层类型 + 顶层字段类型校验(不递归进嵌套,见类注释的保守口径)。 */
    private static void checkType(JsonNode actual, JsonNode schema, String where, List<String> problems) {
        if (!schema.has("type")) {
            return;
        }
        String expected = schema.get("type").asText();
        boolean ok = switch (expected) {
            case "object" -> actual.isObject();
            case "array" -> actual.isArray();
            case "string" -> actual.isTextual();
            case "number" -> actual.isNumber();
            case "integer" -> actual.isIntegralNumber();
            case "boolean" -> actual.isBoolean();
            case "null" -> actual.isNull();
            default -> true;   // 未知类型名不判失败
        };
        if (!ok) {
            problems.add(where + " 期望 " + expected + ",实际 " + actual.getNodeType().toString().toLowerCase(java.util.Locale.ROOT));
        }
    }

    /** 剥离 Markdown 代码围栏(模型很爱加,不加这层会导致"明明合规却判失败")。 */
    static String stripFence(String text) {
        if (text == null) {
            return "";
        }
        String s = text.strip();
        if (!s.startsWith("```")) {
            return s;
        }
        int firstLineEnd = s.indexOf('\n');
        if (firstLineEnd < 0) {
            return s;
        }
        String body = s.substring(firstLineEnd + 1);
        int end = body.lastIndexOf("```");
        return (end >= 0 ? body.substring(0, end) : body).strip();
    }
}
