package com.example.equipment.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * DeepSeek（OpenAI 兼容协议）客户端
 * 只做一件事：把 messages + tools 发过去，拿回 JSON
 */
@Slf4j
@Component
public class DeepSeekClient {

    @Value("${agent.llm.base-url:https://api.deepseek.com}")
    private String baseUrl;

    @Value("${agent.llm.api-key:}")
    private String apiKey;

    @Value("${agent.llm.model:deepseek-chat}")
    private String model;

    /** 视觉模型（支持图片输入，如 deepseek-flash） */
    @Value("${agent.llm.vision-model:deepseek-flash}")
    private String visionModel;

    @Value("${agent.llm.temperature:0.2}")
    private double temperature;

    private final ObjectMapper mapper = new ObjectMapper();
    private RestClient client;

    private RestClient client() {
        if (client == null) {
            SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
            f.setConnectTimeout((int) Duration.ofSeconds(15).toMillis());
            f.setReadTimeout((int) Duration.ofSeconds(120).toMillis());
            client = RestClient.builder()
                    .baseUrl(baseUrl)
                    .requestFactory(f)
                    .defaultHeader("Authorization", "Bearer " + apiKey)
                    .build();
        }
        return client;
    }

    /** 是否已配置密钥 */
    public boolean configured() {
        return apiKey != null && !apiKey.isBlank();
    }

    public String model() {
        return model;
    }

    public String visionModel() {
        return visionModel;
    }

    /**
     * 调用对话补全
     * @param messages OpenAI 格式消息列表
     * @param tools    工具清单（可为 null）
     */
    public Map<String, Object> chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools) {
        return chat(messages, tools, null, false);
    }

    /**
     * @param modelOverride 指定模型（如视觉模型）；null 用默认
     * @param jsonMode      要求返回 JSON 对象
     */
    public Map<String, Object> chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools,
                                    String modelOverride, boolean jsonMode) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("model", modelOverride != null && !modelOverride.isBlank() ? modelOverride : model);
        body.put("messages", messages);
        body.put("temperature", temperature);
        if (tools != null && !tools.isEmpty()) {
            body.put("tools", tools);
            body.put("tool_choice", "auto");
        }
        if (jsonMode) {
            body.put("response_format", java.util.Map.of("type", "json_object"));
        }
        String resp = client().post()
                .uri("/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(String.class);
        try {
            return mapper.readValue(resp, Map.class);
        } catch (Exception e) {
            throw new IllegalStateException("解析大模型响应失败：" + e.getMessage(), e);
        }
    }
}
