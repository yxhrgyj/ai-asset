package com.company.aiasset.audit;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

@Service
public class AuditLogService {
    private final AuditLogRepository logs;

    public AuditLogService(AuditLogRepository logs) {
        this.logs = logs;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(UUID actorId, String action, String targetType, UUID targetId, Map<String, ?> detail) {
        logs.save(new AuditLog(actorId, action, targetType, targetId, detail));
    }
}
