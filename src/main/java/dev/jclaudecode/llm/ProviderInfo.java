package dev.jclaudecode.llm;

/**
 * Provider 标识信息(ADR-002),用于日志、UI 与 session_meta 落盘(notes/14 D3)。
 *
 * @param id          稳定标识,如 {@code anthropic} / {@code openai-compatible};落盘后用于
 *                    resume 时判断会话是否换了供应商
 * @param displayName 给人看的名称,通常包含模型与端点
 * @param model       实际使用的模型名
 */
public record ProviderInfo(String id, String displayName, String model) {
}