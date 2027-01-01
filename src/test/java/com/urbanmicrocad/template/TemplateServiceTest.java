package com.urbanmicrocad.template;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.urbanmicrocad.common.exception.ApiException;
import com.urbanmicrocad.common.validation.CrossSectionValidator;
import com.urbanmicrocad.template.dto.TemplateDTO;
import com.urbanmicrocad.template.dto.SaveCustomTemplateRequest;
import com.urbanmicrocad.template.entity.ProjectTemplate;
import com.urbanmicrocad.template.converter.TemplateConverter;
import com.urbanmicrocad.template.mapper.TemplateMapper;
import com.urbanmicrocad.template.service.TemplateService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TemplateServiceTest {

    @Test
    void summariesOnlyOfferDeclaredVariantsAndPreserveDetail() throws Exception {
        var mapper = mock(TemplateMapper.class);
        var service = new TemplateService(mapper, new TemplateConverter());
        var row = new ProjectTemplate();
        row.setCategory("VIADUCT");
        var source = new ObjectMapper().readTree("""
            {"key":"sample","counts":[8,2,8,"4",0,-2,1.5],"variants":{"8":{},"4":{},"2":null}}
            """);
        row.setSnapshotData(source);
        when(mapper.selectList(any())).thenReturn(List.of(row));
        var summary = service.list(null, null).getFirst().snapshotData();
        assertThat(summary.path("counts").toString()).isEqualTo("[8]");
        assertThat(summary.has("variants")).isFalse();
        assertThat(summary.path("system").booleanValue()).isTrue();
        row.setUserId(1L);
        ((ObjectNode) source).put("system",true);
        assertThat(service.list(null, null).getFirst().snapshotData().path("system").booleanValue()).isFalse();
        assertThat(source.path("counts").size()).isEqualTo(7);
        ((ObjectNode) source).remove("counts");
        assertThat(service.list(null, null).getFirst().snapshotData().path("counts").isEmpty()).isTrue();
    }

    @Test
    void sectionCapabilitiesUsePhysicalInboundDividers() throws Exception {
        var json = new ObjectMapper();
        var profile = json.readTree("""
            {"id":"copy","lanes":[{"id":"a","width":3,"type":"CAR","direction":"BACKWARD"},
              {"id":"b","width":3,"type":"CAR","direction":"BACKWARD"},
              {"id":"c","width":3,"type":"CAR","direction":"BACKWARD"}],
              "totalWidth":9,"median":{"type":"NONE","width":0},"sidewalk":{"leftWidth":0,"rightWidth":0}}
            """);
        CrossSectionValidator.validate(profile, "profile");
        var copy = (ObjectNode) profile.deepCopy();
        copy.put("ramp", false).put("furniture", "VIADUCT");
        var guides = copy.putObject("junctionGuides").put("atStart", true);
        guides.putArray("dividers").add(0).add(1);
        CrossSectionValidator.validate(copy, "profile");
        for (var invalid : List.of("[1,0]", "[0,0]", "[-1]", "[2]", "[0.5]", "null")) {
            guides.set("dividers", json.readTree(invalid));
            assertThatThrownBy(() -> CrossSectionValidator.validate(copy, "profile"))
                .isInstanceOf(ApiException.class).hasMessageContaining("junctionGuides.dividers");
        }
        copy.remove("junctionGuides");
        copy.put("ramp", "false");
        assertThatThrownBy(() -> CrossSectionValidator.validate(copy, "profile")).hasMessageContaining("profile.ramp");
        copy.put("ramp", true).put("furniture", "DECK");
        assertThatThrownBy(() -> CrossSectionValidator.validate(copy, "profile")).hasMessageContaining("profile.furniture");
    }

    @Test
    void invalidCustomSectionFailsBeforeInsert() throws Exception {
        var mapper = mock(TemplateMapper.class);
        var service = new TemplateService(mapper, new TemplateConverter());
        var profile = new ObjectMapper().readTree("{\"lanes\":[]}");
        var request = new SaveCustomTemplateRequest("draft", profile);
        assertThatThrownBy(() -> service.saveCustomTemplate(null, request))
            .isInstanceOf(ApiException.class).hasMessageContaining("profile.lanes");
        verifyNoInteractions(mapper);
    }

    @Test
    void readsSharedSectionsAndBothDetailKeysFromDatabase() throws Exception {
        TemplateMapper mapper = mock(TemplateMapper.class);
        TemplateService service = new TemplateService(mapper, new TemplateConverter());
        ProjectTemplate row = new ProjectTemplate();
        row.setId(UUID.randomUUID());
        row.setName("库内断面");
        row.setCategory("ROAD_SECTION");
        row.setSnapshotData(new ObjectMapper().readTree("""
            {"profile":{"id":"db-only","lanes":[{"width":3.75}],"median":{"width":0},
            "sidewalk":{"leftWidth":1,"rightWidth":1},"totalWidth":5.75}}
            """));
        when(mapper.selectList(any())).thenReturn(List.of(row));
        when(mapper.selectOne(any())).thenReturn(row);

        List<TemplateDTO> templates = service.list("ROAD_SECTION", null);
        assertThat(templates).hasSize(1);
        TemplateDTO template = templates.getFirst();
        assertThat(template.category()).isEqualTo("ROAD_SECTION");
        assertThat(template.name()).isEqualTo(row.getName());
        assertProfileWidthIsConsistent(template.profile());
        assertThat(service.getCrossSection("db-only")).isEqualTo(template.profile());
        assertThat(service.get(row.getId(), null)).isEqualTo(template);
    }

    @Test
    void throwsNotFoundForUnknownCrossSectionId() {
        TemplateMapper mapper = mock(TemplateMapper.class);
        TemplateService service = new TemplateService(mapper, new TemplateConverter());

        assertThatThrownBy(() -> service.getCrossSection("missing-profile"))
            .isInstanceOf(ApiException.class)
            .hasMessageContaining("断面模板不存在");
    }

    @Test
    void returnsEmptyListForUnknownCategoryWithoutQueryingDatabase() {
        TemplateMapper mapper = mock(TemplateMapper.class);
        TemplateService service = new TemplateService(mapper, new TemplateConverter());

        assertThat(service.list("UNKNOWN_CATEGORY", null)).isEqualTo(List.of());
        verifyNoInteractions(mapper);
    }

    private static void assertProfileWidthIsConsistent(JsonNode profile) {
        double laneWidth = 0;
        for (JsonNode lane : profile.get("lanes")) {
            laneWidth += lane.get("width").asDouble();
        }
        double medianWidth = profile.get("median").get("width").asDouble();
        double sidewalkWidth =
            profile.get("sidewalk").get("leftWidth").asDouble()
                + profile.get("sidewalk").get("rightWidth").asDouble();

        assertThat(profile.get("totalWidth").asDouble()).isCloseTo(laneWidth + medianWidth + sidewalkWidth, within(0.0001));
    }
}
