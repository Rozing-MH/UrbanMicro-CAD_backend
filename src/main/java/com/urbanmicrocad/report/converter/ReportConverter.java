package com.urbanmicrocad.report.converter;

import com.urbanmicrocad.report.dto.ReportDetailDTO;
import com.urbanmicrocad.report.dto.ReportSummary;
import com.urbanmicrocad.report.entity.EvaluationReport;
import com.urbanmicrocad.report.service.LosCalculator;
import org.springframework.stereotype.Component;

/**
 * 报表 Entity ↔ DTO 转换器。
 * 对齐设计文档 3.2 后端包图 — Converter 转换层。
 */
@Component
public class ReportConverter {

    public ReportSummary toSummary(EvaluationReport report) {
        Double avgDelay = LosCalculator.measuredDelay(report.getIntersectionLos());
        return new ReportSummary(
            report.getId(),
            report.getProjectId(),
            report.getGeneratedAt(),
            avgDelay == null ? null : LosCalculator.losGrade(avgDelay),
            avgDelay,
            configInt(report, "projectVersion"),
            configInt(report, "windowEnd"),
            report.getFlightLineData() == null ? 0 : report.getFlightLineData().path("samples").size()
        );
    }

    private Integer configInt(EvaluationReport report, String key) {
        var config = report.getHeatmapConfig();
        return config != null && config.path(key).isInt() ? config.get(key).intValue() : null;
    }

    public ReportDetailDTO toDetail(EvaluationReport report) {
        Double avgDelay = LosCalculator.measuredDelay(report.getIntersectionLos());
        return new ReportDetailDTO(
            report.getId(),
            report.getProjectId(),
            report.getGeneratedAt(),
            avgDelay == null ? null : LosCalculator.losGrade(avgDelay),
            avgDelay,
            report.getLaneMetrics(),
            report.getIntersectionLos(),
            report.getHeatmapConfig(),
            report.getFlightLineData()
        );
    }
}
