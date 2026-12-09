package com.campus.bounty.assistant;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI 兼容的 Chat Completions 客户端。
 *
 * <p>不引入任何 SDK：一个 POST、一个 JSON，用 spring-web 自带的 {@link RestClient} 就够。
 * 多一个依赖就多一处版本冲突，也多一处「SDK 升级把我 API 用法改了」的风险。
 *
 * <p>日志纪律：只记耗时、状态码与异常类型。<b>不记</b>请求头、请求体、key 与完整响应——
 * 请求体里有用户的余额与退款记录，那些东西不该出现在日志文件里。
 */
@Slf4j
@Component
public class OpenAiCompatibleLlmClient implements LlmClient {
    private final AssistantProperties properties;

    /** key 可能在运行期被换掉（改环境变量重启），用指纹判断要不要重建 */
    private volatile String fingerprint;
    private volatile RestClient client;

    public OpenAiCompatibleLlmClient(AssistantProperties properties) {
        this.properties = properties;
    }

    public boolean configured() {
        return properties.normalizedBaseUrl().length() > 0 && properties.hasApiKey();
    }

    @Override
    public String complete(List<LlmMessage> messages) {
        if (!configured()) {
            throw LlmException.config("智能助手还没有配置模型服务");
        }
        long started = System.currentTimeMillis();
        try {
            // 只取 choices[0].message.content 这一个字段，所以按 Map 解析：
            // 少一组 DTO，也就少一处「上游多返回一个字段就解析失败」的脆弱点
            Map<String, Object> response = client().post()
                    .uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload(messages))
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {
                    });
            String content = contentOf(response);
            if (content.isBlank()) {
                throw LlmException.upstream("模型返回了空答案");
            }
            log.info("assistant llm ok cost={}ms", System.currentTimeMillis() - started);
            return content.strip();
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            log.warn("assistant llm http error status={} cost={}ms", status,
                    System.currentTimeMillis() - started);
            if (status == 401 || status == 403) {
                throw LlmException.config("模型服务鉴权失败，请检查 API key");
            }
            if (status == 429) {
                throw LlmException.upstream("模型服务繁忙，请稍后再试");
            }
            throw LlmException.upstream("模型服务返回错误（HTTP " + status + "）");
        } catch (ResourceAccessException e) {
            // 连接与读取超时都会落到这里：RestClient 不区分，统一按「超时」报，用户重试即可
            log.warn("assistant llm timeout cost={}ms error={}", System.currentTimeMillis() - started,
                    e.getClass().getSimpleName());
            throw LlmException.timeout("模型服务响应超时，请稍后重试", e);
        } catch (RestClientException e) {
            log.warn("assistant llm failed cost={}ms error={}", System.currentTimeMillis() - started,
                    e.getClass().getSimpleName());
            throw LlmException.upstream("模型服务暂时不可用");
        }
    }

    private Map<String, Object> payload(List<LlmMessage> messages) {
        List<Map<String, String>> body = new ArrayList<>();
        for (LlmMessage message : messages) {
            Map<String, String> item = new LinkedHashMap<>();
            item.put("role", message.role());
            item.put("content", message.content());
            body.add(item);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", properties.safeModel());
        payload.put("messages", body);
        payload.put("temperature", properties.getTemperature());
        payload.put("max_tokens", Math.max(64, properties.getMaxAnswerTokens()));
        // 非流式：前端一次拿到完整回答，少一套 SSE 解析、少一类「连接被中间层缓冲」的故障
        payload.put("stream", false);
        return payload;
    }

    /** 从 OpenAI 兼容响应里取出 choices[0].message.content；结构不对返回空串 */
    @SuppressWarnings("unchecked")
    private String contentOf(Map<String, Object> response) {
        if (response == null) {
            return "";
        }
        Object choices = response.get("choices");
        if (!(choices instanceof List<?> list) || list.isEmpty()) {
            return "";
        }
        if (!(list.get(0) instanceof Map<?, ?> choice)) {
            return "";
        }
        Object message = choice.get("message");
        if (!(message instanceof Map<?, ?> map)) {
            return "";
        }
        Object content = map.get("content");
        return content == null ? "" : content.toString();
    }

    private RestClient client() {
        // key 只参与指纹计算，不进任何一处日志
        String key = properties.normalizedBaseUrl() + "|" + Integer.toHexString(properties.getApiKey().hashCode())
                + "|" + properties.getConnectTimeoutSeconds() + "|" + properties.getReadTimeoutSeconds();
        RestClient current = client;
        if (current != null && key.equals(fingerprint)) {
            return current;
        }
        synchronized (this) {
            if (client == null || !key.equals(fingerprint)) {
                SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
                factory.setConnectTimeout(Duration.ofSeconds(Math.max(1, properties.getConnectTimeoutSeconds())));
                factory.setReadTimeout(Duration.ofSeconds(Math.max(1, properties.getReadTimeoutSeconds())));
                client = RestClient.builder()
                        .baseUrl(properties.normalizedBaseUrl())
                        .requestFactory(factory)
                        .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.getApiKey())
                        .build();
                fingerprint = key;
            }
            return client;
        }
    }
}
