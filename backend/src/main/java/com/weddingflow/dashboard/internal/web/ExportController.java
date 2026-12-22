package com.weddingflow.dashboard.internal.web;

import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.weddingflow.dashboard.internal.app.GuestExportService;
import com.weddingflow.dashboard.internal.app.GuestExportService.GuestExport;
import com.weddingflow.dashboard.internal.app.SeatingExportService;
import com.weddingflow.dashboard.internal.app.SeatingExportService.SeatingExport;
import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingId;

/** The guest-list export (API.md §B5, GST-7) and the seating-chart export (API.md §B5, SEAT-10). */
@RestController
@RequestMapping("/api/v1/weddings/{weddingId}/exports")
@Tag(name = "dashboard")
class ExportController {

    static final String TEXT_CSV = "text/csv;charset=UTF-8";

    private final GuestExportService exports;
    private final SeatingExportService seatingExports;

    ExportController(GuestExportService exports, SeatingExportService seatingExports) {
        this.exports = exports;
        this.seatingExports = seatingExports;
    }

    @GetMapping(path = "/guests.csv", produces = TEXT_CSV)
    @Operation(operationId = "exportGuests", summary = "The guest list as CSV (EDITOR and OWNER, D-42)",
            description = "The import template's columns plus rsvp_status, meal, dietary_notes, table and origin. "
                    + "Cells starting with =, +, -, @, TAB or CR are prefixed with '. Audited (GUESTS_EXPORTED). "
                    + "At most 20 exports an hour per user (API.md §A8 W4) → 429 with Retry-After.",
            responses = @ApiResponse(responseCode = "200", description = "OK",
                    content = @Content(mediaType = TEXT_CSV, schema = @Schema(type = "string"))))
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.RATE_LIMITED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<byte[]> exportGuests(@PathVariable UUID weddingId) {
        GuestExport export = exports.export(WeddingId.of(weddingId));
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(export.fileName()).build().toString())
                .body(export.content());
    }

    @GetMapping(path = "/seating.csv", produces = TEXT_CSV)
    @Operation(operationId = "exportSeating",
            summary = "The seating chart as CSV for the caterer or venue (EDITOR and OWNER, SEAT-10)",
            description = "Two sections separated by an empty line. Tables, in number order: table_number, "
                    + "table_name, capacity, seats_taken, adults, children, infants_with_seat, infants_on_lap, "
                    + "one 'meal: <name>' count per active meal option (and per retired option a seated guest "
                    + "still has), no_meal. Then one row per seated guest: table_number, table_name, guest_name, "
                    + "age_group, takes_seat, meal, dietary_notes. Cells starting with =, +, -, @, TAB or CR are "
                    + "prefixed with '. Audited (SEATING_EXPORTED). Shares the guest export's limit of 20 exports "
                    + "an hour per user (API.md §A8 W4) → 429 with Retry-After.",
            responses = @ApiResponse(responseCode = "200", description = "OK",
                    content = @Content(mediaType = TEXT_CSV, schema = @Schema(type = "string"))))
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.RATE_LIMITED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<byte[]> exportSeating(@PathVariable UUID weddingId) {
        SeatingExport export = seatingExports.export(WeddingId.of(weddingId));
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(export.fileName()).build().toString())
                .body(export.content());
    }
}
