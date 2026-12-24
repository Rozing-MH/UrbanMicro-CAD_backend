package com.urbanmicrocad.project.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record SaveAsRequest(
    @NotBlank(message = "工程名称不能为空") @Size(max = 100, message = "工程名称不能超过 100 字") String name,
    @Valid @NotNull(message = "缺少待另存的快照") SaveSnapshotRequest snapshot
) {}
