package com.urbanmicrocad.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmicrocad.common.exception.ApiException;
import com.urbanmicrocad.common.security.CurrentUser;
import com.urbanmicrocad.project.entity.Project;
import com.urbanmicrocad.project.service.IProjectService;
import com.urbanmicrocad.report.converter.ReportConverter;
import com.urbanmicrocad.report.dto.ExportReportRequest;
import com.urbanmicrocad.report.entity.EvaluationReport;
import com.urbanmicrocad.report.mapper.EvaluationReportMapper;
import com.urbanmicrocad.report.service.PdfReportService;
import com.urbanmicrocad.report.service.ReportService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ReportWindowTest {
    private final ObjectMapper json = new ObjectMapper();
    private final CurrentUser user = new CurrentUser(1L, "demo", "USER");
    private final IProjectService projects = mock(IProjectService.class);
    private final EvaluationReportMapper reports = mock(EvaluationReportMapper.class);
    private final PdfReportService pdf = mock(PdfReportService.class);
    private final ReportService service = new ReportService(reports, projects, pdf, new ReportConverter());
    private final Project project = new Project();
    private ExportReportRequest request;

    @BeforeEach
    void setup() throws Exception {
        project.setId(UUID.randomUUID());
        project.setVersion(2);
        project.setTopologyData(json.readTree("""
            {"nodes":[{"id":"a","connectedSegmentIds":["left","s"]},{"id":"b","connectedSegmentIds":["s","right"]}],
             "segments":[{"id":"s","length":100,"startNodeId":"a","endNodeId":"b"}],
             "lanes":[{"id":"l","segmentId":"s","direction":"BOTH"}]}
            """));
        project.setRuleData(json.readTree("""
            {"ruleSets":[{"nodeId":"a","trafficLight":{}},{"nodeId":"b","trafficLight":{}}],
             "simulation":{"seed":1972,"runtime":{"specs":{"CAR":{}},"speedLimit":50.0}}}
            """));
        when(projects.requireProjectForUpdate(user, project.getId())).thenReturn(project);
        request = new ExportReportRequest(project.getId(), "PDF", null, json.readTree("""
            [{"laneId":"l","windowEnd":10,"vehicleCount":0,"vehicleSeconds":8,"avgSpeed":5,
              "density":16,"throughput":2880,"pcuPerHour":2880,"congestionRatio":1.6,
              "avgDelay":15,"currentQueueLen":0,"maxQueueLen":2,"approaches":[
                {"nodeId":"a","count":1,"delaySeconds":0,"queueLength":0},
                {"nodeId":"b","count":3,"delaySeconds":60,"queueLength":0}]}]
            """), json.readTree("""
            [{"nodeId":"a","sampleCount":1,"averageDelay":0,"grade":"F","queueLength":0,
              "throughput":720,"approachDelays":[{"fromSegmentId":"s","delay":0}]},
             {"nodeId":"b","sampleCount":3,"averageDelay":20,"grade":"A","queueLength":0,
              "throughput":2160,"approachDelays":[{"fromSegmentId":"s","delay":20}]}]
            """), json.readTree("""
            {"projectVersion":2,"windowEnd":10,"heatmapImage":"mock","segmentMetrics":[
              {"segmentId":"s","avgSpeed":5,"volume":2880,"density":16,"volumeCapacity":1.6,
               "peakLaneRatio":1.6,"delay":15,"los":"A"}]}
            """), json.readTree("""
            {"version":1,"options":{"runtime":{"speedLimit":50,"specs":{"CAR":{}}},"seed":1972},
             "stats":{"windowEnd":10,"delaySamples":4,"averageDelay":15,"maxQueueLength":2,
                      "throughput":720,"averageSpeed":5},
             "samples":[{"id":"v","type":"CAR","laneId":"l","segmentId":"s","reverse":true,
               "time":10,"arrived":true,"speed":5,"x":-1,"y":0,"z":0}]}
            """), null);
    }

    @Test
    void bothDirectionsShareOneLaneAndAllOutputsUseWeightedDelay() {
        service.export(user, request);
        var capture = ArgumentCaptor.forClass(EvaluationReport.class);
        verify(reports).insert(capture.capture());
        var report = capture.getValue();
        assertThat(report.getIntersectionLos().at("/0/grade").asText()).isEqualTo("A");
        assertThat(report.getIntersectionLos().at("/1/grade").asText()).isEqualTo("B");
        assertThat(report.getHeatmapConfig().at("/segmentMetrics/0/los").asText()).isEqualTo("B");
        assertThat(request.intersectionLos().at("/1/grade").asText()).isEqualTo("A");
        verify(pdf).generatePdf(argThat(r -> r.intersectionLos() == report.getIntersectionLos()),
            argThat(s -> s.averageDelay() == 15 && "B".equals(s.networkLOS())));
    }

    @Test
    void acceptsExactlyTwoMillionJsonCharactersButRejectsOneMore() {
        var config = (ObjectNode) request.heatmapConfig();
        config.put("legend", "");
        int used = config.toString().length() + request.laneMetrics().toString().length()
            + request.intersectionLos().toString().length() + request.flightLineData().toString().length();
        String padding = "x".repeat(2_000_000 - used);
        config.put("legend", padding + "x");
        rejects("报表数据过大");
        verifyNoInteractions(projects);
        config.put("legend", padding);
        service.export(user, request);
        verify(reports).insert(any(EvaluationReport.class));
    }

    @Test
    void rejectsWrongEndOfLaneEvenWhenBothNodesHaveSignals() {
        ((ObjectNode) project.getTopologyData().at("/lanes/0")).put("direction", "FORWARD");
        rejects("信控进口");
    }

    @Test
    void rejectsDuplicatePhysicalLane() {
        ((ArrayNode) request.laneMetrics()).add(request.laneMetrics().get(0));
        rejects("车道指标引用");
    }

    @Test
    void rejectsUnweightedAverageAndMismatchedParameters() {
        var stats = (ObjectNode) request.flightLineData().get("stats");
        stats.put("averageDelay", 10);
        rejects("averageDelay");
        stats.put("averageDelay", 15);
        ((ObjectNode) request.flightLineData().get("options")).put("seed", "1972");
        rejects("仿真参数");
    }

    @Test
    void rejectsCoercedOrOutOfWindowSamples() {
        var point = (ObjectNode) request.flightLineData().at("/samples/0");
        point.put("time", "10");
        rejects("time");
        point.put("time", 5);
        rejects("轨迹采样");
        point.put("time", 10).put("speed", -1);
        rejects("speed");
    }

    private void rejects(String message) {
        assertThatThrownBy(() -> service.export(user, request))
            .isInstanceOf(ApiException.class).hasMessageContaining(message);
        verifyNoInteractions(reports, pdf);
    }
}
