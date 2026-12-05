package com.example.equipment.packageimport.repository;

import com.example.equipment.packageimport.entity.PackageFile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PackageFileRepository extends JpaRepository<PackageFile, Long> {
    List<PackageFile> findByPackageIdOrderByIdAsc(Long packageId);
    List<PackageFile> findByPackageIdAndStatus(Long packageId, String status);
    long countByPackageId(Long packageId);
}
