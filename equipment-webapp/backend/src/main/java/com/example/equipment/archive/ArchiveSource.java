package com.example.equipment.archive;

import java.util.List;
import com.example.equipment.platform.identity.PlatformUser;
import static com.example.equipment.archive.ArchiveData.*;

/** 只读适配层。调用方不指定来源系统、附件路径或识别结果 ID。 */
public interface ArchiveSource {
    List<Device> search(PlatformUser user, String keyword, int offset, int limit);
    Device device(long id, boolean lock);
    List<FileVersion> files(long id);
    List<Field> fields(long id);
    List<Maintenance> maintenance(long id);
    List<Part> bom(long id);
}
