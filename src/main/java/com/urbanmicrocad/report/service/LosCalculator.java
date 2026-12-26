package com.urbanmicrocad.report.service;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 基于 HCM 第6版阈值的服务水平（LOS）计算工具。
 * 所有方法为静态纯函数，无状态依赖。
 *
 * <p>HCM 信号交叉口控制延误阈值（秒/车）：
 * <ul>
 *   <li>A: ≤10</li>
 *   <li>B: ≤20</li>
 *   <li>C: ≤35</li>
 *   <li>D: ≤55</li>
 *   <li>E: ≤80</li>
 *   <li>F: &gt;80</li>
 * </ul>
 */
public final class LosCalculator {

    private LosCalculator() {
        // 工具类，禁止实例化
    }

    /** E01 按通过车次加权。旧报表只提供路口均值，沿用等权。 */
    public static Double measuredDelay(JsonNode intersections) {
        double sum = 0;
        long count = 0;
        if (intersections != null) {
            for (JsonNode item : intersections) {
                double delay = extractDelay(item);
                int weight = item.path("sampleCount").asInt(1);
                if (delay >= 0 && Double.isFinite(delay) && weight > 0) {
                    sum += delay * weight;
                    count += weight;
                }
            }
        }
        return count == 0 ? null : sum / count;
    }

    public static double averageDelay(JsonNode intersections) {
        Double value = measuredDelay(intersections);
        return value == null ? 0 : value;
    }

    /**
     * 按 HCM 第6版阈值将平均控制延误映射为 LOS 等级。
     */
    public static String losGrade(double averageDelay) {
        if (averageDelay <= 10) return "A";
        if (averageDelay <= 20) return "B";
        if (averageDelay <= 35) return "C";
        if (averageDelay <= 55) return "D";
        if (averageDelay <= 80) return "E";
        return "F";
    }

    static double extractDelay(JsonNode entry) {
        if (entry == null || !entry.isObject()) return -1;
        JsonNode delay = entry.has("averageDelay") ? entry.get("averageDelay")
            : entry.has("controlDelay") ? entry.get("controlDelay")
            : entry.has("delay") ? entry.get("delay") : null;
        if (delay != null && delay.isNumber()) {
            return delay.asDouble();
        }
        return -1;
    }
}
