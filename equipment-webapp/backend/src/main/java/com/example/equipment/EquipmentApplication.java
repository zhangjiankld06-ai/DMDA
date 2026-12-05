package com.example.equipment;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 启动类：Spring Boot 应用的入口
 * @SpringBootApplication = 自动配置 + 组件扫描（扫描本包及子包下的所有 Bean）
 */
@SpringBootApplication
public class EquipmentApplication {

    public static void main(String[] args) {
        SpringApplication.run(EquipmentApplication.class, args);
    }
}
