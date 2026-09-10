package dev.jclaudecode.mcp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * OAuthFlow 纯函数测试(notes/150,round 190):
 * WWW-Authenticate 头解析、PKCE 生成、授权 URL 组装。
 */
class OAuthFlowTest {

    @Test
    void parseChallengeQuotedEndpoint() {
        assertEquals("https://auth.example.com/authorize",
                OAuthFlow.parseChallenge("Bearer authorization_endpoint=\"https://auth.example.com/authorize\""),
                "带引号端点应被解析");
    }

    @Test
    void parseChallengeUnquotedEndpoint() {
        // 实现已去掉尾部逗号(notes/150 修正:authorize, error="invalid" → authorize)
        assertEquals("https://auth.example.com/authorize",
                OAuthFlow.parseChallenge("Bearer authorization_endpoint=https://auth.example.com/authorize, error=\"invalid\""),
                "不带引号端点应被解析并去掉尾部逗号");
    }

    @Test
    void parseChallengeMissingOrBlankReturnsNull() {
        assertNull(OAuthFlow.parseChallenge(null), "null 头应返回 null");
        assertNull(OAuthFlow.parseChallenge("   "), "空白头应返回 null");
        assertNull(OAuthFlow.parseChallenge("Basic realm=\"x\""), "无 authorization_endpoint 应返回 null");
    }

    @Test
    void parseChallengeMalformedReturnsNull() {
        // G18 闭环(notes/186 D1):malformed challenge → null(下游降级为通用 401 文案)
        assertNull(OAuthFlow.parseChallenge("Bearer authorization_endpoint=\""),
                "引号不闭合应返回 null");
        assertNull(OAuthFlow.parseChallenge("Bearer authorization_endpoint="),
                "空值(无引号)应返回 null");
        assertNull(OAuthFlow.parseChallenge("Bearer authorization_endpoint=\"\""),
                "空值(带引号)应返回 null");
    }

    @Test
    void pkcePairProducesValidVerifierAndChallenge() {
        OAuthFlow.PkcePair pkce = OAuthFlow.pkcePair();
        assertNotNull(pkce.verifier(), "verifier 不应为 null");
        assertTrue(pkce.verifier().length() >= 43 && pkce.verifier().length() <= 128,
                "RFC 7636 verifier 应为 43~128 字符,实际=" + pkce.verifier().length());
        assertFalse(pkce.challenge().isBlank(), "challenge 不应为空白");
        // 两次调用应产生不同的 verifier(随机性)
        assertNotEquals(pkce.verifier(), OAuthFlow.pkcePair().verifier(), "两次 PKCE 生成不应相同");
    }

    @Test
    void authorizeUrlContainsOAuthParams() {
        OAuthFlow.PkcePair pkce = new OAuthFlow.PkcePair("verifier0123456789012345678901234567890123456789",
                "challenge-value");
        String url = OAuthFlow.authorizeUrl("https://auth.example.com/authorize", "my-client", pkce,
                "http://127.0.0.1:3789/callback", "state-abc");
        assertTrue(url.startsWith("https://auth.example.com/authorize?"), "应以 ? 连接参数: " + url);
        assertTrue(url.contains("response_type=code"), "应含 response_type=code: " + url);
        assertTrue(url.contains("client_id=my-client"), "应含 client_id: " + url);
        assertTrue(url.contains("code_challenge=challenge-value"), "应含 code_challenge: " + url);
        assertTrue(url.contains("code_challenge_method=S256"), "应含 S256: " + url);
        // round 234(notes/184 D4):授权 URL 应含 redirect_uri(与 token 换取一致)
        assertTrue(url.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A3789%2Fcallback"),
                "应含 URL 编码的 redirect_uri: " + url);
        // notes/347(轮22):授权 URL 应含 state(CSRF 防护)
        assertTrue(url.contains("state=state-abc"), "应含 state: " + url);
    }

    @Test
    void newStateIsRandomAndUrlSafe() {
        String s1 = OAuthFlow.newState();
        String s2 = OAuthFlow.newState();
        assertNotEquals(s1, s2, "两次 state 生成不应相同");
        assertTrue(s1.length() >= 40, "32 字节 base64url 应 ≥40 字符: " + s1.length());
        assertTrue(s1.matches("[A-Za-z0-9_-]+"), "应为 base64url 字符集: " + s1);
    }
}
