package com.urbanmicrocad.common.validation;

import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmicrocad.common.exception.ApiException;
import com.urbanmicrocad.common.exception.ErrorCode;

import java.util.HashSet;
import java.util.Set;

/** 个人模板和新工程内嵌断面共享约束，不回查或替换历史断面。 */
public final class CrossSectionValidator {
    private CrossSectionValidator() {}

    public static void validate(JsonNode profile, String path) {
        require(profile != null && profile.isObject(), path);
        var lanes = profile.path("lanes");
        require(lanes.isArray() && !lanes.isEmpty(), path + ".lanes 不能为空");
        require(identifier(profile.path("id")), path + ".id");
        var median = profile.path("median");
        String type = median.path("type").asText();
        require(Set.of("NONE", "PAINTED", "CONCRETE", "GRASS", "BARRIER").contains(type), path + ".median.type");
        double medianWidth = width(median.path("width"), path + ".median.width");
        var sidewalk = profile.path("sidewalk");
        double total = ("NONE".equals(type) ? 0 : medianWidth)
            + width(sidewalk.path("leftWidth"), path + ".sidewalk.leftWidth")
            + width(sidewalk.path("rightWidth"), path + ".sidewalk.rightWidth");
        var ids = new HashSet<String>();
        int index = 0;
        for (var lane : lanes) {
            String at = path + ".lanes[" + index++ + "]";
            require(identifier(lane.path("id")) && ids.add(lane.get("id").textValue()), at + ".id 为空或重复");
            require(Set.of("CAR", "BUS", "BIKE", "TRAM").contains(lane.path("type").asText()), at + ".type");
            require(Set.of("FORWARD", "BACKWARD", "BOTH").contains(lane.path("direction").asText()), at + ".direction");
            double laneWidth = width(lane.path("width"), at + ".width");
            require(laneWidth > 0, at + ".width 须为正数");
            total += laneWidth;
        }
        double declared = width(profile.path("totalWidth"), path + ".totalWidth");
        require(declared > 0 && Math.abs(total - declared) < 1e-5, path + ".totalWidth 与各部分宽度之和不符");

        if (profile.has("ramp")) require(profile.get("ramp").isBoolean(), path + ".ramp");
        if (profile.has("furniture")) {
            require(Set.of("VIADUCT", "NONE").contains(profile.get("furniture").asText()), path + ".furniture");
        }
        if (profile.has("junctionGuides")) {
            var guides = profile.get("junctionGuides");
            require(guides.path("atStart").isBoolean(), path + ".junctionGuides.atStart");
            String incoming = guides.get("atStart").booleanValue() ? "BACKWARD" : "FORWARD";
            int count = 0;
            boolean previousIncoming = false;
            for (var lane : lanes) {
                boolean current = incoming.equals(lane.get("direction").asText());
                if (current && previousIncoming) count++;
                previousIncoming = current;
            }
            var dividers = guides.path("dividers");
            require(dividers.isArray(), path + ".junctionGuides.dividers");
            int previous = -1;
            for (var divider : dividers) {
                require(divider.isIntegralNumber() && divider.canConvertToInt()
                    && divider.intValue() > previous && divider.intValue() < count,
                    path + ".junctionGuides.dividers");
                previous = divider.intValue();
            }
        }

        if (profile.has("approach")) {
            var approach = profile.path("approach");
            require(approach.path("atStart").isBoolean(), path + ".approach.atStart");
            var turns = approach.path("turns");
            require(turns.isArray() && !turns.isEmpty(), path + ".approach.turns");
            for (var row : turns) {
                require(row.isArray() && !row.isEmpty(), path + ".approach.turns 方向不能为空");
                for (var turn : row) {
                    require(Set.of("LEFT", "RIGHT", "STRAIGHT", "U_TURN").contains(turn.asText()), path + ".approach.turns");
                }
            }
        }
    }

    private static boolean identifier(JsonNode id) {
        return id.isTextual() && !id.textValue().isBlank();
    }

    private static double width(JsonNode value, String path) {
        require(value.isNumber() && Double.isFinite(value.doubleValue()) && value.doubleValue() >= 0, path);
        return value.doubleValue();
    }

    private static void require(boolean valid, String field) {
        if (!valid) throw new ApiException(ErrorCode.BAD_REQUEST, "断面无效：" + field);
    }
}
