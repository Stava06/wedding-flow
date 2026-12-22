package com.weddingflow.dashboard.internal.web;

import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.weddingflow.dashboard.internal.app.DashboardService;
import com.weddingflow.dashboard.internal.web.DashboardDtos.ActivityPage;
import com.weddingflow.dashboard.internal.web.DashboardDtos.DashboardResponse;
import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingId;

/** The wedding dashboard (API.md §B8; DSH-1…6). */
@RestController
@RequestMapping("/api/v1/weddings/{weddingId}/dashboard")
@Tag(name = "dashboard")
class DashboardController {

    static final int DEFAULT_ACTIVITY_SIZE = 20;
    static final int MAX_ACTIVITY_SIZE = 100;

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

    @GetMapping(path = "/activity", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getDashboardActivity",
            summary = "Recent RSVP activity across the wedding, newest first (DSH-5)",
            description = "Every member (VIEWER+), every wedding status. One entry per accepted RSVP submission "
                    + "(RSVP-9) of any household: who answered, when, and counts of what changed. No dietary notes, "
                    + "meal choices or plus-one names (D-57, D-67); the invitation's history has the details. "
                    + "Default size 20; polled every 15 s while visible (A-11).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ActivityPage getDashboardActivity(@PathVariable UUID weddingId, @RequestParam(required = false) Integer page,
                                      @RequestParam(required = false) Integer size) {
        int p = page == null ? 0 : page;
        if (p < 0) {
            throw FieldErrors.single("#/query/page", FieldErrorCode.OUT_OF_RANGE, "page must be 0 or more.");
        }
        int s = size == null ? DEFAULT_ACTIVITY_SIZE : size;
        if (s < 1 || s > MAX_ACTIVITY_SIZE) {
            throw FieldErrors.single("#/query/size", FieldErrorCode.OUT_OF_RANGE, "size must be between 1 and 100.");
        }
        return ActivityPage.of(dashboards.activity(WeddingId.of(weddingId), p, s));
    }
}
