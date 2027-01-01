package com.urbanmicrocad.report.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.urbanmicrocad.common.exception.ApiException;
import com.urbanmicrocad.common.exception.ErrorCode;
import com.urbanmicrocad.common.response.PageResponse;
import com.urbanmicrocad.common.security.CurrentUser;
import com.urbanmicrocad.project.service.IProjectService;
import com.urbanmicrocad.report.converter.ReportConverter;
import com.urbanmicrocad.report.dto.ExportReportRequest;
import com.urbanmicrocad.report.dto.ReportDetailDTO;
import com.urbanmicrocad.report.dto.ReportSummary;
import com.urbanmicrocad.report.entity.EvaluationReport;
import com.urbanmicrocad.report.mapper.EvaluationReportMapper;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

@Service
public class ReportService implements IReportService {
    private static final int MAX_LIST_SIZE = 100;
    private static final int MAX_REPORT_JSON_CHARS = 2_000_000;

    private final EvaluationReportMapper reportMapper;
    private final IProjectService projectService;
    private final PdfReportService pdfReportService;
    private final ReportConverter reportConverter;

    public ReportService(EvaluationReportMapper reportMapper, IProjectService projectService,
                         PdfReportService pdfReportService, ReportConverter reportConverter) {
        this.reportMapper = reportMapper;
        this.projectService = projectService;
        this.pdfReportService = pdfReportService;
        this.reportConverter = reportConverter;
    }

    @Override
    @Transactional
    public ReportSummary generate(CurrentUser user, ExportReportRequest request) {
        validatePayloadSize(request);
        return reportConverter.toSummary(createAndSave(user, request, false));
    }

    @Override
    public PageResponse<ReportSummary> list(CurrentUser user, UUID projectId, int page, int size) {
        projectService.requireProject(user, projectId);
        int safePage = Math.max(page, 1);
        int safeSize = Math.clamp(size, 1, MAX_LIST_SIZE);
        Page<EvaluationReport> mpPage = reportMapper.selectPage(new Page<>(safePage, safeSize),
            new LambdaQueryWrapper<EvaluationReport>()
                .eq(EvaluationReport::getUserId, user.id())
                .eq(EvaluationReport::getProjectId, projectId)
                .eq(EvaluationReport::getIsDeleted, false)
                .orderByDesc(EvaluationReport::getGeneratedAt));
        return PageResponse.from(mpPage, reportConverter::toSummary);
    }

    @Override
    @Transactional
    public ResponseEntity<byte[]> export(CurrentUser user, ExportReportRequest request) {
        validatePayloadSize(request);
        boolean pdfExport = "PDF".equalsIgnoreCase(request.format());
        var report = createAndSave(user, request, pdfExport);
        ReportSummary summary = reportConverter.toSummary(report);
        var archive = archivedRequest(report);
        if (pdfExport) {
            byte[] pdf = pdfReportService.generatePdf(archive, summary);
            return pdfResponse(pdf, "urbanmicro-report-" + summary.id() + ".pdf");
        }
        byte[] csv = csvFor(summary, archive).getBytes(StandardCharsets.UTF_8);
        return csvResponse(csv, "urbanmicro-report-" + summary.id() + ".csv");
    }

    @Override
    public ResponseEntity<byte[]> download(CurrentUser user, UUID reportId) {
        EvaluationReport report = requireReport(user, reportId);
        ReportSummary summary = reportConverter.toSummary(report);
        byte[] csv = csvFor(summary, archivedRequest(report)).getBytes(StandardCharsets.UTF_8);
        return csvResponse(csv, "urbanmicro-report-" + report.getId() + ".csv");
    }

    @Override
    public ResponseEntity<byte[]> downloadPdf(CurrentUser user, UUID reportId) {
        EvaluationReport report = requireReport(user, reportId);
        ReportSummary summary = reportConverter.toSummary(report);
        ExportReportRequest request = archivedRequest(report);
        byte[] pdf = pdfReportService.generatePdf(request, summary);
        return pdfResponse(pdf, "urbanmicro-report-" + report.getId() + ".pdf");
    }

    @Override
    public ReportDetailDTO detail(CurrentUser user, UUID reportId) {
        EvaluationReport report = requireReport(user, reportId);
        return reportConverter.toDetail(report);
    }

    private ExportReportRequest archivedRequest(EvaluationReport report) {
        return new ExportReportRequest(report.getProjectId(), "PDF", report.getLaneMetrics(),
            report.getLaneMetrics(), report.getIntersectionLos(), report.getHeatmapConfig(),
            report.getFlightLineData(), null);
    }

    private EvaluationReport requireReport(CurrentUser user, UUID reportId) {
        EvaluationReport report = reportMapper.selectOne(new LambdaQueryWrapper<EvaluationReport>()
            .eq(EvaluationReport::getId, reportId)
            .eq(EvaluationReport::getUserId, user.id())
            .eq(EvaluationReport::getIsDeleted, false));
        if (report == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "报表不存在");
        }
        projectService.requireProject(user, report.getProjectId());
        return report;
    }

    private EvaluationReport createAndSave(CurrentUser user, ExportReportRequest request, boolean pdfExport) {
        var project = projectService.requireProjectForUpdate(user, request.projectId());
        var window = ReportWindow.validate(project, request);
        // PDF 渲染在同一事务内完成解码，其他入口也不能写入无法下载的截图。
        if (!pdfExport) PdfReportService.decodeImage(window.heatmapConfig().get("heatmapImage").textValue());
        OffsetDateTime now = OffsetDateTime.now();
        EvaluationReport report = new EvaluationReport();
        report.setId(UUID.randomUUID());
        report.setProjectId(request.projectId());
        report.setUserId(user.id());
        report.setLaneMetrics(window.laneMetrics());
        report.setIntersectionLos(window.intersectionLos());
        report.setHeatmapConfig(window.heatmapConfig());
        report.setFlightLineData(window.flightLineData());
        report.setGeneratedAt(now);
        report.setCreatedAt(now);
        report.setUpdatedAt(now);
        report.setIsDeleted(false);
        reportMapper.insert(report);
        return report;
    }

    private ResponseEntity<byte[]> csvResponse(byte[] csv, String filename) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "csv", StandardCharsets.UTF_8));
        headers.setContentDisposition(ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build());
        return ResponseEntity.ok().headers(headers).body(csv);
    }

    private ResponseEntity<byte[]> pdfResponse(byte[] pdf, String filename) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        headers.setContentDisposition(ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build());
        return ResponseEntity.ok().headers(headers).body(pdf);
    }

    private String csvFor(ReportSummary summary, ExportReportRequest request) {
        var data = request.laneMetrics();
        String metrics = data == null ? "" : escape(data.toString());
        return "reportId,projectId,createdAt,networkLOS,averageDelay,metrics\n"
            + escape(summary.id().toString()) + ","
            + escape(summary.projectId().toString()) + ","
            + escape(summary.createdAt().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)) + ","
            + escape(summary.networkLOS()) + ","
            + (summary.averageDelay() == null ? "" : summary.averageDelay()) + ","
            + metrics
            + "\n";
    }

    private String escape(String value) {
        if (value == null) return "";
        String safeValue = neutralizeFormula(value);
        return '"' + safeValue.replace("\"", "\"\"") + '"';
    }

    private String neutralizeFormula(String value) {
        if (value.isEmpty()) return value;
        char first = value.charAt(0);
        if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
            return "'" + value;
        }
        return value;
    }

    private void validatePayloadSize(ExportReportRequest request) {
        int totalChars = jsonChars(request.metrics())
            + jsonChars(request.laneMetrics())
            + jsonChars(request.intersectionLos())
            + jsonChars(request.heatmapConfig())
            + jsonChars(request.flightLineData())
            + jsonChars(request.snapshot());
        if (totalChars > MAX_REPORT_JSON_CHARS) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "报表数据过大");
        }
    }

    private int jsonChars(JsonNode node) {
        return node == null ? 0 : node.toString().length();
    }
}
