package com.weddingflow.dashboard.internal.app;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.audit.Actor;
import com.weddingflow.audit.AuditAction;
import com.weddingflow.audit.AuditDetails;
import com.weddingflow.audit.AuditEntry;
import com.weddingflow.audit.AuditLog;
import com.weddingflow.audit.TargetRef;
import com.weddingflow.dashboard.internal.domain.GuestCsv;
import com.weddingflow.guest.GuestQueries;
import com.weddingflow.guest.GuestQueries.GuestExportRow;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * {@code exportGuests} (GST-7, PRV-5; API.md §B5, LLD §3.8). {@code EDITOR}+ (D-42) with
 * {@code READ} intent, so it works on every status (D-37). A read-write transaction: the audit
 * entry {@code GUESTS_EXPORTED} is written, and commits, before any byte reaches the client. The
 * file is built in memory (≤ 1,000 guests per wedding, A-03, well under 1 MB) rather than
 * streamed, so a failure can't leave a half-written download.
 */
@Service
public class GuestExportService {

    private final WeddingAccess access;
    private final GuestQueries guests;
    private final AuditLog audit;
    private final Clock clock;

    GuestExportService(WeddingAccess access, GuestQueries guests, AuditLog audit, Clock clock) {
        this.access = access;
        this.guests = guests;
        this.audit = audit;
        this.clock = clock;
    }

    public record GuestExport(String fileName, byte[] content) {
    }

    @RetryOnTransientDbError
    @Transactional
    public GuestExport export(WeddingId wedding) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.READ);
        List<GuestExportRow> rows = guests.exportRows(wedding);
        audit.record(new AuditEntry(Optional.of(wedding), new Actor.User(ctx.userId()), AuditAction.GUESTS_EXPORTED,
                Optional.of(new TargetRef("WEDDING", wedding.value())),
                new AuditDetails(Map.of(), Map.of("guests", rows.size()))));
        LocalDate today = LocalDate.ofInstant(clock.instant(), ctx.zone());
        return new GuestExport("guests-" + today + ".csv", GuestCsv.write(rows));
    }
}
