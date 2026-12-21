package com.weddingflow.guest.internal.web;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.weddingflow.guest.internal.app.ImportService;
import com.weddingflow.guest.internal.app.ImportService.RowFilter;
import com.weddingflow.guest.internal.importing.ImportCsv;
import com.weddingflow.guest.internal.web.ImportDtos.CommitImportRequest;
import com.weddingflow.guest.internal.web.ImportDtos.ImportBatchResponse;
import com.weddingflow.guest.internal.web.ImportDtos.ImportResultResponse;
import com.weddingflow.guest.internal.web.ImportDtos.ImportRowPage;
import com.weddingflow.platform.idempotency.IdempotencyKey;
import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingId;

/** CSV import (API.md §B5; GST-5, GST-6, US-03). {@code EDITOR}+ throughout: the preview is raw PII. */
@RestController
@RequestMapping("/api/v1/weddings/{weddingId}/imports")
@Tag(name = "guest")
class ImportController {

    private final ImportService imports;

    ImportController(ImportService imports) {
        this.imports = imports;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)   // documents 201; the ResponseEntity adds Location
    @Operation(operationId = "createImport", summary = "Upload a guest CSV and get a preview (kept 24 h)",
            description = "multipart/form-data with the part 'file', at most 1 MB and 2,000 rows; strict UTF-8 "
                    + "(a byte-order mark is stripped). Header row required; names case-insensitive. Nothing is "
                    + "created until commitImport. At most 20 uploads an hour per user (API.md §A8 W3) → 429 with "
                    + "Retry-After.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.PAYLOAD_TOO_LARGE, ProblemType.UNSUPPORTED_MEDIA_TYPE,
            ProblemType.WEDDING_ARCHIVED, ProblemType.RATE_LIMITED, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    ResponseEntity<ImportBatchResponse> createImport(@PathVariable UUID weddingId,
                                                     @RequestPart("file") MultipartFile file) {
        if (file.getSize() > ImportCsv.MAX_BYTES) {
            throw new DomainProblem(ProblemType.PAYLOAD_TOO_LARGE, "The file is larger than 1 MB.");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        ImportBatchResponse created = ImportBatchResponse.of(imports.create(WeddingId.of(weddingId), bytes));
        return ResponseEntity.created(WebParams.location(weddingId, "imports", created.id())).body(created);
    }

    @GetMapping(path = "/{importId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getImport", summary = "An import batch with its counts (404 once purged)")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ImportBatchResponse getImport(@PathVariable UUID weddingId, @PathVariable UUID importId) {
        return ImportBatchResponse.of(imports.get(WeddingId.of(weddingId), importId));
    }

    @GetMapping(path = "/{importId}/rows", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listImportRows", summary = "The preview's rows, in row order",
            description = "409 import-not-committable once the batch is committed, cancelled or expired.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.IMPORT_NOT_COMMITTABLE, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    ImportRowPage listImportRows(@PathVariable UUID weddingId, @PathVariable UUID importId,
                                 @RequestParam(required = false) RowFilter filter,
                                 @RequestParam(required = false) Integer page,
                                 @RequestParam(required = false) Integer size) {
        return ImportRowPage.of(imports.rows(WeddingId.of(weddingId), importId,
                filter == null ? RowFilter.ALL : filter, WebParams.page(page, size)));
    }

    @PostMapping(path = "/{importId}/commit", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "commitImport", summary = "Create the households and guests of a preview",
            description = "All or nothing. Idempotency-Key is required (D-33): a retry with the same key and "
                    + "body replays the first response; the same key with another body → 422. A batch that is "
                    + "already committed returns its result.",
            parameters = @Parameter(name = IdempotencyKey.HEADER, in = ParameterIn.HEADER, required = true,
                    schema = @Schema(type = "string", maxLength = 255, pattern = "^[A-Za-z0-9._:-]+$")))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_VERSION,
            ProblemType.IMPORT_NOT_COMMITTABLE, ProblemType.WEDDING_ARCHIVED, ProblemType.IDEMPOTENCY_KEY_REUSED,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ImportResultResponse commitImport(@PathVariable UUID weddingId, @PathVariable UUID importId,
                                      @Parameter(hidden = true)
                                      @RequestHeader(value = IdempotencyKey.HEADER, required = false) String key,
                                      @RequestBody CommitImportRequest request) {
        IdempotencyKey idempotencyKey = IdempotencyKey.parse(key);
        long version = WebParams.version(request.version(), "/version");
        return ImportResultResponse.of(imports.commit(WeddingId.of(weddingId), importId, idempotencyKey, version,
                request.excludedRows()));
    }

    @DeleteMapping("/{importId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "cancelImport", summary = "Discard a preview (idempotent; 409 once committed)")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.IMPORT_NOT_COMMITTABLE, ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    void cancelImport(@PathVariable UUID weddingId, @PathVariable UUID importId) {
        imports.cancel(WeddingId.of(weddingId), importId);
    }
}
