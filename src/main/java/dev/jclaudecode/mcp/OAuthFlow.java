package dev.jclaudecode.mcp;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;

/**
 * MCP OAuth2.0 纯函数容器(notes/147 D1,round 187):
 * WWW-Authenticate 头解析、PKCE 生成、授权 URL 组装。
 * 无 IO 副作用,便于单元测试;接线(Bearer/401)见 HttpTransport(R188)。
 */
final class OAuthFlow {

    private static final SecureRandom RANDOM = new SecureRandom();

    /** token / refresh 请求的响应头等待上限（秒）；响应体读取的空闲看门狗取 min(全局 idle, 本值)。 */
    private static final long TOKEN_REQUEST_TIMEOUT_SECONDS = 30L;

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
            String quoted = rest.substring(1, end);
            // 空值视同缺失(notes/186 D2):避免下游追加带空端点的 OAuth 提示
            return quoted.isBlank() ? null : quoted;
        }
        int end = rest.indexOf(' ');
        String value = (end < 0 ? rest : rest.substring(0, end)).trim();
        // 去掉尾部逗号(形如 `authorize, error="invalid"` 的 challenge 参数分隔,notes/150 修正)
        String unquoted = value.replaceAll(",$", "");
        // 空值视同缺失(notes/186 D2)
        return unquoted.isBlank() ? null : unquoted;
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
     * 生成 OAuth state 参数(notes/347,轮22;RFC 6749 §10.12 CSRF 防护):
     * 32 字节 SecureRandom base64url,与 PKCE verifier 同熵级别。
     */
    static String newState() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * 组装授权 URL(notes/147 D4):response_type=code + client_id + PKCE challenge + redirect_uri + state。
     * <p>按 RFC 7636,code_verifier <b>不</b>进授权 URL(仅供后续 token 交换,保持机密);
     * 仅 code_challenge 与 code_challenge_method 发送给授权端点。
     * <p>round 234(notes/184 D4):补 redirect_uri——授权服务器要求授权请求与 token 换取的
     * redirect_uri 一致(RFC 6749 §3.1.2.2)。
     * <p>notes/347(轮22):补 state——回调侧必须原样带回并校验,防 CSRF
     * (跨站/恶意应用把别人的授权码重定向进本回调)。
     */
    static String authorizeUrl(String endpoint, String clientId, PkcePair pkce, String redirectUri,
                               String state) {
        return endpoint
                + (endpoint.contains("?") ? "&" : "?")
                + "response_type=code&client_id=" + urlEncode(clientId)
                + "&code_challenge=" + urlEncode(pkce.challenge())
                + "&code_challenge_method=S256"
                + "&redirect_uri=" + urlEncode(redirectUri)
                + "&state=" + urlEncode(state);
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
                sb.append('%').append(String.format(Locale.ROOT, "%02X", b & 0xFF));
            }
        }
        return sb.toString();
    }

    /** OAuth token 交换结果(notes/156 D2):access_token + refresh_token + expires_in(秒)。 */
    public record TokenPair(String accessToken, String refreshToken, int expiresInSeconds) {
    }

    /**
     * 用 authorization code 换取 token(notes/156 D1, RFC 6749 §4.1.3):
     * POST tokenEndpoint,form-urlencoded body。
     *
     * @return TokenPair;非 200 或缺 access_token → IOException
     * @deprecated 旧签名硬编码 redirect_uri(无端口),与随机端口回调 server 不匹配;请用带 redirect_uri 的重载(notes/184 D1)
     */
    @Deprecated
    public static TokenPair exchangeCode(String tokenEndpoint, String clientId,
                                         String code, String verifier) throws IOException {
        return exchangeCode(tokenEndpoint, clientId, code, verifier, "http://127.0.0.1/callback");
    }

    /**
     * 用 authorization code 换取 token(round 234, RFC 6749 §3.1.2.2 redirect_uri 逐字节匹配):
     * POST tokenEndpoint,form-urlencoded body;redirect_uri 必须与授权请求完全一致。
     *
     * @return TokenPair;非 200 或缺 access_token → IOException
     */
    public static TokenPair exchangeCode(String tokenEndpoint, String clientId,
                                         String code, String verifier,
                                         String redirectUri) throws IOException {
        try {
            // 复用共享 HttpClient(见 HttpHolder):别按刷新次数新建 selector 线程
            String body = "grant_type=authorization_code"
                    + "&code=" + urlEncode(code)
                    + "&client_id=" + urlEncode(clientId)
                    + "&code_verifier=" + urlEncode(verifier)
                    + "&redirect_uri=" + urlEncode(redirectUri);
            HttpRequest request = HttpRequest.newBuilder(URI.create(tokenEndpoint))
                    .timeout(Duration.ofSeconds(TOKEN_REQUEST_TIMEOUT_SECONDS))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            // 第 8 批:token 响应也走有界读取(4MiB),避免异常/被动端点返回巨包撑爆堆;
            // 正常 token JSON 逐字不变,超限时抛 IOException 由下方统一包装。
            // 第 13 批(OPEN-ITEMS §2.22):改走 sendAndRead —— 响应体读取再加空闲看门狗,
            // 上限取 min(全局 idle, 30s) 与请求头超时同量级;全局 idle<=0 时不做空闲检测。
            long idle = dev.jclaudecode.net.Timeouts.idleMillis();
            long bodyIdle = idle <= 0 ? 0 : Math.min(idle, TOKEN_REQUEST_TIMEOUT_SECONDS * 1000L);
            dev.jclaudecode.net.BoundedBodyHandlers.BoundedResponse resp =
                    dev.jclaudecode.net.BoundedBodyHandlers.sendAndRead(HttpHolder.CLIENT, request, bodyIdle);
            if (resp.statusCode() != 200) {
                throw new IOException("OAuth token exchange HTTP " + resp.statusCode() + ": "
                        + dev.jclaudecode.tool.TruncateService.safeCut(resp.body(), 200));
            }
            var node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(resp.body());
            String accessToken = node.path("access_token").asText(null);
            if (accessToken == null || accessToken.isBlank()) {
                throw new IOException("OAuth token response missing access_token: "
                        + dev.jclaudecode.tool.TruncateService.safeCut(resp.body(), 200));
            }
            String refreshToken = node.path("refresh_token").asText(null);
            // RFC 9700 §6.1.2(notes/188 F1):expires_in 缺省=无限期 → 哨兵 0,不再默认 3600
            int expiresIn = node.path("expires_in").asInt(0);
            return new TokenPair(accessToken, refreshToken, expiresIn);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("OAuth token exchange interrupted", e);
        } catch (java.io.IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("OAuth token exchange failed: " + e.getMessage(), e);
        }
    }

    /**
     * 用 refresh_token 静默刷新 access_token(notes/157 D3, RFC 6749 §1.5):
     * POST tokenEndpoint,form-urlencoded body。
     */
    public static TokenPair refreshToken(String tokenEndpoint, String clientId,
                                          String refreshToken) throws IOException {
        try {
            // 复用共享 HttpClient(见 HttpHolder):别按刷新次数新建 selector 线程
            String body = "grant_type=refresh_token"
                    + "&refresh_token=" + urlEncode(refreshToken)
                    + "&client_id=" + urlEncode(clientId);
            HttpRequest request = HttpRequest.newBuilder(URI.create(tokenEndpoint))
                    .timeout(Duration.ofSeconds(TOKEN_REQUEST_TIMEOUT_SECONDS))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            // 第 8 批:token 响应也走有界读取(4MiB),避免异常/被动端点返回巨包撑爆堆;
            // 正常 token JSON 逐字不变,超限时抛 IOException 由下方统一包装。
            // 第 13 批(OPEN-ITEMS §2.22):与 exchangeCode 同口径改走 sendAndRead(空闲看门狗)。
            long idle = dev.jclaudecode.net.Timeouts.idleMillis();
            long bodyIdle = idle <= 0 ? 0 : Math.min(idle, TOKEN_REQUEST_TIMEOUT_SECONDS * 1000L);
            dev.jclaudecode.net.BoundedBodyHandlers.BoundedResponse resp =
                    dev.jclaudecode.net.BoundedBodyHandlers.sendAndRead(HttpHolder.CLIENT, request, bodyIdle);
            if (resp.statusCode() != 200) {
                throw new IOException("OAuth refresh HTTP " + resp.statusCode() + ": "
                        + dev.jclaudecode.tool.TruncateService.safeCut(resp.body(), 200));
            }
            var node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(resp.body());
            String accessToken = node.path("access_token").asText(null);
            if (accessToken == null || accessToken.isBlank()) {
                throw new IOException("OAuth refresh response missing access_token");
            }
            String newRefresh = node.path("refresh_token").asText(refreshToken);
            // RFC 9700 §6.1.2(notes/188 F1):expires_in 缺省=无限期 → 哨兵 0,不再默认 3600
            int expiresIn = node.path("expires_in").asInt(0);
            return new TokenPair(accessToken, newRefresh, expiresIn);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("OAuth refresh interrupted", e);
        } catch (java.io.IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("OAuth refresh failed: " + e.getMessage(), e);
        }
    }

    /**
     * 共享 HttpClient(第 3 批 C 路 C2):token 交换/刷新复用同一实例,不再各自新建。
     *
     * <p>为什么必须共享:此前 {@code exchangeCode} / {@code refreshToken} 每次都在方法内
     * {@code HttpClient.newBuilder()...build()} 且从不 close,JDK 每实例一个 selector 线程 +
     * 连接池;小 {@code expires_in} 时按刷新次数<b>无界</b>累积。这与 {@link HttpTransport}
     * 的已知取舍不同 —— 后者的实例数受 MCP 配置条目数限制(有界),这里是按刷新次数无界,
     * 不能沿用"不 close"的取舍。
     *
     * <p>为什么用嵌套 Holder 延迟初始化:本类大量方法(parseChallenge/pkcePair/authorizeUrl/
     * newState)是纯函数,类被它们加载时不应平白多起一个 selector 线程;只有真正走到 token
     * 往返才初始化。代理配置在初始化时读一次 {@code ProxySettings.fromEnv()},与
     * {@link HttpTransport} 构造时同口径(环境变量运行期不变)。
     */
    private static final class HttpHolder {
        static final HttpClient CLIENT = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(dev.jclaudecode.net.Timeouts.connectMillis()))
                .proxy(dev.jclaudecode.net.ProxySettings.fromEnv())
                .build();
    }
}
