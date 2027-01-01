package com.urbanmicrocad.project.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmicrocad.common.validation.CrossSectionValidator;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static com.urbanmicrocad.project.service.SnapshotValidator.VEHICLES;
import static com.urbanmicrocad.project.service.SnapshotValidator.check;

/** 仅在结构、引用及车道重建已通过后调用。未配出口、空绿灯和待填 OD 可作为草稿。 */
record SnapshotWriteRules(Map<String, Lane> lanes) {
    record Lane(JsonNode segment, String direction) {
        String start() { return segment.get("startNodeId").asText(); }
        String end() { return segment.get("endNodeId").asText(); }

        boolean at(String node, boolean incoming) {
            if ("BOTH".equals(direction)) return start().equals(node) || end().equals(node);
            return ("FORWARD".equals(direction) == incoming ? end() : start()).equals(node);
        }
    }

    void validate(JsonNode topology, JsonNode rules) {
        var simulation = rules.path("simulation");
        if (simulation.has("runtime")) runtime(simulation.get("runtime"));
        for (var segment : topology.path("segments")) {
            if (segment.has("furniture")) {
                check(Set.of("VIADUCT", "NONE").contains(segment.get("furniture").asText()), "路段 furniture");
            }
            CrossSectionValidator.validate(segment.path("profile"), "路段 " + segment.get("id").asText() + ".profile");
        }
        var arrows = new HashMap<ArrowKey, ArrowValue>();
        for (var arrow : topology.path("laneArrows")) checkArrow(arrow, arrows);
        if (rules.has("ruleSets")) {
            for (var group : rules.path("ruleSets")) {
                for (var arrow : group.path("laneArrows")) checkArrow(arrow, arrows);
                group(group, group.get("nodeId").asText());
                if (group.hasNonNull("trafficLight")) light(group.get("trafficLight"));
            }
        } else {
            group(rules, null);
            for (var light : rules.path("trafficLights")) light(light);
        }
    }

    private static void runtime(JsonNode runtime) {
        String path = "simulation.runtime";
        positive(runtime, "speedLimit", path);
        var specs = runtime.path("specs");
        check(specs.isObject() && specs.size() == VEHICLES.size(), path + ".specs 车型不完整");
        for (String type : VEHICLES) {
            var spec = specs.path(type);
            String at = path + ".specs." + type;
            check(type.equals(spec.path("type").asText()), at + ".type");
            for (String key : Set.of("maxSpeed", "length", "width", "acceleration", "comfortableDeceleration")) {
                positive(spec, key, at);
            }
        }
    }

    private record ArrowKey(String node, String lane) {}
    private record ArrowValue(Set<String> directions, boolean manual) {}

    private void checkArrow(JsonNode arrow, Map<ArrowKey, ArrowValue> arrows) {
        String lane = arrow.get("laneId").asText();
        String node = arrow.get("nodeId").asText();
        String at = "节点 " + node + " laneArrows 车道 " + lane;
        check(lanes.get(lane).at(node, true), at + " 不是进口");
        check(!arrow.has("isManualOverride") || arrow.get("isManualOverride").isBoolean(), at + " isManualOverride 须为布尔值");
        var directions = new HashSet<String>();
        for (var direction : arrow.get("allowedDirections")) {
            check(directions.add(direction.asText()), at + " allowedDirections 方向重复");
        }
        var value = new ArrowValue(directions, arrow.path("isManualOverride").asBoolean(true));
        var previous = arrows.putIfAbsent(new ArrowKey(node, lane), value);
        check(previous == null || previous.equals(value), at + " 拓扑与规则箭头冲突");
    }

    private void group(JsonNode group, String node) {
        for (var item : group.path("laneRestrictions")) {
            var rule = node == null ? item : item.get("restriction");
            String id = item.get("laneId").asText();
            String at = "车道 " + id + " ";
            check(rule.get("speedLimit").doubleValue() > 0, at + "speedLimit 须为正数");
            var allowed = new HashSet<String>();
            for (var type : rule.get("allowedVehicleTypes")) {
                check(VEHICLES.contains(type.asText()) && allowed.add(type.asText()), at + "allowedVehicleTypes 未知或重复车型");
            }
            check(!allowed.isEmpty(), at + "allowedVehicleTypes 不能为空");
            if (rule.has("markingType")) {
                check(Set.of("SOLID_WHITE", "DASHED_WHITE", "SOLID_YELLOW", "DASHED_YELLOW", "DOUBLE_SOLID_YELLOW",
                    "SOLID_DOUBLE_YELLOW", "NONE").contains(rule.get("markingType").asText()), at + "markingType 无效");
            }
            if (rule.has("isBusOnly")) {
                check(rule.get("isBusOnly").isBoolean() && rule.get("isBusOnly").booleanValue() == allowed.equals(Set.of("BUS")),
                    at + "isBusOnly 与 allowedVehicleTypes 不符");
            }
        }
        for (var link : group.path("laneConnectors")) {
            Lane from = lanes.get(link.get("fromLaneId").asText());
            Lane to = lanes.get(link.get("toLaneId").asText());
            boolean start = connects(from, to, from.start());
            boolean end = connects(from, to, from.end());
            check(!link.get("fromLaneId").equals(link.get("toLaneId")) && start != end
                    && (node == null || node.equals(start ? from.start() : from.end())),
                "连接器 " + link.get("id").asText() + " fromLaneId 和 toLaneId 须指向唯一路口的不同进口和出口车道");
        }
        for (var turn : group.path("turnRestrictions")) {
            check(Set.of("NONE", "NO_LEFT", "NO_RIGHT", "NO_STRAIGHT", "NO_UTURN").contains(turn.get("restriction").asText()),
                "节点 " + turn.get("nodeId").asText() + " 转向 restriction");
        }
    }

    private static boolean connects(Lane from, Lane to, String node) {
        return from.at(node, true) && to.at(node, false);
    }

    private void light(JsonNode light) {
        String node = light.get("nodeId").asText();
        String at = "节点 " + node + " 信号灯 " + light.get("id").asText();
        if (light.has("strategy")) {
            check(Set.of("FIXED", "ACTUATED", "FIXED_TIMING", "SENSOR_ACTUATED").contains(light.get("strategy").asText()),
                at + " strategy 无效");
        }
        for (var sensor : light.path("sensors")) {
            String field = at + " 传感器 " + sensor.get("id").asText();
            check(lanes.get(sensor.get("laneId").asText()).at(node, true), field + " laneId 不是进口");
            positive(sensor, "detectionZoneLength", field);
        }
        int index = 0;
        for (var step : light.path("steps")) {
            String field = at + " 步阶 " + (++index);
            double min = timing(step, "minGreenTime", 5, 120, 1, field);
            double max = timing(step, "maxGreenTime", 5, 180, 1, field);
            check(min <= max, field + " minGreenTime 不能超过 maxGreenTime");
            timing(step, "yellowTime", 1, 10, .5, field);
            timing(step, "allRedTime", 0, 5, .5, field);
            for (var lane : step.path("greenLanes")) {
                check(lanes.get(lane.asText()).at(node, true), field + " greenLanes " + lane.asText() + " 不是进口");
            }
            var bound = new HashSet<String>();
            for (var binding : step.path("sensorBindings")) {
                String id = binding.get("sensorId").asText();
                check(bound.add(id), field + " 重复绑定 sensorId " + id);
                positive(binding, "extensionSeconds", field + " 传感器 " + id);
            }
        }
    }

    private static double timing(JsonNode step, String key, int min, int max, double interval, String at) {
        var value = step.path(key);
        double seconds = value.doubleValue();
        check(value.isNumber() && seconds >= min && seconds <= max && seconds % interval == 0,
            at + " " + key + " 应为 " + min + "–" + max + " 秒，间隔 " + interval + " 秒");
        return seconds;
    }

    private static void positive(JsonNode item, String key, String at) {
        var value = item.path(key);
        check(value.isNumber() && Double.isFinite(value.doubleValue()) && value.doubleValue() > 0, at + " " + key + " 须为正数");
    }
}
