package com.crm.repository;

import com.crm.entity.UtmLink;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface UtmLinkRepository extends JpaRepository<UtmLink, Long> {

    List<UtmLink> findAllByOrderByCreatedAtDescIdDesc();

    List<UtmLink> findByArchivedOrderByCreatedAtDescIdDesc(Boolean archived);
}
