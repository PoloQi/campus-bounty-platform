package com.campus.bounty.assistant;

/**
 * 模型调用失败。{@code code} 直接进 {@code ApiResponse}，前端据此决定文案与能否重试。
 *
 * <p>区分四种，是因为它们对用户的意义完全不同：
 * 配置错误重试一万次都没用；上游故障等一会儿就好；超时可以原样重发；
 * 空答案则是「模型说了空话」，同样值得重试一次。
 */
public class LlmException extends RuntimeException {
    /** 未启用、缺 key、上游鉴权失败 */
    public static final int CODE_CONFIG = 50300;
    /** 上游异常或空答案 */
    public static final int CODE_UPSTREAM = 50200;
    /** 上游超时 */
    public static final int CODE_TIMEOUT = 50400;

    private final int code;

    public LlmException(int code, String message) {
        super(message);
        this.code = code;
    }

    public LlmException(int code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public int getCode() {
        return code;
    }

    public static LlmException config(String message) {
        return new LlmException(CODE_CONFIG, message);
    }

    public static LlmException upstream(String message) {
        return new LlmException(CODE_UPSTREAM, message);
    }

    public static LlmException timeout(String message, Throwable cause) {
        return new LlmException(CODE_TIMEOUT, message, cause);
    }
}
