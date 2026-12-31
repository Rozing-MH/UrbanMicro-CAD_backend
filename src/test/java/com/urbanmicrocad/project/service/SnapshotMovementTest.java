package com.urbanmicrocad.project.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmicrocad.common.exception.ApiException;
import com.urbanmicrocad.project.dto.SaveSnapshotRequest;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SnapshotMovementTest {
    @Test
    void checksOptionalMovementOnSignalSteps() throws Exception {
        var mapper = new ObjectMapper();
        var topology = mapper.readTree("""
            {"nodes":[{"id":"n","position":{"x":0,"y":0},"elevation":0,"polygonVertices":[],
            "connectedSegmentIds":[]}],"segments":[]}
            """);
        var rules = mapper.readTree("""
            {"trafficLights":[{"id":"l","nodeId":"n","sensors":[],"steps":[{"minGreenTime":5,"maxGreenTime":30,"yellowTime":3,"allRedTime":1,
            "greenLanes":[],"sensorBindings":[]}]}]}
            """);
        var step = (ObjectNode) rules.at("/trafficLights/0/steps/0");
        var request = new SaveSnapshotRequest(topology, rules, null);
        SnapshotValidator.validate(request);
        for (String group : new String[]{"LEFT", "THROUGH", "ALL"}) {
            step.put("movement", group);
            SnapshotValidator.validate(request);
        }
        step.put("minGreenTime", 31);
        SnapshotValidator.readHistory(topology, rules, "legacy");
        assertThatThrownBy(() -> SnapshotValidator.validate(request)).hasMessageContaining("minGreenTime");
        step.put("minGreenTime", 5).put("yellowTime", 1.2);
        assertThatThrownBy(() -> SnapshotValidator.validate(request)).hasMessageContaining("yellowTime");
        step.put("yellowTime", 1.5);
        step.put("movement", "INVALID");
        assertThatThrownBy(() -> SnapshotValidator.validate(request)).isInstanceOf(ApiException.class);
    }
}
