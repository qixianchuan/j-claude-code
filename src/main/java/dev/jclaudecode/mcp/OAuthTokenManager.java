package dev.jclaudecode.mcp;

import java.io.IOException;
import java.util.function.LongSupplier;

/**
 * MCP OAuth 令牌缓存+自动刷新(notes/157 D1,round 200):
 * 内存缓存 {@link OAuthFlow.TokenPair},过期前自动用 refresh_token 静默刷新;
 * 刷新失败→重置缓存,抛 IOException 提示重新授权。
 *
 * <p>生命周期:{@link #startToken(OAuthFlow.TokenPair)} 注入初始 token;
 * {@link #getBearerToken()} 返回当前有效 Bearer 字符串;
 * {@link #invalidate()} 清空缓存(强制下次重新授权)。
 */
final class OAuthTokenManager {

    private final String tokenEndpoint;
    private final String clientId;
    private final LongSupplier clock;
    private volatile OAuthFlow.TokenPair current;
    private volatile long expiresAt; // clock.getAsLong() + expires_in - 60s 余量

    OAuthTokenManager(String tokenEndpoint, String clientId) {
        this(tokenEndpoint, clientId, System::currentTimeMillis);
    }

    /** 测试接缝：注入可控时钟，确定性覆盖过期/刷新窗口。 */
    OAuthTokenManager(String tokenEndpoint, String clientId, LongSupplier clock) {
        this.tokenEndpoint = tokenEndpoint;
        this.clientId = clientId;
        this.clock = clock;
    }

    /** 注入初始 token(notes/157 D5):授权成功后调用一次。 */
    void startToken(OAuthFlow.TokenPair tokenPair) {
        applyToken(tokenPair);
    }

    /**
     * 返回当前有效 Bearer 字符串(notes/157 D2):
     * 有效期内直接返回;过期或缺失→尝试 refresh→成功返回新 token/失败抛 IOException。
     */
    synchronized String getBearerToken() throws IOException {
        if (current != null && clock.getAsLong() < expiresAt) {
            return current.accessToken();
        }
        // 过期或首次→尝试 refresh
        return refreshToken();
    }

    /** 清空缓存(notes/157 D4):强制下次重新授权。 */
    synchronized void invalidate() {
        current = null;
        expiresAt = 0;
    }

    private String refreshToken() throws IOException {
        if (current != null && current.refreshToken() != null) {
            try {
                OAuthFlow.TokenPair refreshed = OAuthFlow.refreshToken(tokenEndpoint, clientId, current.refreshToken());
                applyToken(refreshed);
                return refreshed.accessToken();
            } catch (IOException e) {
                // refresh 失败→清空,提示重新授权
                invalidate();
                throw new IOException("OAuth refresh 失败,请重新授权: " + e.getMessage(), e);
            }
        }
        // 无 refresh_token→提示重新授权
        invalidate();
        throw new IOException("无有效 token 且无 refresh_token,请重新授权");
    }

    private void applyToken(OAuthFlow.TokenPair token) {
        current = token;
        // RFC 9700 §6.1.2(notes/188 F1/F2):expires_in==0 哨兵=无限期;
        // 余量=min(60, expires_in/2),保证小 expires_in(≤60s)时 expiresAt 仍 > now,避免刷新风暴
        if (token.expiresInSeconds() <= 0) {
            expiresAt = Long.MAX_VALUE;
        } else {
            long margin = Math.min(60L, token.expiresInSeconds() / 2L);
            expiresAt = clock.getAsLong() + (token.expiresInSeconds() - margin) * 1000L;
        }
    }
}
