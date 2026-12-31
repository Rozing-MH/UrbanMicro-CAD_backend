package com.urbanmicrocad.report.dto;

import java.time.OffsetDateTime;
import java.util.UUID;

public record ReportSummary(
    UUID id,
    UUID projectId,
    OffsetDateTime createdAt,
    String networkLOS,
    Double averageDelay,
    Integer projectVersion,
    Integer windowEnd,
    int trajectoryCount
) {
    public ReportSummary(UUID id, UUID projectId, OffsetDateTime createdAt, String networkLOS, Double averageDelay,
                         Integer projectVersion, Integer windowEnd) {
        this(id, projectId, createdAt, networkLOS, averageDelay, projectVersion, windowEnd, 0);
    }

    public ReportSummary(UUID id, UUID projectId, OffsetDateTime createdAt, String networkLOS, double averageDelay) {
        this(id, projectId, createdAt, networkLOS, averageDelay, null, null);
    }
}
