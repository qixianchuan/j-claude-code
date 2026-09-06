package dev.jclaudecode.llm;

/** Provider 标识信息(ADR-002),用于日志、UI 与 session_meta 落盘(notes/14 D3)。 */
public record ProviderInfo(String id, String displayName, String model) {
}