package com.company.aiasset.audit;

import org.springframework.data.repository.Repository;

interface AuditLogRepository extends Repository<AuditLog, Long> {
    AuditLog save(AuditLog entry);
}
