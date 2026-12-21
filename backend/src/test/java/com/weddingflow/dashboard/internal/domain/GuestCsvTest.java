package com.weddingflow.dashboard.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.Closeness;
import com.weddingflow.guest.GuestSide;
import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.guest.GuestQueries.GuestExportRow;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;

/** GST-7 export format (API.md §B5) and CSV-injection neutralization (LLD §3.8). */
class GuestCsvTest {

    @Test
    void formulaCellsArePrefixedWithAnApostrophe() {
        for (String formula : List.of("=1+1", "+972501234567", "-2", "@SUM(A1)", "\tx", "\rx")) {
            assertThat(GuestCsv.cell(formula)).isEqualTo("'" + formula);
        }
        assertThat(GuestCsv.cell("Dana")).isEqualTo("Dana");
        assertThat(GuestCsv.cell("a=b")).isEqualTo("a=b");
        assertThat(GuestCsv.cell("")).isEmpty();
        assertThat(GuestCsv.cell(null)).isEmpty();
    }

    @Test
    void writesTheTemplateColumnsWithABomAndQuotesWhereNeeded() {
        GuestExportRow infant = new GuestExportRow(GuestId.of(UUID.randomUUID()), HouseholdId.of(UUID.randomUUID()),
                "Levi, family", "=cmd", Optional.of("Levi"), AgeGroup.INFANT, false, Optional.empty(),
                Optional.of("+972501234567"), List.of("Family", "VIP"), Optional.of("levi@example.test"),
                Optional.empty(), 2, Optional.of("line one\nline \"two\""), GuestOrigin.IMPORT, 0, Optional.empty());
        GuestExportRow adult = new GuestExportRow(GuestId.of(UUID.randomUUID()), HouseholdId.of(UUID.randomUUID()),
                "שלום", "Noa", Optional.empty(), AgeGroup.ADULT, true, Optional.empty(), Optional.empty(), List.of(),
                Optional.empty(), Optional.empty(), 0, Optional.empty(), GuestOrigin.PLUS_ONE, 0, Optional.of("=Dana Levi"),
                Optional.of(GuestSide.BOTH), Optional.of("=Army"), Optional.of(Closeness.EXTENDED));

        String csv = new String(GuestCsv.write(List.of(infant, adult)), StandardCharsets.UTF_8);

        assertThat(csv).startsWith("\uFEFFhousehold,first_name,last_name,age_group,needs_seat,email,phone,tags,"
                + "household_email,household_phone,plus_one_allowance,notes,side,relation,closeness,rsvp_status,meal,"
                + "dietary_notes,table,"
                + "origin,guest_plus_one_allowance,brought_by\r\n");
        assertThat(csv).contains("\"Levi, family\",'=cmd,Levi,INFANT,false,,'+972501234567,Family;VIP,"
                + "levi@example.test,,2,\"line one\nline \"\"two\"\"\",,,,NO_ANSWER,,,,IMPORT,0,\r\n");
        // D-116: side and closeness are codes; a relation type's name is guarded like any free text.
        assertThat(csv).endsWith("שלום,Noa,,ADULT,,,,,,,0,,BOTH,'=Army,EXTENDED,NO_ANSWER,,,,PLUS_ONE,0,'=Dana Levi\r\n");
    }
}
