package com.crm.repository;

import com.crm.entity.LeadRejectReason;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface LeadRejectReasonRepository extends JpaRepository<LeadRejectReason, Long> {

    List<LeadRejectReason> findAllByOrderBySortOrderAscIdAsc();

    List<LeadRejectReason> findByIsActiveTrueOrderBySortOrderAscIdAsc();

    @Query(value = "SELECT COALESCE(MAX(r.sortOrder), 0) FROM LeadRejectReason r")
    int findMaxSortOrder();
}
