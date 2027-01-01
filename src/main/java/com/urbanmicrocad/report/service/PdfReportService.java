package com.urbanmicrocad.report.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Image;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.urbanmicrocad.common.exception.ApiException;
import com.urbanmicrocad.common.exception.ErrorCode;
import java.awt.Color;
import java.util.Locale;
import com.lowagie.text.pdf.PdfWriter;
import com.urbanmicrocad.report.dto.ExportReportRequest;
import com.urbanmicrocad.report.dto.ReportSummary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;

/**
 * PDF 报表生成服务。
 * <p>
 * 对齐设计文档 FR6.5：导出 PDF 格式图文评估简报，含热力图截图、LOS 评级表、车道指标表。
 */
@Service
public class PdfReportService {

    private static final Logger log = LoggerFactory.getLogger(PdfReportService.class);
    private static final String FONT_PATH = "fonts/SimHei.ttf";
    private static final String FALLBACK_FONT = "Helvetica";

    private final boolean chinese;
    private final Font titleFont;
    private final Font headingFont;
    private final Font bodyFont;
    private final Font tableHeaderFont;
    private final Font tableCellFont;

    public PdfReportService() {
        BaseFont bf = loadChineseBaseFont();
        this.chinese = bf.charExists('评') && bf.charExists('级');
        this.titleFont = new Font(bf, 20, Font.BOLD, new Color(19, 69, 93));
        this.headingFont = new Font(bf, 14, Font.BOLD);
        this.bodyFont = new Font(bf, 10, Font.NORMAL);
        this.tableHeaderFont = new Font(bf, 10, Font.BOLD);
        this.tableCellFont = new Font(bf, 9, Font.NORMAL);
    }

    /**
     * 生成 PDF 报表字节数组。
     *
     * @param request 导出请求（含指标数据）
     * @param summary 报表摘要
     * @return PDF 字节数组
     */
    public byte[] generatePdf(ExportReportRequest request, ReportSummary summary) {
        var config = request.heatmapConfig();
        boolean window = config != null && config.has("projectVersion");
        if (window && !chinese) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR, "缺少 PDF 中文字体，请安装后重试");
        }
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Document doc = new Document(PageSize.A4, 38, 38, 32, 32);
            PdfWriter.getInstance(doc, baos);
            doc.open();
            line(doc, "城市微观交通评估报告", titleFont);
            line(doc, "工程 " + summary.projectId() + "    " + formatDateTime(summary.createdAt()), bodyFont);
            line(doc, "归档 " + summary.id(), bodyFont);
            if (window) {
                int end = config.path("windowEnd").asInt();
                line(doc, "工程版本 v" + config.path("projectVersion").asInt()
                    + "      统计时段 (" + (end - 5) + ", " + end + "] 秒", headingFont);
            }
            line(doc, summary.averageDelay() == null ? "路网 LOS    无信控通行样本"
                : "路网 LOS    " + summary.networkLOS() + "       信控延误估计    "
                    + decimal(summary.averageDelay()) + " 秒/车", headingFont);
            String image = findBase64Image(config);
            if (image == null) image = findBase64Image(request.snapshot());
            if (image != null) {
                line(doc, "热力图    " + (config == null ? "" : config.path("legend").asText("")), bodyFont);
                addImage(doc, image);
            } else if (window) {
                throw new ApiException(ErrorCode.BAD_REQUEST, "缺少热力图截图");
            }
            line(doc, "交叉口 LOS 评级", headingFont);
            var los = request.intersectionLos();
            if (los == null || los.isEmpty()) {
                line(doc, "无信控通行样本，未评级", bodyFont);
            } else {
                var table = table(new float[]{52, 14, 21, 13}, "路口 ID", "车次", "延误 (秒/车)", "LOS");
                los.fields().forEachRemaining(e -> addLos(table, e.getKey(), e.getValue()));
                if (los.isArray()) for (var item : los) addLos(table, field(item, "nodeId", "id"), item);
                doc.add(table);
            }
            var lanes = request.laneMetrics();
            if (lanes != null && !lanes.isEmpty()) {
                line(doc, "车道级指标", headingFont);
                var table = table(new float[]{39, 15, 14, 15, 17}, "车道 ID", "流量 (pcu/h)",
                    window ? "速度 (m/s)" : "速度 (km/h)", "密度 (辆/km)", window ? "峰值队列 (辆)" : "队长 (m)");
                lanes.fields().forEachRemaining(e -> addLane(table, e.getKey(), e.getValue()));
                if (lanes.isArray()) for (var item : lanes) addLane(table, field(item, "laneId", "id"), item);
                doc.add(table);
            }
            doc.close();
            return baos.toByteArray();
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            log.error("PDF 生成失败: reportId={}", summary.id(), e);
            throw new IllegalStateException("PDF 生成失败", e);
        }
    }

    private void line(Document doc, String text, Font font) {
        Paragraph line = new Paragraph(text, font);
        line.setSpacingAfter(6);
        doc.add(line);
    }

    static Image decodeImage(String encoded) {
        try {
            byte[] bytes = Base64.getDecoder().decode(encoded);
            if (!((bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xd8)
                || (bytes[0] == (byte) 0x89 && bytes[1] == 0x50))) throw new IllegalArgumentException();
            return Image.getInstance(bytes);
        } catch (Exception e) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "热力图截图无效，请重新导出");
        }
    }

    private void addImage(Document doc, String encoded) {
        Image image = decodeImage(encoded);
        try {
            image.scaleToFit(515, 246);
            image.setAlignment(Element.ALIGN_CENTER);
            doc.add(image);
        } catch (Exception e) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "热力图截图无效，请重新导出");
        }
    }

    static String findBase64Image(JsonNode node) {
        String image = imageField(node);
        if (image == null && node != null) {
            for (var child : node) {
                if (child.isObject() && (image = imageField(child)) != null) break;
            }
        }
        return image;
    }

    private static String imageField(JsonNode node) {
        if (node == null) return null;
        for (String key : new String[]{"heatmapImage", "screenshot", "image", "heatmapBase64"}) {
            String value = node.path(key).asText("");
            if (!value.isBlank()) return value;
        }
        return null;
    }

    private PdfPTable table(float[] widths, String... headers) {
        PdfPTable table = new PdfPTable(widths);
        table.setWidthPercentage(100);
        table.setHeaderRows(1);
        for (String text : headers) cell(table, text, true);
        return table;
    }

    private void cell(PdfPTable table, String value, boolean header) {
        var cell = new PdfPCell(new Phrase(value, header ? tableHeaderFont : tableCellFont));
        cell.setPadding(5);
        cell.setBorderColor(new Color(205, 219, 226));
        if (header) cell.setBackgroundColor(new Color(225, 239, 244));
        cell.setHorizontalAlignment(Element.ALIGN_CENTER);
        table.addCell(cell);
    }

    private void addLos(PdfPTable table, String id, JsonNode item) {
        double delay = LosCalculator.extractDelay(item);
        cell(table, id, false);
        cell(table, field(item, "sampleCount", "count"), false);
        cell(table, delay < 0 ? "-" : decimal(delay), false);
        cell(table, delay < 0 ? field(item, "grade", "los") : LosCalculator.losGrade(delay), false);
    }

    private void addLane(PdfPTable table, String id, JsonNode item) {
        cell(table, id, false);
        cell(table, field(item, "pcuPerHour", "flow"), false);
        cell(table, field(item, "avgSpeed", "speed"), false);
        cell(table, field(item, "density", "density"), false);
        cell(table, field(item, "maxQueueLen", "queueLength"), false);
    }

    private String field(JsonNode item, String key, String legacy) {
        var value = item.has(key) ? item.get(key) : item.path(legacy);
        return value.isFloatingPointNumber() ? decimal(value.asDouble()) : value.asText("-");
    }

    private String decimal(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private String formatDateTime(OffsetDateTime dateTime) {
        return dateTime == null ? "-" : dateTime.withOffsetSameInstant(java.time.ZoneOffset.UTC)
            .format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss 'UTC'"));
    }

    private BaseFont loadChineseBaseFont() {
        // 1. Try loading bundled font from classpath (development)
        ClassPathResource fontResource = new ClassPathResource(FONT_PATH);
        if (fontResource.exists()) {
            try (InputStream is = fontResource.getInputStream()) {
                byte[] fontBytes = is.readAllBytes();
                return BaseFont.createFont(FONT_PATH, BaseFont.IDENTITY_H,
                    BaseFont.EMBEDDED, true, fontBytes, null);
            } catch (Exception e) {
                log.warn("类路径中文字体加载失败: {}", e.getMessage());
            }
        }

        // 2. Try system font paths (Docker /app/fonts/ volume or OS font directories)
        String[] systemFontPaths = {
            "/app/fonts/SimHei.ttf",
            "C:/Windows/Fonts/simhei.ttf",
            "C:/Windows/Fonts/msyh.ttc,0",
            "/app/fonts/NotoSansCJK-Regular.ttc,2",
            "/usr/share/fonts/truetype/noto-cjk/NotoSansCJK-Regular.ttc,2",
            "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc,2"
        };
        for (String path : systemFontPaths) {
            try {
                return BaseFont.createFont(path, BaseFont.IDENTITY_H, BaseFont.EMBEDDED);
            } catch (Exception e) {
                // Font not found at this path, try next
            }
        }

        // 3. Fallback to Helvetica (Chinese characters will render as blank)
        log.warn("未找到中文字体，PDF 中文字符将无法正常显示。"
            + "请在 /app/fonts/ 目录放置 SimHei.ttf 或使用包含 Noto CJK 字体的 Docker 镜像。");
        try {
            return BaseFont.createFont(FALLBACK_FONT, BaseFont.WINANSI, BaseFont.EMBEDDED);
        } catch (Exception e) {
            throw new IllegalStateException("无法加载基础字体", e);
        }
    }
}
