package dev.jclaudecode.mcp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * MCP OAuth2.0 纯函数容器(notes/147 D1,round 187):
 * WWW-Authenticate 头解析、PKCE 生成、授权 URL 组装。
 * 无 IO 副作用,便于单元测试;接线(Bearer/401)见 HttpTransport(R188)。
 */
final class OAuthFlow {

    private static final SecureRandom RANDOM = new SecureRandom();

    private OAuthFlow() {
    }

    /**
     * 解析 WWW-Authenticate 头的 Bearer challenge(notes/147 D2):
     * 形如 {@code Bearer authorization_endpoint="https://..."}。
     *
     * @param wwwAuthenticate 原始 WWW-Authenticate 头;null/空白/无字段 → null
     * @return authorization endpoint URL,或 null
     */
    static String parseChallenge(String wwwAuthenticate) {
        if (wwwAuthenticate == null || wwwAuthenticate.isBlank()) {
            return null;
        }
        String marker = "authorization_endpoint=";
        int idx = wwwAuthenticate.indexOf(marker);
        if (idx < 0) {
            return null;
        }
        String rest = wwwAuthenticate.substring(idx + marker.length()).trim();
        // 支持带引号与不带引号两种写法
        if (rest.startsWith("\"")) {
            int end = rest.indexOf('"', 1);
            if (end < 0) {
                return null;
            }
            return rest.substring(1, end);
        }
        int end = rest.indexOf(' ');
        String value = (end < 0 ? rest : rest.substring(0, end)).trim();
        // 去掉尾部逗号(形如 `authorize, error="invalid"` 的 challenge 参数分隔,notes/150 修正)
        return value.replaceAll(",$", "");
    }

    /**
     * PKCE 参数对(notes/147 D3,RFC 7636):
     * code_verifier 43 字符(SHA-256 要求 43~128),code_challenge 为 verifier 的 SHA-256 base64url。
     */
    static record PkcePair(String verifier, String challenge) {
    }

    static PkcePair pkcePair() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
            return new PkcePair(verifier, challenge);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /**
     * 组装授权 URL(notes/147 D4):response_type=code + client_id + PKCE challenge。
     * <p>按 RFC 7636,code_verifier <b>不</b>进授权 URL(仅供后续 token 交换,保持机密);
     * 仅 code_challenge 与 code_challenge_method 发送给授权端点。
     */
    static String authorizeUrl(String endpoint, String clientId, PkcePair pkce) {
        return endpoint
                + (endpoint.contains("?") ? "&" : "?")
                + "response_type=code&client_id=" + urlEncode(clientId)
                + "&code_challenge=" + urlEncode(pkce.challenge())
                + "&code_challenge_method=S256";
    }

    /** 查询串值百分号编码(notes/147 D4):仅转义非 unreserved 字符(RFC 3986)。 */
    private static String urlEncode(String s) {
        StringBuilder sb = new StringBuilder();
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xFF);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == '~') {
                sb.append(c);
            } else {
                sb.append('%').append(String.format("%02X", b & 0xFF));
            }
        }
        return sb.toString();
    }
}
