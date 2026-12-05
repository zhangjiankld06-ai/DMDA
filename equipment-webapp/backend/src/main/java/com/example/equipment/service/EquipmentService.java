package com.example.equipment.service;

import com.example.equipment.entity.Equipment;
import com.example.equipment.repository.EquipmentRepository;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 业务层：封装查询逻辑，Controller 只管接参和返回
 *
 * 动态查询用 JPA Specification（条件拼装器）：
 * 有值才拼条件，没值就跳过 —— 和参考项目 wikin-demo 的 JPA 动态查询工具是同一思想
 */
@Service
@RequiredArgsConstructor
public class EquipmentService {

    private final EquipmentRepository repository;

    /**
     * 分页 + 多条件动态查询
     */
    public Page<Equipment> search(String keyword, String specialty, String status,
                                 String grade, String isSpecial, String companyCode,
                                 int page, int size) {
        Specification<Equipment> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            // 关键字：设备名称 / 位号 / 编码 三列模糊匹配
            if (keyword != null && !keyword.isBlank()) {
                String like = "%" + keyword.trim() + "%";
                predicates.add(cb.or(
                        cb.like(root.get("equipmentName"), like),
                        cb.like(root.get("tagNumber"), like),
                        cb.like(root.get("equipmentCode"), like)
                ));
            }
            if (notBlank(specialty))   predicates.add(cb.equal(root.get("specialty"), specialty));
            if (notBlank(status))     predicates.add(cb.equal(root.get("status"), status));
            if (notBlank(grade))      predicates.add(cb.equal(root.get("grade"), grade));
            if (notBlank(isSpecial))  predicates.add(cb.equal(root.get("isSpecial"), isSpecial));
            if (notBlank(companyCode)) predicates.add(cb.equal(root.get("companyCode"), companyCode));

            return cb.and(predicates.toArray(new Predicate[0]));
        };

        // 页码从 0 开始计；按 id 升序保证分页稳定
        PageRequest pageRequest = PageRequest.of(Math.max(page - 1, 0), Math.min(size, 200),
                Sort.by(Sort.Direction.ASC, "id"));
        return repository.findAll(spec, pageRequest);
    }

    public Equipment getById(Long id) {
        return repository.findById(id).orElse(null);
    }

    private boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
