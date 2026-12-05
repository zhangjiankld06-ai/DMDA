package com.example.equipment.packageimport.repository;

import com.example.equipment.packageimport.entity.ImportPackage;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImportPackageRepository extends JpaRepository<ImportPackage, Long> {
    Optional<ImportPackage> findByPackageNo(String packageNo);
    List<ImportPackage> findTop30ByOrderByIdDesc();
}
