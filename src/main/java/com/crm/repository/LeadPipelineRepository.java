package com.crm.repository;

import com.crm.entity.LeadPipeline;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface LeadPipelineRepository extends JpaRepository<LeadPipeline, Long> {

    List<LeadPipeline> findAllByOrderBySortOrderAscIdAsc();

    Optional<LeadPipeline> findByCode(String code);

    boolean existsByCode(String code);

    @Query(value = "SELECT COALESCE(MAX(p.sortOrder), 0) FROM LeadPipeline p")
    int findMaxSortOrder();
}
