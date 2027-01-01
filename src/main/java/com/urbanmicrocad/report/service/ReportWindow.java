package com.urbanmicrocad.report.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmicrocad.common.exception.ApiException;
import com.urbanmicrocad.common.exception.ErrorCode;
import com.urbanmicrocad.project.entity.Project;
import com.urbanmicrocad.report.dto.ExportReportRequest;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 仅校验新写入。旧归档按保存时的 JSON 读取，不绑定当前工程的拓扑或预设。 */
final class ReportWindow {
    private static final int SECONDS = 5;
    private static final int HOURLY = 3600 / SECONDS;
    private final Map<String, JsonNode> lanes = new HashMap<>();
    private final Map<String, JsonNode> segments = new HashMap<>();
    private final Set<String> measured = new HashSet<>();
    private final Set<String> signals = new HashSet<>();
    private final Map<String, Road> roads = new HashMap<>();
    private final Map<String, Junction> junctions = new HashMap<>();
    private final Road network = new Road();
    private final int end;

    private ReportWindow(Project project, int end) {
        this.end = end;
        var topology = project.getTopologyData();
        var rules = project.getRuleData();
        check(topology != null && rules != null, "请先保存工程和仿真配置");
        for (var segment : topology.path("segments")) segments.put(segment.path("id").asText(), segment);
        for (var lane : topology.path("lanes")) lanes.put(lane.path("id").asText(), lane);
        for (var node : topology.path("nodes")) {
            if (node.path("connectedSegmentIds").size() >= 2) signals.add(node.path("id").asText());
        }
        var controlled = new HashSet<String>();
        if (rules.has("ruleSets")) {
            for (var set : rules.path("ruleSets")) {
                if (set.hasNonNull("trafficLight")) controlled.add(set.path("nodeId").asText());
            }
        } else {
            for (var light : rules.path("trafficLights")) controlled.add(light.path("nodeId").asText());
        }
        signals.retainAll(controlled);
    }

    static ExportReportRequest validate(Project project, ExportReportRequest request) {
        var config = request.heatmapConfig();
        check(config != null && config.path("projectVersion").isInt(), "缺少有效工程版本");
        if (!Integer.valueOf(config.get("projectVersion").intValue()).equals(project.getVersion())) {
            throw new ApiException(ErrorCode.CONFLICT, "工程版本已变化，请重新打开工程并运行仿真");
        }
        int end = integer(config, "windowEnd");
        check(end > 0 && end % SECONDS == 0 && config.path("heatmapImage").isTextual()
            && !config.get("heatmapImage").asText().isBlank(), "缺少完整评估窗口或热力图");
        var window = new ReportWindow(project, end);
        var lanes = rows(request.laneMetrics(), "车道");
        check(!lanes.isEmpty(), "缺少车道指标");
        for (var row : lanes) window.lane(row);
        check(lanes.size() == window.lanes.size(), "车道指标不完整");

        ObjectNode output = config.deepCopy();
        window.segments(output.path("segmentMetrics"));
        var intersections = rows(request.intersectionLos(), "路口");
        window.intersections(intersections);
        JsonNode result = request.flightLineData() == null ? null : request.flightLineData().deepCopy();
        window.simulation(result, project.getRuleData().path("simulation"), LosCalculator.measuredDelay(intersections));
        return new ExportReportRequest(request.projectId(), request.format(), null, lanes, intersections,
            output, result, null);
    }

    private static JsonNode rows(JsonNode data, String name) {
        check(data != null && data.isArray(), name + "指标应为数组");
        return data.deepCopy();
    }

    private void lane(JsonNode row) {
        check(integer(row, "windowEnd") == end, "车道指标时段不一致");
        String id = text(row, "laneId");
        var lane = lanes.get(id);
        check(lane != null && measured.add(id), "车道指标引用无效或重复");
        String segmentId = lane.path("segmentId").asText();
        var segment = segments.get(segmentId);
        check(segment != null && row.path("approaches").isArray(), "车道路段或进口数据无效");
        var road = roads.computeIfAbsent(segmentId, key -> new Road());
        var totals = new Totals();
        var seen = new HashSet<String>();
        for (var arm : row.get("approaches")) {
            String node = text(arm, "nodeId");
            boolean reverse = node.equals(segment.path("startNodeId").asText());
            check(signals.contains(node) && seen.add(node) && allows(lane, reverse)
                && (reverse || node.equals(segment.path("endNodeId").asText())), "信控进口引用方向、路口或车道不符");
            int count = integer(arm, "count");
            double loss = positiveOrZero(arm, "delaySeconds");
            int queue = integer(arm, "queueLength");
            check(count > 0 || loss == 0, "空样本不能有信控延误");
            totals.add(count, loss, queue);
            road.delay.add(count, loss, queue);
            var junction = junctions.computeIfAbsent(node, key -> new Junction());
            junction.delay.add(count, loss, queue);
            if (count > 0) junction.arms.computeIfAbsent(segmentId, key -> new Totals()).add(count, loss, queue);
        }
        int exits = integer(row, "throughput");
        int queue = integer(row, "currentQueueLen");
        int peak = integer(row, "maxQueueLen");
        check(exits % HOURLY == 0 && totals.count <= exits / HOURLY && totals.queue <= queue
            && queue <= peak && queue <= integer(row, "vehicleCount"), "车道通行车次或队列不符");
        boolean allControlled = (!allows(lane, false) || signals.contains(segment.path("endNodeId").asText()))
            && (!allows(lane, true) || signals.contains(segment.path("startNodeId").asText()));
        check(!allControlled || (totals.count == exits / HOURLY && totals.queue == queue), "信控进口采样不完整");
        double seconds = positiveOrZero(row, "vehicleSeconds");
        double speed = seconds == 0 ? 0 : positiveOrZero(row, "avgSpeed");
        check(seconds > 0 || row.path("avgSpeed").isNull(), "空车道应无均速");
        double density = seconds / SECONDS * 1000 / number(segment, "length");
        match(row, "density", density);
        double ratio = positiveOrZero(row, "pcuPerHour") / 1800;
        match(row, "congestionRatio", ratio);
        match(row, "avgDelay", totals.mean());
        road.collect(seconds, speed, density, exits, ratio, peak);
        network.collect(seconds, speed, density, exits, ratio, peak);
        network.delay.count += totals.count;
    }

    private void segments(JsonNode rows) {
        check(rows.isArray(), "缺少路段指标");
        for (var row : rows) {
            var road = roads.remove(text(row, "segmentId"));
            check(road != null, "路段指标引用无效或重复");
            match(row, "avgSpeed", road.speed());
            match(row, "density", road.density);
            match(row, "volume", (double) road.volume);
            match(row, "volumeCapacity", road.ratios / road.lanes);
            match(row, "peakLaneRatio", road.maxRatio);
            Double delay = road.delay.mean();
            match(row, "delay", delay);
            ((ObjectNode) row).put("los", delay == null ? null : LosCalculator.losGrade(delay));
        }
        check(roads.isEmpty(), "路段指标不完整");
    }

    private void intersections(JsonNode rows) {
        junctions.values().removeIf(j -> j.delay.count == 0);
        for (var row : rows) {
            var junction = junctions.remove(text(row, "nodeId"));
            check(junction != null, "路口引用无效、重复或无信控样本");
            var totals = junction.delay;
            check(integer(row, "sampleCount") == totals.count && integer(row, "queueLength") == totals.queue
                && integer(row, "throughput") == totals.count * HOURLY, "路口车次、队列或流量不符");
            match(row, "averageDelay", totals.mean());
            var result = (ObjectNode) row;
            result.put("grade", LosCalculator.losGrade(totals.mean()));
            result.remove(List.of("los", "controlDelay", "delay"));
            check(row.path("approachDelays").isArray(), "缺少进口延误");
            for (var arm : row.get("approachDelays")) {
                var from = junction.arms.remove(text(arm, "fromSegmentId"));
                check(from != null, "路口进口路段引用无效或重复");
                match(arm, "delay", from.mean());
            }
            check(junction.arms.isEmpty(), "路口进口不完整");
        }
        check(junctions.isEmpty(), "路口指标不完整");
    }

    private void simulation(JsonNode result, JsonNode saved, Double weightedDelay) {
        check(result != null && integer(result, "version") == 1 && result.path("samples").isArray(),
            "缺少完整仿真结果或轨迹版本无效");
        var stats = result.path("stats");
        check(integer(stats, "windowEnd") == end, "仿真结果时段不一致");
        check(integer(stats, "delaySamples") == network.delay.count
            && integer(stats, "maxQueueLength") == network.peak, "仿真信控车次或峰值队列不符");
        match(stats, "averageDelay", weightedDelay);
        match(stats, "averageSpeed", network.speed());
        var options = result.path("options");
        check(saved.isObject() && saved.path("runtime").isObject() && saved.equals(ReportWindow::compareValue, options),
            "仿真参数与工程版本不一致，请先保存工程再运行");
        check(network.seconds == 0 || !result.get("samples").isEmpty(), "有车时段缺少轨迹采样");
        int arrivals = 0;
        for (var point : result.get("samples")) {
            double time = number(point, "time");
            var lane = lanes.get(text(point, "laneId"));
            check(time > end - SECONDS && time <= end && lane != null && point.path("reverse").isBoolean()
                && allows(lane, point.get("reverse").booleanValue())
                && text(point, "segmentId").equals(lane.path("segmentId").asText()),
                "轨迹采样无效，请核对时段、车道、路段和方向");
            text(point, "id");
            check(options.path("runtime").path("specs").has(text(point, "type"))
                && point.path("arrived").isBoolean(), "轨迹采样无效，车型或状态不符");
            number(point, "x");
            number(point, "y");
            number(point, "z");
            positiveOrZero(point, "speed");
            if (point.get("arrived").booleanValue()) arrivals++;
        }
        check(integer(stats, "throughput") == arrivals * HOURLY, "轨迹到达数与流量不符");
    }

    // JSONB 的 1 与 1.0 可以表示同一参数，字符串和布尔值不做转换。
    private static int compareValue(JsonNode a, JsonNode b) {
        if (a.isNumber() && b.isNumber()) return a.decimalValue().compareTo(b.decimalValue());
        return a.equals(b) ? 0 : 1;
    }

    private static boolean allows(JsonNode lane, boolean reverse) {
        String direction = lane.path("direction").asText();
        return "BOTH".equals(direction) || (reverse ? "BACKWARD" : "FORWARD").equals(direction);
    }

    private static class Totals {
        long count, queue;
        double loss;

        void add(long n, double seconds, long waiting) {
            count += n;
            loss += seconds;
            queue += waiting;
        }

        Double mean() { return count == 0 ? null : loss / count; }
    }

    private static class Junction {
        final Totals delay = new Totals();
        final Map<String, Totals> arms = new HashMap<>();
    }

    private static class Road {
        final Totals delay = new Totals();
        long volume;
        int lanes, peak;
        double seconds, distance, density, ratios, maxRatio;

        void collect(double time, double speed, double density, int volume, double ratio, int peak) {
            lanes++;
            seconds += time;
            distance += speed * time;
            this.density += density;
            this.volume += volume;
            ratios += ratio;
            maxRatio = Math.max(maxRatio, ratio);
            this.peak = Math.max(this.peak, peak);
        }

        Double speed() { return seconds == 0 ? null : distance / seconds; }
    }

    private static String text(JsonNode row, String field) {
        var value = row.path(field);
        check(value.isTextual() && !value.textValue().isBlank(), field + " 引用无效");
        return value.textValue();
    }

    private static int integer(JsonNode row, String field) {
        var value = row.path(field);
        check(value.isInt() && value.intValue() >= 0, field + " 应为非负整数");
        return value.intValue();
    }

    private static double number(JsonNode row, String field) {
        var value = row.path(field);
        check(value.isNumber() && Double.isFinite(value.doubleValue()), field + " 应为有限数值");
        return value.doubleValue();
    }

    private static double positiveOrZero(JsonNode row, String field) {
        double value = number(row, field);
        check(value >= 0, field + " 不得为负");
        return value;
    }

    // 允许跨语言浮点累加误差。落库使用复算值，避免临界值两侧出现不同等级。
    private static void match(JsonNode row, String field, Double expected) {
        if (expected == null) {
            check(row.path(field).isNull(), field + " 应为无样本");
        } else {
            double actual = positiveOrZero(row, field);
            check(Double.isFinite(expected) && Math.abs(actual - expected) <= 1e-9 * Math.max(1, expected),
                field + " 与车道采样不一致");
            ((ObjectNode) row).put(field, expected);
        }
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new ApiException(ErrorCode.BAD_REQUEST, message);
    }
}
