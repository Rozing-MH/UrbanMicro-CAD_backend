package com.urbanmicrocad.project.dto;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record SaveSnapshotRequest(
    @NotNull(message = "缺少拓扑数据") JsonNode topologyData,
    @NotNull(message = "缺少规则数据") JsonNode ruleData,
    @Size(max = 200, message = "快照说明不能超过 200 字") String description,
    @Size(max = 1000, message = "工程描述不能超过 1000 字") String projectDescription,
    Integer baseVersion
) {
    public SaveSnapshotRequest(JsonNode topologyData, JsonNode ruleData, String description) {
        this(topologyData, ruleData, description, null, null);
    }
}
