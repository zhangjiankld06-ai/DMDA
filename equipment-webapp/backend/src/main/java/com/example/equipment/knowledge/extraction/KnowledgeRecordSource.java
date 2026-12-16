package com.example.equipment.knowledge.extraction;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/** 只读来源。适配器在已授权的设备和事件范围内依据服务端身份确定各记录可见性。 */
@FunctionalInterface
public interface KnowledgeRecordSource {
    record Entry(String source, String equipmentId, String eventId, String type,
                 String recordId, String version, boolean visible, JsonNode fields) {}

    List<Entry> read(String source, String equipmentId, String eventId);
}
