package com.weddingflow.dashboard.internal.web;

import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.weddingflow.dashboard.internal.app.DashboardService;
import com.weddingflow.dashboard.internal.web.DashboardDtos.DashboardResponse;
import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingId;

/** The wedding dashboard (API.md §B8; DSH-1…4, DSH-6). */
@RestController
@RequestMapping("/api/v1/weddings/{weddingId}/dashboard")
@Tag(name = "dashboard")
class DashboardController {

    private final DashboardService dashboards;

    DashboardController(DashboardService dashboards) {
        this.dashboards = dashboards;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getDashboard",
            summary = "Headcounts, meal totals, response rate, invitation states and seating progress",
            description = "Every member (VIEWER+), every wedding status. Aggregated from the source tables on each "
                    + "call in one snapshot (DSH-6); polled every 15 s while visible (A-11).")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    DashboardResponse getDashboard(@PathVariable UUID weddingId) {
        return DashboardResponse.of(dashboards.dashboard(WeddingId.of(weddingId)));
    }
}
