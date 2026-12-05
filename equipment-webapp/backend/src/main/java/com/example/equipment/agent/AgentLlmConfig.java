package com.example.equipment.agent;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.PropertySource;

/**
 * 加载智能体独立配置（agent-llm.properties）
 * 与主配置 application.yml 分离：大模型密钥单独一个文件，便于替换/不外泄
 */
@Configuration
@PropertySource(value = "classpath:agent-llm.properties", encoding = "UTF-8")
public class AgentLlmConfig {
}
