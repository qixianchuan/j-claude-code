package dev.jclaudecode.mcp;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * OAuth 端到端授权触发流(notes/174 D1,round 222):
 * 起 localhost 回调 server → 组装授权 URL → 返回 URL 给调用方打印/打开 →
 * 阻塞等待 code → exchangeCode 换取 token。
 *
 * <p>纯编排:不持有 token 状态,返回 {@link OAuthFlow.TokenPair} 由调用方
 * 注入 {@link OAuthTokenManager} 再传给 {@link HttpTransport}(notes/201)。
 */
final class OAuthTrigger {

    /** 默认授权等待超时(毫秒,notes/174 D3)。 */
    static final long DEFAULT_TIMEOUT_MS = TimeUnit.SECONDS.toMillis(180);

    private OAuthTrigger() {
    }

    /**
     * 执行完整授权流(notes/174 D1~D4)。
     *
     * @param challengeUrl   授权端点 URL(来自 WWW-Authenticate challenge,notes/147 D2)
     * @param tokenEndpoint  token 换取端点 URL
     * @param clientId       OAuth client id
     * @return 换取到的 TokenPair;调用方负责 startToken
     * @throws IOException   超时/网络/缺 code
     */
    static OAuthFlow.TokenPair run(String challengeUrl, String tokenEndpoint,
                                   String clientId, long timeoutMs) throws IOException {
        try (OAuthCallbackServer callback = new OAuthCallbackServer()) {
            OAuthFlow.PkcePair pkce = OAuthFlow.pkcePair();
            // state CSRF 防护(notes/347,轮22;RFC 6749 §10.12):先定 state,
            // 授权 URL 带出、回调校验原样带回,两端同源一处持有
            String state = OAuthFlow.newState();
            String redirectUri = callback.start(state); // start() 返回回调 URL 并登记期望 state(notes/149 D3)
            String authorizeUrl = OAuthFlow.authorizeUrl(challengeUrl, clientId, pkce, redirectUri, state);
            // 调用方把 URL 打印给用户打开;这里不做浏览器拉起,保持组件纯净
            System.out.println("[OAuth] 请在浏览器打开以下地址完成授权:");
            System.out.println(authorizeUrl);

            String code = callback.awaitCode(timeoutMs);
            if (code == null) {
                throw new IOException("OAuth 授权超时(" + timeoutMs + "ms),请重试(notes/174 D3)");
            }
            // RFC 6749 §3.1.2.2:redirect_uri 必须与授权请求一致 → 用真实回调 URL(round 234)
            return OAuthFlow.exchangeCode(tokenEndpoint, clientId, code, pkce.verifier(), redirectUri);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("OAuth 授权被中断", e);
        }
    }

    /** 使用默认超时的重载(notes/174 D3)。 */
    static OAuthFlow.TokenPair run(String challengeUrl, String tokenEndpoint, String clientId)
            throws IOException {
        return run(challengeUrl, tokenEndpoint, clientId, DEFAULT_TIMEOUT_MS);
    }
}
