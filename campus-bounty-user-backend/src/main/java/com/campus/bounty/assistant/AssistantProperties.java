package com.campus.bounty.assistant;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 智能客服的全部可调参数。
 *
 * <p>集中在一处的理由与 {@code CreditProperties} 相同：这些数字会被逐条追问
 * （为什么配额是 30、为什么不流式、为什么历史只留 8 条），散在代码里就只能靠人回忆。
 *
 * <p>刻意不用 {@code @Data}：配置类需要默认值，而全参构造加 Lombok 生成器
 * 反而会让「没配这个键时是什么」变得难以确定。
 */
@Component
@ConfigurationProperties(prefix = "app.assistant")
@Getter
@Setter
public class AssistantProperties {
    /** 总开关。false 时服务照常启动，入口隐藏，直接调 chat 返回 50300 */
    private boolean enabled = false;
    /** OpenAI 兼容服务的根地址，客户端会拼 /chat/completions */
    private String baseUrl = "https://api.deepseek.com";
    private String apiKey = "";
    private String model = "deepseek-chat";
    /** 每人每日提问上限，只统计成功回答 */
    private int dailyQuota = 30;
    private int connectTimeoutSeconds = 5;
    private int readTimeoutSeconds = 45;
    private int maxHistoryMessages = 8;
    private int maxHistoryChars = 6000;
    private int maxMessageChars = 1000;
    private int maxAnswerTokens = 700;
    private int maxAnswerChars = 4000;
    private double temperature = 0.2;
    /** 是否允许预取本人只读数据。关掉后退化成纯规则答疑 */
    private boolean contextEnabled = true;
    private int contextMaxModules = 2;
    private int contextMaxItems = 3;

    public boolean hasApiKey() {
        return apiKey != null && !apiKey.isBlank();
    }

    public String normalizedBaseUrl() {
        String value = baseUrl == null ? "" : baseUrl.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    public String safeModel() {
        return model == null || model.isBlank() ? "deepseek-chat" : model.trim();
    }
}
