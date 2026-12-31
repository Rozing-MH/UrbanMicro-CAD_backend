package com.urbanmicrocad.project.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmicrocad.common.exception.ApiException;
import com.urbanmicrocad.project.dto.SaveSnapshotRequest;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SnapshotEnvironmentTest {
    @Test
    void checksSparsePaintOnWriteAndHistoryRead() throws Exception {
        var mapper = new ObjectMapper();
        var topology = (ObjectNode) mapper.readTree("{\"nodes\":[],\"segments\":[]}");
        var rules = mapper.readTree("{\"ruleSets\":[]}");
        var request = new SaveSnapshotRequest(topology, rules, null);
        SnapshotValidator.validate(request);
        var layer = (ObjectNode) mapper.readTree("""
            {"autoBuildings":false,"autoRiver":true,
             "areas":[{"id":1,"kind":"BLOCK","name":"青云里"},{"id":2,"kind":"RIVER","name":"清溪"}],
             "spans":[[-1,-3,0,1],[-1,0,4,2],[0,0,1,0]]}
            """);
        topology.set("environment", layer);
        SnapshotValidator.validate(request);
        SnapshotValidator.readHistory(topology, rules, "环境");
        for (String bad : List.of("[0,0,5,3]", "[-1,-1,0,2]", "[2047,0,4,2]", "[1,0,2046,2]",
                "[1,0,2.5,2]", "[0,0,1]", "[1,0,0,1]", "[1,1,2,4294967297]")) {
            var rows = layer.withArray("spans");
            rows.add(mapper.readTree(bad));
            assertThatThrownBy(() -> SnapshotValidator.validate(request)).isInstanceOf(ApiException.class);
            assertThatThrownBy(() -> SnapshotValidator.readHistory(topology, rules, "错误")).isInstanceOf(ApiException.class);
            rows.remove(rows.size() - 1);
        }
        ((ObjectNode) layer.at("/areas/0")).put("name", " ");
        assertThatThrownBy(() -> SnapshotValidator.validate(request)).isInstanceOf(ApiException.class);
    }
}
