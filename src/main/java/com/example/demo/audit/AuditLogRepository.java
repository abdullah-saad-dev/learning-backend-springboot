package com.example.demo.audit;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface AuditLogRepository extends JpaRepository<AuditLog, UUID> {

    List<AuditLog> findByEntityTypeAndEntityIdOrderByCreatedAtDesc(String entityType, UUID entityId);

    @Query("""
            select a from AuditLog a
            where a.projectId = :projectId
            order by a.createdAt desc, a.id desc
            """)
    List<AuditLog> findProjectActivity(@Param("projectId") UUID projectId, Pageable pageable);
}
