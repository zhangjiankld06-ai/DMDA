package com.example.equipment.archive;

import java.util.List;
import java.util.Optional;

/** 只接受服务端已鉴权的设备，不接受浏览器传入的模板。 */
@FunctionalInterface
public interface LedgerTemplateProvider {
    record Target(String featureId, String code, String target, String name, String unit,
                  String kind, int length, Integer digits) {}

    record Template(String source, String templateId, String templateVersion,
                    List<String> equipmentIds, List<Target> fields) {}

    Optional<Template> forDevice(ArchiveData.Device device);
}
