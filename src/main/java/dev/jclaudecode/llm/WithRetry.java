package dev.jclaudecode.llm;

import java.io.IOException;
import java.util.Random;

/**
 * API 重试工具(notes/08/09 学习:429 限流 / 529 过载 / 网络超时)。
 * 指数退避:{@code delay = BASE * 2^attempt + jitter},上限 {@link #MAX_DELAY_MS}。
 *
 * <p><b>现状(重要)</b>:本类<b>当前没有任何调用方</b> —— 重试尚未接入 Provider,
 * 也就是说 429/529/超时目前并不会真的重试,能力处于"已实现但未接线"状态。
 * 典型接线方式:在调用 {@code ChatProvider#stream} 的循环里 {@code catch (IOException e)},
 * 先用 {@link #shouldRetry} 取延迟,返回值小于 0 就原样抛出,否则先 {@link #sleep} 再进入下一次尝试。
 * 接线的合适位置是 {@code stream} 的调用侧(或在其外层包一个重试执行器),
 * 这样 Anthropic 与 OpenAI 兼容两条链路可同时受益。
 *
 * <p>已知限制:{@link #shouldRetry} 只按异常<b>消息串</b>匹配(Provider 目前只把状态码与响应体
 * 拼进 IOException 的 message),既不解析 {@code Retry-After} 响应头,也不覆盖 500/502/503/504
 * 这类同样值得重试的服务端错误。要修正这些,需先让 Provider 抛出携带状态码与响应头的异常类型。
 */
public final class WithRetry {

    /** 首次重试的基准延迟(ms);第 attempt 次为 {@code BASE * 2^attempt}。 */
    public static final long BASE_DELAY_MS = 1000;
    /** 退避上限(ms):避免第 2、3 次重试把延迟放大到分钟级,拖垮交互式体验。 */
    public static final long MAX_DELAY_MS = 30_000;
    /** 最大尝试次数(含首次调用):attempt 从 0 计,达到该值即不再重试。 */
    public static final int MAX_ATTEMPTS = 3;

    private static final Random RNG = new Random();

    private WithRetry() {
    }

    /**
     * 判断给定异常是否值得重试,并顺带算出应等待的退避时长。
     *
     * <p>匹配方式是扫异常消息里的关键字(429 / rate_limit / 529 / overloaded / timed out /
     * Connection reset / EPIPE 等)。这意味着判定结果取决于 Provider 抛 IOException 时是否把
     * 状态码拼进了消息 —— 目前两家 Provider 都会拼,但这是隐式契约,改动消息格式会静默破坏重试。
     *
     * @param error   模型调用抛出的 IOException;消息为 null 时按不可重试处理
     * @param attempt 已尝试次数,从 0 起算;{@code attempt >= MAX_ATTEMPTS} 时直接放弃
     * @return 应等待的毫秒数(含抖动,可能为 0);<b>返回负数(-1)表示不该重试</b>,
     *         调用方应把原异常继续抛出
     */
    public static long shouldRetry(IOException error, int attempt) {
        if (attempt >= MAX_ATTEMPTS) {
            return -1;
        }
        String msg = error.getMessage() == null ? "" : error.getMessage();
        // 429 速率限制
        if (msg.contains("429") || msg.contains("rate_limit") || msg.contains("Server is busy")) {
            return computeDelay(attempt);
        }
        // 529 过载
        if (msg.contains("529") || msg.contains("overloaded")) {
            return computeDelay(attempt);
        }
        // 网络超时 / 连接重置
        if (msg.contains("timed out") || msg.contains("Connection reset")
                || msg.contains("connection error") || msg.contains("EPIPE")) {
            return computeDelay(attempt);
        }
        return -1;
    }

    /**
     * 计算第 attempt 次重试的退避延迟:基准值按 2 的幂增长并夹到上限,再叠加抖动。
     *
     * @param attempt 已尝试次数,从 0 起算
     * @return 退避毫秒数,已被 {@link #MAX_DELAY_MS} 夹住且不小于 0
     */
    private static long computeDelay(int attempt) {
        long delay = BASE_DELAY_MS * (1L << attempt);
        delay = Math.min(delay, MAX_DELAY_MS);
        // 加 jitter(±25%):限流通常是"同一时刻一大批发请求一起退避又一起重试",
        // 固定延迟会让它们持续对齐成尖峰,把服务端再次打挂。随机抖动把这些重试摊平。
        long jitter = (long) (delay * 0.25 * (RNG.nextDouble() * 2 - 1));
        return Math.max(0, delay + jitter);
    }

    /**
     * 休眠指定的退避时长,通常配合 {@link #shouldRetry} 的返回值使用。
     *
     * <p>只是 {@code Thread.sleep} 的薄封装:抽成方法是为了让测试能直接验证"中断会透传",
     * 也方便将来在这里接入可配置的时钟。
     *
     * @param ms 休眠毫秒数;由 {@link #shouldRetry} 返回,调用前应确认其不为负
     * @throws InterruptedException 休眠期间线程被中断(尊重用户中断,不上吞)。
     *                              中断标记仍保持置位,调用方有责任继续传播或显式清理
     */
    public static void sleep(long ms) throws InterruptedException {
        Thread.sleep(ms);
    }
}
