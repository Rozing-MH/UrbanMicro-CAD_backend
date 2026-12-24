package com.urbanmicrocad.project.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateProjectRequest(
    @NotBlank(message = "工程名称不能为空") @Size(max = 100, message = "工程名称不能超过 100 字") String name,
    @Size(max = 1000, message = "工程描述不能超过 1000 字") String description
) {
}
