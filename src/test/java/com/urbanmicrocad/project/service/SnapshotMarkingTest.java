package com.urbanmicrocad.project.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmicrocad.common.exception.ApiException;
import com.urbanmicrocad.project.dto.SaveSnapshotRequest;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SnapshotMarkingTest {
    @Test
    void checksJunctionLinesAndStraightVisibilityOnSaveAndHistoryRead() throws Exception {
        var mapper = new ObjectMapper();
        var topology = mapper.readTree("""
            {"nodes":[{"id":"a","position":{"x":0,"y":0},"elevation":0,"polygonVertices":[],
              "connectedSegmentIds":[]}],"segments":[]}
            """);
        var rules = mapper.readTree("{\"ruleSets\":[]}");
        var node = (ObjectNode) topology.at("/nodes/0");
        var request = new SaveSnapshotRequest(topology, rules, null);
        SnapshotValidator.validate(request);
        node.put("hideStraightGuides", true);
        var line = node.putArray("junctionLines").addObject().put("type", "DASHED_WHITE");
        line.putObject("start").put("x", -8).put("y", 1);
        line.putObject("end").put("x", 1).put("y", -8);
        SnapshotValidator.validate(request);
        line.putObject("control").put("x", 1).put("y", 1);
        line.put("type", "SOLID_WHITE");
        SnapshotValidator.readHistory(topology, rules, "curve");
        line.putObject("control2").put("x", 1).put("y", -3);
        SnapshotValidator.validate(request);
        SnapshotValidator.readHistory(topology, rules, "automatic-turn");
        var first = line.remove("control");
        assertThatThrownBy(() -> SnapshotValidator.validate(request)).isInstanceOf(ApiException.class);
        line.set("control", first);
        line.putObject("control2").put("x", 3);
        assertThatThrownBy(() -> SnapshotValidator.readHistory(topology, rules, "broken-turn")).isInstanceOf(ApiException.class);
        line.remove("control2");
        node.put("hideStraightGuides", "false");
        assertThatThrownBy(() -> SnapshotValidator.validate(request)).isInstanceOf(ApiException.class);
        node.put("hideStraightGuides", false);
        line.put("type", "AUTO");
        assertThatThrownBy(() -> SnapshotValidator.validate(request)).isInstanceOf(ApiException.class);
        line.put("type", "DASHED_WHITE");
        line.putObject("control").put("x", 3);
        assertThatThrownBy(() -> SnapshotValidator.readHistory(topology, rules, "broken")).isInstanceOf(ApiException.class);
        line.remove("control");
        line.remove("start");
        assertThatThrownBy(() -> SnapshotValidator.validate(request)).isInstanceOf(ApiException.class);
    }

    private ObjectNode straightRoad() throws Exception {
        return (ObjectNode) new ObjectMapper().readTree("""
            {"nodes":[
              {"id":"a","position":{"x":0,"y":0},"elevation":0,"polygonVertices":[],"connectedSegmentIds":["s"]},
              {"id":"b","position":{"x":100,"y":0},"elevation":0,"polygonVertices":[],"connectedSegmentIds":["s"]}],
             "segments":[{"id":"s","startNodeId":"a","endNodeId":"b","length":100,"elevation":{"startZ":0,"endZ":0},
              "profile":{"id":"p","totalWidth":7,"median":{"type":"NONE","width":0},"sidewalk":{"leftWidth":0,"rightWidth":0},"lanes":[
                {"id":"l1","type":"CAR","direction":"FORWARD","width":3.5},{"id":"l2","type":"CAR","direction":"FORWARD","width":3.5}]}}]}
            """);
    }

    @Test
    void comparesBothArrowSourcesOnlyOnWrite() throws Exception {
        var topology = straightRoad();
        var rules = new ObjectMapper().readTree("""
            {"ruleSets":[{"nodeId":"b","laneRestrictions":[],"turnRestrictions":[],"laneConnectors":[],
              "laneArrows":[{"nodeId":"b","laneId":"s:lane:0","allowedDirections":["LEFT","RIGHT"]}]}]}
            """);
        var request = new SaveSnapshotRequest(topology, rules, null);
        SnapshotValidator.validate(request);
        var arrow = topology.putArray("laneArrows").addObject().put("nodeId","b").put("laneId","s:lane:0");
        arrow.put("isManualOverride", true).putArray("allowedDirections").add("RIGHT").add("LEFT");
        SnapshotValidator.validate(request);
        arrow.put("isManualOverride", false);
        assertThatThrownBy(() -> SnapshotValidator.validate(request)).hasMessageContaining("箭头冲突");
        arrow.put("isManualOverride", true).putArray("allowedDirections").add("STRAIGHT");
        SnapshotValidator.readHistory(topology, rules, "legacy");
        assertThatThrownBy(() -> SnapshotValidator.validate(request)).hasMessageContaining("s:lane:0");
        ((ObjectNode) rules.at("/ruleSets/0")).putArray("laneArrows");
        SnapshotValidator.validate(request);
        arrow.putArray("allowedDirections").add("LEFT").add("LEFT");
        assertThatThrownBy(() -> SnapshotValidator.validate(request)).hasMessageContaining("方向重复");
    }

    @Test
    void validatesOptionalOrderedMarkingRanges() throws Exception {
        var topology = straightRoad();
        var rules = new ObjectMapper().readTree("""
            {"laneRestrictions":[{"laneId":"s:lane:0","speedLimit":35,"allowedVehicleTypes":["CAR"]}]}
            """);
        var request = new SaveSnapshotRequest(topology, rules, null);
        SnapshotValidator.validate(request);
        var rule = (ObjectNode) rules.at("/laneRestrictions/0");
        rule.put("speedLimit", -1);
        SnapshotValidator.readHistory(topology, rules, "legacy");
        assertThatThrownBy(() -> SnapshotValidator.validate(request)).hasMessageContaining("speedLimit");
        rule.put("speedLimit", 35).putArray("allowedVehicleTypes").add("UNKNOWN");
        assertThatThrownBy(() -> SnapshotValidator.validate(request)).hasMessageContaining("allowedVehicleTypes");
        rule.putArray("allowedVehicleTypes").add("CAR");
        var profile = (ObjectNode) topology.at("/segments/0/profile");
        profile.put("totalWidth", .1);
        SnapshotValidator.readHistory(topology, rules, "legacy");
        assertThatThrownBy(() -> SnapshotValidator.validate(request)).hasMessageContaining("totalWidth");
        profile.put("totalWidth", 7);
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
