package com.urbanmicrocad.project.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmicrocad.common.exception.ApiException;
import com.urbanmicrocad.project.dto.SaveSnapshotRequest;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SnapshotMarkingTest {
    @Test
    void validatesOptionalOrderedMarkingRanges() throws Exception {
        var mapper = new ObjectMapper();
        var topology = mapper.readTree("""
            {"nodes":[
              {"id":"a","position":{"x":0,"y":0},"elevation":0,"polygonVertices":[],"connectedSegmentIds":["s"]},
              {"id":"b","position":{"x":100,"y":0},"elevation":0,"polygonVertices":[],"connectedSegmentIds":["s"]}],
             "segments":[{"id":"s","startNodeId":"a","endNodeId":"b","length":100,"elevation":{"startZ":0,"endZ":0},
              "profile":{"totalWidth":7,"median":{"width":0},"sidewalk":{"leftWidth":0,"rightWidth":0},"lanes":[
                {"type":"CAR","direction":"FORWARD","width":3.5},{"type":"CAR","direction":"FORWARD","width":3.5}]}}]}
            """);
        var rules = mapper.readTree("""
            {"laneRestrictions":[{"laneId":"s:lane:0","speedLimit":35,"allowedVehicleTypes":["CAR"]}]}
            """);
        var request = new SaveSnapshotRequest(topology, rules, null);
        SnapshotValidator.validate(request);
        var rule = (ObjectNode) rules.at("/laneRestrictions/0");
        var ranges = rule.putArray("markingRanges");
        ranges.addObject().put("start", 0).put("end", .3).put("type", "DASHED_WHITE");
        var last = ranges.addObject().put("start", .3).put("end", 1).put("type", "SOLID_WHITE");
        SnapshotValidator.validate(request);
        for (double start : new double[]{-.1, .29, 1, 1.1}) {
            last.put("start", start);
            assertThatThrownBy(() -> SnapshotValidator.validate(request)).isInstanceOf(ApiException.class);
        }
        last.put("start", .6).put("end", 1.01);
        assertThatThrownBy(() -> SnapshotValidator.validate(request)).isInstanceOf(ApiException.class);
        last.put("end", .9).put("type", "AUTO");
        assertThatThrownBy(() -> SnapshotValidator.validate(request)).isInstanceOf(ApiException.class);
    }
}
