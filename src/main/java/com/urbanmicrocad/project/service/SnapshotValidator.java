package com.urbanmicrocad.project.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmicrocad.common.exception.ApiException;
import com.urbanmicrocad.common.exception.ErrorCode;
import com.urbanmicrocad.project.dto.SaveSnapshotRequest;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 校验可重建的场景和引用。每次请求独立建索引，不依赖数组顺序。 */
final class SnapshotValidator {
    private static final int MAX_CHARS = 2_000_000;
    static final Set<String> VEHICLES = Set.of("CAR", "BUS", "BIKE", "TRAM", "TRUCK");
    private static final List<String> FLAT_RULES = List.of("laneRestrictions", "laneConnectors",
        "turnRestrictions", "trafficLights", "crosswalks");

    private final Map<String, JsonNode> nodes;
    private final Map<String, JsonNode> segments;
    private final Map<String, SnapshotWriteRules.Lane> laneIndex = new HashMap<>();
    private final Set<List<String>> keys = new HashSet<>();

    static void validate(SaveSnapshotRequest request) {
        JsonNode topology = request.topologyData();
        JsonNode rules = request.ruleData();
        check(topology != null && topology.isObject(), "topologyData 必须是对象");
        check(rules != null && rules.isObject(), "ruleData 必须是对象");
        if (topology.toString().length() + rules.toString().length() > MAX_CHARS) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "工程快照数据过大，拓扑与规则合计不能超过 2000000 字符");
        }
        var validator = checkStructure(topology, rules);
        new SnapshotWriteRules(validator.laneIndex).validate(topology, rules);
    }

    // 历史和新工程均须能重建。业务约束和写入容量上限只在 validate 中应用。
    private static SnapshotValidator checkStructure(JsonNode topology, JsonNode rules) {
        SnapshotValidator validator = new SnapshotValidator(topology);
        validator.checkRules(rules);
        return validator;
    }

    static SaveSnapshotRequest readHistory(JsonNode topology, JsonNode rules, String description) {
        // 旧版空工程和早期冒烟样例使用空对象。只在读取时转换，不改写历史。
        if (topology.isObject() && topology.isEmpty()) {
            ObjectNode empty = JsonNodeFactory.instance.objectNode();
            empty.putArray("nodes");
            empty.putArray("segments");
            topology = empty;
        } else if (topology.path("laneArrows").isObject() && topology.path("laneArrows").isEmpty()) {
            ObjectNode normalized = topology.deepCopy();
            normalized.putArray("laneArrows");
            topology = normalized;
        }
        if (rules.isObject() && rules.isEmpty()) {
            ObjectNode empty = JsonNodeFactory.instance.objectNode();
            empty.putArray("ruleSets");
            rules = empty;
        }
        checkStructure(topology, rules);
        return new SaveSnapshotRequest(topology, rules, null, description, null);
    }

    private SnapshotValidator(JsonNode topology) {
        if (topology.has("sceneSettings")) checkSceneSettings(topology.get("sceneSettings"));
        if (topology.has("environment")) checkEnvironment(topology.path("environment"));
        nodes = index(array(topology, "nodes"), "节点");
        segments = index(array(topology, "segments"), "路段");
        var laneData = index(optionalArray(topology, "lanes"), "车道");
        Map<String, Set<String>> connections = new HashMap<>();
        nodes.forEach((id, node) -> {
            point(node.path("position"), "节点坐标");
            number(node.path("elevation"), "节点高程");
            for (JsonNode p : array(node, "polygonVertices")) point(p, "节点边界");
            check(!node.has("hideStraightGuides") || node.get("hideStraightGuides").isBoolean(), "直行辅助线开关");
            for (JsonNode line : optionalArray(node, "junctionLines")) {
                check(Set.of("SOLID_WHITE", "DASHED_WHITE").contains(text(line, "type")), "路口标线线型");
                point(line.path("start"), "路口标线起点");
                point(line.path("end"), "路口标线终点");
                if (line.has("control")) point(line.get("control"), "路口标线控制点");
                if (line.has("control2")) {
                    check(line.has("control"), "路口标线缺少第一控制点");
                    point(line.get("control2"), "路口标线第二控制点");
                }
            }
            Set<String> ids = new HashSet<>();
            for (JsonNode ref : array(node, "connectedSegmentIds")) {
                JsonNode segment = segments.get(ref.asText());
                check(ref.isTextual() && ids.add(ref.asText()) && segment != null && touches(segment, id), "节点连接表");
            }
            connections.put(id, ids);
        });

        Map<String, Set<Integer>> slots = new HashMap<>();
        laneData.forEach((id, lane) -> {
            String segment = text(lane, "segmentId");
            JsonNode i = lane.path("index");
            check(segments.containsKey(segment) && i.isIntegralNumber() && i.canConvertToInt() && i.intValue() >= 0
                && slots.computeIfAbsent(segment, k -> new HashSet<>()).add(i.intValue()), "车道所属路段或序号");
            JsonNode def = segments.get(segment).path("profile").path("lanes").path(i.intValue());
            check(def.isObject() && def.path("width").asDouble() == number(lane.path("width"), "车道宽度")
                && text(def, "type").equals(text(lane, "type"))
                && text(def, "direction").equals(text(lane, "direction")), "车道与断面不符");
            laneIndex.put(id, new SnapshotWriteRules.Lane(segments.get(segment), text(def, "direction")));
        });
        segments.forEach((id, segment) -> {
            String start = text(segment, "startNodeId");
            String end = text(segment, "endNodeId");
            check(!start.equals(end) && connections.getOrDefault(start, Set.of()).contains(id)
                && connections.getOrDefault(end, Set.of()).contains(id), "路段端点或节点连接表");
            checkSegment(segment, slots.get(id));
        });
        var edges = index(optionalArray(topology, "halfEdges"), "半边");
        edges.forEach((id, edge) -> {
            JsonNode twin = edges.get(text(edge, "twinId"));
            String segment = text(edge, "segmentId");
            String origin = text(edge, "originNodeId");
            JsonNode next = edge.path("nextId");
            check(twin != null && id.equals(text(twin, "twinId")) && segment.equals(text(twin, "segmentId"))
                && segments.containsKey(segment) && touches(segments.get(segment), origin)
                && !origin.equals(text(twin, "originNodeId"))
                && (next.isMissingNode() || next.isTextual() && (next.asText().isEmpty() || edges.containsKey(next.asText()))),
                "半边引用");
        });
        for (JsonNode arrow : optionalArray(topology, "laneArrows")) arrow(arrow, "拓扑箭头");
    }

    private void checkSegment(JsonNode s, Set<Integer> slots) {
        // 旧直路未持久化中心线，客户端根据端点重建。
        JsonNode line = optionalArray(s, "centerLine");
        check((!s.has("centerLine") && !s.path("isCurved").asBoolean() || line.size() >= 2)
            && number(s.path("length"), "路段长度") > 0, "路段几何");
        for (JsonNode p : line) point(p, "路段坐标");
        if (s.hasNonNull("controlPoint")) point(s.get("controlPoint"), "控制点");
        number(s.path("elevation").path("startZ"), "起点高程");
        number(s.path("elevation").path("endZ"), "终点高程");
        JsonNode profile = s.path("profile");
        JsonNode defs = array(profile, "lanes");
        check(!defs.isEmpty() && number(profile.path("totalWidth"), "断面宽度") > 0
            && number(profile.path("median").path("width"), "隔离带") >= 0
            && number(profile.path("sidewalk").path("leftWidth"), "左人行道") >= 0
            && number(profile.path("sidewalk").path("rightWidth"), "右人行道") >= 0, "道路断面");
        for (int i = 0; i < defs.size(); i++) {
            JsonNode def = defs.get(i);
            check(number(def.path("width"), "车道宽度") > 0
                && Set.of("CAR", "BUS", "BIKE", "TRAM").contains(text(def, "type"))
                && Set.of("FORWARD", "BACKWARD", "BOTH").contains(text(def, "direction")), "断面车道");
            // 前端会按断面补建整段缺失的车道，不能接受部分缺失或覆盖别段车道。
            if (slots == null) {
                String laneId = text(s, "id") + ":lane:" + i;
                check(!laneIndex.containsKey(laneId), "重建车道标识冲突");
                laneIndex.put(laneId, new SnapshotWriteRules.Lane(s, text(def, "direction")));
            } else {
                check(slots.contains(i), "车道与断面不符");
            }
        }
    }

    private void checkRules(JsonNode rules) {
        if (rules.has("ruleSets")) {
            for (JsonNode set : array(rules, "ruleSets")) {
                String node = text(set, "nodeId");
                check(nodes.containsKey(node), "规则节点");
                unique("规则节点", node);
                checkGroup(set, node);
                if (set.hasNonNull("trafficLight")) light(set.get("trafficLight"), node);
            }
        } else {
            check(FLAT_RULES.stream().anyMatch(rules::has), "缺少 ruleSets 或旧版规则");
            checkGroup(rules, null);
            for (JsonNode light : optionalArray(rules, "trafficLights")) light(light, null);
        }
        if (rules.has("simulation")) {
            JsonNode options = rules.path("simulation");
            for (String key : List.of("desiredSpeed", "safeTimeHeadway", "minGap", "maxAcceleration",
                    "comfortableDeceleration", "delta")) {
                check(number(options.path("idm").path(key), "IDM " + key) > 0, "IDM " + key);
            }
            for (String key : List.of("bSafe", "politenessFactor", "threshold")) {
                check(number(options.path("mobil").path(key), "MOBIL " + key) >= 0, "MOBIL " + key);
            }
            number(options.path("mobil").path("biasRight"), "MOBIL biasRight");
            check(number(options.path("duration"), "仿真时长") > 0, "仿真时长");
            check(number(options.path("flow"), "默认入口流量") >= 0, "默认入口流量");
            check(options.path("seed").isIntegralNumber()
                && Math.abs(options.path("seed").asDouble()) <= 9007199254740991L, "仿真随机种子");
        }
        if (!rules.has("odConfig")) return;
        JsonNode od = rules.get("odConfig");
        for (JsonNode pair : array(od, "pairs")) {
            // 允许 OD 面板尚未选择端点的空字符串。
            for (String key : List.of("fromNodeId", "toNodeId")) {
                JsonNode endpoint = pair.path(key);
                check(endpoint.isTextual() && (endpoint.asText().isEmpty() || nodes.containsKey(endpoint.asText())), "OD 端点");
            }
            check(number(pair.path("volumePerHour"), "OD 流量") >= 0, "OD 流量");
        }
        if (od.has("vehicleMix")) {
            boolean positive = false;
            for (JsonNode entry : array(od.get("vehicleMix"), "ratios")) {
                double ratio = number(entry.path("ratio"), "车型配比");
                check(VEHICLES.contains(text(entry, "type")) && ratio >= 0, "车型配比");
                positive |= ratio > 0;
            }
            check(positive, "车型配比");
        }
    }

    private void checkGroup(JsonNode group, String node) {
        boolean flat = node == null;
        for (JsonNode r : flat ? optionalArray(group, "laneRestrictions") : array(group, "laneRestrictions")) {
            String lane = text(r, "laneId");
            unique("车道限制", lane);
            JsonNode value = flat ? r : r.path("restriction");
            check(laneIndex.containsKey(lane) && (!value.has("laneId") || lane.equals(text(value, "laneId"))), "车道限制引用 " + lane);
            number(value.path("speedLimit"), "限速");
            array(value, "allowedVehicleTypes");
            double previousEnd = 0;
            for (JsonNode range : optionalArray(value, "markingRanges")) {
                double start = number(range.path("start"), "标线起点");
                double end = number(range.path("end"), "标线终点");
                check(previousEnd <= start && start < end && end <= 1, "标线区间越界、逆序或重叠");
                check(Set.of("SOLID_WHITE", "DASHED_WHITE", "NONE").contains(text(range, "type")), "分段标线类型");
                previousEnd = end;
            }
        }
        for (JsonNode c : flat ? optionalArray(group, "laneConnectors") : array(group, "laneConnectors")) {
            unique("车道连接器", text(c, "id"));
            check(laneIndex.containsKey(text(c, "fromLaneId")) && laneIndex.containsKey(text(c, "toLaneId")), "车道连接器引用 " + text(c, "id"));
            point(c.path("fromAnchor"), "连接器起点");
            point(c.path("toAnchor"), "连接器终点");
        }
        for (JsonNode t : flat ? optionalArray(group, "turnRestrictions") : array(group, "turnRestrictions")) {
            String id = nodeRef(t, node);
            String from = text(t, "fromSegmentId");
            String to = text(t, "toSegmentId");
            unique("转向限制", id, from, to, text(t, "restriction"));
            check(segments.containsKey(from) && segments.containsKey(to)
                && touches(segments.get(from), id) && touches(segments.get(to), id), "转向限制引用");
        }
        for (JsonNode c : optionalArray(group, "crosswalks")) {
            unique("人行横道", text(c, "id"));
            nodeRef(c, node);
        }
        if (!flat) for (JsonNode a : array(group, "laneArrows")) {
            nodeRef(a, node);
            arrow(a, "规则箭头");
        }
    }

    private void arrow(JsonNode a, String kind) {
        String lane = text(a, "laneId");
        String node = text(a, "nodeId");
        unique(kind, node, lane);
        check(laneIndex.containsKey(lane) && nodes.containsKey(node), "车道箭头引用 " + lane);
        for (JsonNode d : array(a, "allowedDirections")) {
            check(Set.of("LEFT", "RIGHT", "STRAIGHT", "U_TURN").contains(d.asText()), "车道箭头方向");
        }
    }

    private void light(JsonNode light, String node) {
        unique("信号灯", text(light, "id"));
        unique("信控节点", nodeRef(light, node));
        var sensors = index(array(light, "sensors"), "传感器");
        for (JsonNode sensor : sensors.values()) check(laneIndex.containsKey(text(sensor, "laneId")), "传感器车道 " + text(sensor, "laneId"));
        for (JsonNode step : array(light, "steps")) {
            if (step.has("movement")) {
                check(Set.of("ALL", "LEFT", "THROUGH").contains(text(step, "movement")), "信号放行方向");
            }
            for (JsonNode lane : array(step, "greenLanes")) {
                check(lane.isTextual() && laneIndex.containsKey(lane.asText()), "信号相位车道 " + lane.asText());
            }
            for (JsonNode binding : array(step, "sensorBindings")) {
                check(sensors.containsKey(text(binding, "sensorId")), "信号相位传感器 " + text(binding, "sensorId"));
            }
        }
    }

    private String nodeRef(JsonNode item, String expected) {
        String id = text(item, "nodeId");
        check(nodes.containsKey(id) && (expected == null || expected.equals(id)), "规则节点引用");
        return id;
    }

    // U74 每格 2 m。限制包围盒，避免用很少的行段触发超大地面纹理分配。
    private static void checkEnvironment(JsonNode layer) {
        check(layer.path("autoBuildings").isBoolean() && layer.path("autoRiver").isBoolean(), "环境背景开关");
        var areas = array(layer, "areas");
        var spans = array(layer, "spans");
        check(areas.size() <= 64 && spans.size() <= 30000, "环境图层容量");
        Set<Integer> ids = new HashSet<>();
        for (var area : areas) {
            var id = area.path("id");
            check(id.isIntegralNumber() && id.canConvertToInt() && id.intValue() >= 1 && id.intValue() <= 64
                && ids.add(id.intValue()), "环境区域标识");
            check(Set.of("BLOCK", "RIVER").contains(text(area, "kind")) && text(area, "name").length() <= 24,
                "环境区域类型或名称");
        }
        Set<Integer> used = new HashSet<>();
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE, lastY = Integer.MIN_VALUE, lastEnd = 0;
        for (var span : spans) {
            check(span.isArray() && span.size() == 4, "环境行段格式");
            for (var n : span) {
                check(n.isIntegralNumber() && n.canConvertToInt() && Math.abs(n.longValue()) <= 500000, "环境行段坐标");
            }
            int y = span.get(0).intValue(), x = span.get(1).intValue(), end = span.get(2).intValue();
            int id = span.get(3).intValue();
            check(x < end && (y > lastY || (y == lastY && x >= lastEnd)), "环境行段顺序或重叠");
            if (id != 0) used.add(id);
            min = Math.min(min, x);
            max = Math.max(max, end);
            lastY = y;
            lastEnd = end;
            check(max - min <= 2048 && y - spans.get(0).get(0).intValue() < 2048, "环境范围超过 4096 米");
        }
        check(used.equals(ids), "环境区域引用");
    }

    private static boolean touches(JsonNode segment, String id) {
        return id.equals(segment.path("startNodeId").asText()) || id.equals(segment.path("endNodeId").asText());
    }

    private void unique(String... key) {
        check(keys.add(List.of(key)), key[0] + "重复");
    }

    private static Map<String, JsonNode> index(JsonNode items, String label) {
        Map<String, JsonNode> result = new HashMap<>();
        for (JsonNode item : items) check(result.put(text(item, "id"), item) == null, label + "标识重复");
        return result;
    }

    private static JsonNode optionalArray(JsonNode parent, String name) {
        return parent.has(name) ? array(parent, name) : JsonNodeFactory.instance.arrayNode();
    }

    private static JsonNode array(JsonNode parent, String name) {
        check(parent.path(name).isArray(), name + " 必须是数组");
        return parent.get(name);
    }

    private static String text(JsonNode parent, String name) {
        JsonNode value = parent.path(name);
        check(value.isTextual() && !value.textValue().isBlank(), name + " 不能为空");
        return value.textValue();
    }

    private static void checkSceneSettings(JsonNode settings) {
        check(settings.isObject(), "sceneSettings");
        if (settings.has("framing")) {
            var view = settings.path("framing");
            double phi = number(view.path("phi"), "framing.phi");
            double padding = number(view.path("padding"), "framing.padding");
            check(phi > 0 && phi < Math.PI / 2 && padding >= 1 && padding <= 4, "framing");
        }
        if (!settings.has("river")) return;
        var river = settings.path("river");
        check(text(river, "name").length() <= 64, "river.name");
        for (String key : List.of("origin", "axis", "previewRange")) {
            var pair = array(river, key);
            check(pair.size() == 2, "river." + key);
            for (var coord : pair) riverCoordinate(coord);
        }
        var axis = river.path("axis");
        check(Math.hypot(axis.get(0).asDouble(), axis.get(1).asDouble()) >= 1e-6, "river.axis");
        var range = river.path("previewRange");
        check(range.get(0).asDouble() < range.get(1).asDouble(), "river.previewRange");
        var sections = array(river, "sections");
        check(sections.size() >= 2 && sections.size() <= 64, "river.sections");
        double last = Double.NEGATIVE_INFINITY;
        for (var row : sections) {
            check(row.isArray() && row.size() == 3, "river.sections");
            double station = riverCoordinate(row.get(0));
            check(station - last >= .01 && riverCoordinate(row.get(1)) < riverCoordinate(row.get(2)), "river.sections");
            last = station;
        }
    }

    private static double riverCoordinate(JsonNode coord) {
        double value = number(coord, "河道坐标");
        check(Math.abs(value) <= 100000, "河道坐标");
        return value;
    }

    private static double number(JsonNode value, String label) {
        check(value.isNumber() && Double.isFinite(value.doubleValue()), label);
        return value.doubleValue();
    }

    private static void point(JsonNode value, String label) {
        number(value.path("x"), label);
        number(value.path("y"), label);
    }

    static void check(boolean valid, String reason) {
        if (!valid) throw new ApiException(ErrorCode.BAD_REQUEST, "快照无效：" + reason);
    }
}
