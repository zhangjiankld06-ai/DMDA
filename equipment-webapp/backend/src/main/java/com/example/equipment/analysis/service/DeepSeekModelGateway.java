package com.example.equipment.analysis.service;

import com.example.equipment.agent.DeepSeekClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class DeepSeekModelGateway implements ModelGateway {

    private final DeepSeekClient client;
    private final ObjectMapper objectMapper;

    @Override
    public Map<String, Object> generateAdvice(String prompt) {
        if (!client.configured()) {
            throw new UnavailableException("大模型未配置");
        }
        List<Map<String, Object>> messages = List.of(
                Map.of("role", "system", "content", systemPrompt()),
                Map.of("role", "user", "content", prompt));
        Map<String, Object> response;
        try {
            response = client.chat(messages, List.of(), null, true);
        } catch (IllegalStateException e) {
            throw new OutputRejectedException("模型响应不是合法 JSON", e);
        } catch (RuntimeException e) {
            throw new UnavailableException("大模型不可用", e);
        }
        return structuredOutput(response);
    }

    @Override
    public String modelVersion() {
        return client.model();
    }

    private Map<String, Object> structuredOutput(Map<String, Object> response) {
        try {
            if (response == null || !(response.get("choices") instanceof List<?> choices)
                    || choices.isEmpty() || !(choices.get(0) instanceof Map<?, ?> choice)
                    || !(choice.get("message") instanceof Map<?, ?> message)
                    || !(message.get("content") instanceof String content) || content.isBlank()) {
                throw new OutputRejectedException("模型响应缺少 choices/message/content");
            }
            Object parsed = objectMapper.readerFor(Object.class)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(content);
            if (!(parsed instanceof Map<?, ?> output)) {
                throw new OutputRejectedException("模型输出 JSON 必须是对象");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> result = (Map<String, Object>) output;
            return result;
        } catch (OutputRejectedException e) {
            throw e;
        } catch (JsonProcessingException e) {
            throw new OutputRejectedException("模型输出不是合法 JSON", e);
        } catch (RuntimeException e) {
            throw new OutputRejectedException("模型输出结构无法读取", e);
        }
    }

    private String systemPrompt() {
        return "你是设备检修建议组织器。只能依据用户提供的本次已发布证据输出 JSON 对象，"
                + "字段必须为 summary、checkItems、riskNote、citationIds。"
                + "checkItems 是非空字符串数组，citationIds 只能使用证据中的完整 citationId。"
                + "历史案例原因只能作为历史信息，不得断言为当前设备故障；证据不足不得编造结论。";
    }
}
