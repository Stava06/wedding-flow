package com.weddingflow.guest.internal.web;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;

import com.weddingflow.guest.internal.app.ImportService.BatchView;
import com.weddingflow.guest.internal.app.ImportService.DuplicateView;
import com.weddingflow.guest.internal.app.ImportService.ImportResult;
import com.weddingflow.guest.internal.app.ImportService.RowView;
import com.weddingflow.shared.Page;

/** The CSV import's request and response bodies (API.md §B5). */
final class ImportDtos {

    private ImportDtos() {
    }

    /** {@code EXPIRED} is derived: a {@code PREVIEWED} batch past {@code expiresAt}, not yet purged. */
    enum ImportStatus { PREVIEWED, COMMITTED, CANCELLED, EXPIRED }

    enum ImportRowStatus { VALID, ERROR }

    enum DuplicateOn { NAME, EMAIL, PHONE }

    @Schema(name = "ImportResult")
    record ImportResultResponse(@Schema(requiredMode = RequiredMode.REQUIRED) int householdsCreated,
                                @Schema(requiredMode = RequiredMode.REQUIRED) int guestsCreated,
                                @Schema(requiredMode = RequiredMode.REQUIRED) int tagsCreated,
                                @Schema(requiredMode = RequiredMode.REQUIRED) int rowsImported,
                                @Schema(requiredMode = RequiredMode.REQUIRED) int rowsExcluded) {

        static ImportResultResponse of(ImportResult r) {
            return r == null ? null : new ImportResultResponse(r.householdsCreated(), r.guestsCreated(),
                    r.tagsCreated(), r.rowsImported(), r.rowsExcluded());
        }
    }

    @Schema(name = "ImportBatch")
    record ImportBatchResponse(@Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
                               @Schema(requiredMode = RequiredMode.REQUIRED) ImportStatus status,
                               @Schema(requiredMode = RequiredMode.REQUIRED) long version,
                               @Schema(requiredMode = RequiredMode.REQUIRED) int rowCount,
                               @Schema(requiredMode = RequiredMode.REQUIRED) int validCount,
                               @Schema(requiredMode = RequiredMode.REQUIRED) int errorCount,
                               @Schema(requiredMode = RequiredMode.REQUIRED) int duplicateCount,
                               @Schema(requiredMode = RequiredMode.REQUIRED) Instant expiresAt,
                               @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt,
                               @Schema(requiredMode = RequiredMode.REQUIRED, nullable = true,
                                       description = "Set once COMMITTED") ImportResultResponse result) {

        static ImportBatchResponse of(BatchView b) {
            return new ImportBatchResponse(b.id(), ImportStatus.valueOf(b.status()), b.version(), b.rowCount(),
                    b.validCount(), b.errorCount(), b.duplicateCount(), b.expiresAt(), b.createdAt(),
                    ImportResultResponse.of(b.result()));
        }
    }

    @Schema(name = "PersonName", description = "G-8: the SPA formats it (order, bidi isolation)")
    record PersonName(@Schema(requiredMode = RequiredMode.REQUIRED) String firstName,
                      @Schema(requiredMode = RequiredMode.REQUIRED, nullable = true) String lastName) {
    }

    @Schema(name = "ImportCellError")
    record CellError(@Schema(requiredMode = RequiredMode.REQUIRED, description = "Template column name") String column,
                     @Schema(requiredMode = RequiredMode.REQUIRED,
                             description = "A field error code (PROBLEM_TYPES §5)") String code) {
    }

    @Schema(name = "ImportDuplicate")
    record Duplicate(@Schema(requiredMode = RequiredMode.REQUIRED) DuplicateOn on,
                     @Schema(requiredMode = RequiredMode.REQUIRED, nullable = true,
                             description = "An existing guest; null for a match with an earlier row")
                     UUID matchedGuestId,
                     @Schema(requiredMode = RequiredMode.REQUIRED, nullable = true,
                             description = "An earlier row of the same file") Integer matchedRowNo,
                     @Schema(requiredMode = RequiredMode.REQUIRED, nullable = true,
                             description = "The existing guest's current name; null for row matches or a guest "
                                     + "deleted since the upload") PersonName matchedGuestName) {

        static Duplicate of(DuplicateView d) {
            return new Duplicate(DuplicateOn.valueOf(d.on().name()), d.matchedGuestId(), d.matchedRowNo(),
                    d.matchedGuestName() == null ? null
                            : new PersonName(d.matchedGuestName().firstName(), d.matchedGuestName().lastName()));
        }
    }

    @Schema(name = "ImportWarning", description = "D-74: a household value that differs from an earlier row's; "
            + "the earlier one is kept")
    record Warning(@Schema(requiredMode = RequiredMode.REQUIRED, description = "Template column name") String column,
                   @Schema(requiredMode = RequiredMode.REQUIRED, allowableValues = "HOUSEHOLD_VALUE_CONFLICT")
                   String code,
                   @Schema(requiredMode = RequiredMode.REQUIRED, description = "The value the household keeps")
                   String keptValue,
                   @Schema(requiredMode = RequiredMode.REQUIRED, description = "The row it comes from")
                   int keptRowNo) {
    }

    @Schema(name = "ImportRow")
    record ImportRowResponse(@Schema(requiredMode = RequiredMode.REQUIRED, description = "1-based data row")
                             int rowNo,
                             @Schema(requiredMode = RequiredMode.REQUIRED) ImportRowStatus status,
                             @Schema(requiredMode = RequiredMode.REQUIRED,
                                     description = "The template columns' values as uploaded (null when empty)")
                             Map<String, String> values,
                             @Schema(requiredMode = RequiredMode.REQUIRED) List<CellError> errors,
                             @Schema(requiredMode = RequiredMode.REQUIRED) List<Duplicate> duplicates,
                             @Schema(requiredMode = RequiredMode.REQUIRED) List<Warning> warnings) {

        static ImportRowResponse of(RowView r) {
            return new ImportRowResponse(r.rowNo(), ImportRowStatus.valueOf(r.status().name()), r.values(),
                    r.errors().stream().map(e -> new CellError(e.column(), e.code())).toList(),
                    r.duplicates().stream().map(Duplicate::of).toList(),
                    r.warnings().stream().map(w -> new Warning(w.column(), w.code(), w.keptValue(), w.keptRowNo()))
                            .toList());
        }
    }

    @Schema(name = "PageImportRow")
    record ImportRowPage(@Schema(requiredMode = RequiredMode.REQUIRED) List<ImportRowResponse> items,
                         @Schema(requiredMode = RequiredMode.REQUIRED) int page,
                         @Schema(requiredMode = RequiredMode.REQUIRED) int size,
                         @Schema(requiredMode = RequiredMode.REQUIRED) long totalItems) {

        static ImportRowPage of(Page<RowView> page) {
            return new ImportRowPage(page.items().stream().map(ImportRowResponse::of).toList(), page.page(),
                    page.size(), page.totalItems());
        }
    }

    @Schema(name = "CommitImportRequest")
    record CommitImportRequest(@Schema(requiredMode = RequiredMode.REQUIRED) Long version,
                               @Schema(description = "Row numbers to leave out; ERROR rows are always excluded")
                               List<Integer> excludedRows) {
    }
}
