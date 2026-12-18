package com.weddingflow.guest.internal.importing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.weddingflow.guest.internal.importing.ImportCsv.RawRow;
import com.weddingflow.shared.DomainProblem;

class ImportCsvTest {

    @Test
    void readsTheTemplateCaseInsensitivelyAndSkipsBlankLines() {
        List<RawRow> rows = ImportCsv.parse(bytes("\uFEFFHousehold, FIRST_NAME ,tags,rsvp_status\r\n"
                + "\"The Levis, Tel Aviv\",Dana,a;b,ATTENDING\r\n\r\n,,,\r\nThe Cohens,\"Noa \"\"N\"\"\"\r\n"));

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).rowNo()).isEqualTo(1);
        assertThat(rows.get(0).get("household")).isEqualTo("The Levis, Tel Aviv");
        assertThat(rows.get(0).get("tags")).isEqualTo("a;b");
        assertThat(rows.get(0).values()).containsOnlyKeys(ImportCsv.TEMPLATE);
        assertThat(rows.get(0).get("notes")).isNull();
        assertThat(rows.get(1).rowNo()).isEqualTo(2);
        assertThat(rows.get(1).get("first_name")).isEqualTo("Noa \"N\"");
        assertThat(rows.get(1).get("tags")).isNull();
    }

    @Test
    void undoesTheExportFormulaGuardOnly() {
        assertThat(ImportCsv.unguard("'+972501234567")).isEqualTo("+972501234567");
        assertThat(ImportCsv.unguard("'=SUM(A1)")).isEqualTo("=SUM(A1)");
        assertThat(ImportCsv.unguard("'@x")).isEqualTo("@x");
        assertThat(ImportCsv.unguard("'-")).isEqualTo("-");
        assertThat(ImportCsv.unguard("'quoted'")).isEqualTo("'quoted'");
        assertThat(ImportCsv.unguard("'")).isEqualTo("'");
        assertThat(ImportCsv.unguard("=raw")).isEqualTo("=raw");
    }

    @Test
    void acceptsATrailingEmptyHeaderAndExtraOrMissingCells() {
        List<RawRow> rows = ImportCsv.parse(bytes("household,first_name,\nA,B,C,D\nE\n"));
        assertThat(rows).extracting(r -> r.get("household")).containsExactly("A", "E");
        assertThat(rows.get(1).get("first_name")).isNull();
    }

    @Test
    void rejectsFileProblems() {
        assertCode(new byte[] {(byte) 0xFF, 'a'}, "CSV_ENCODING");
        assertCode(bytes(""), "CSV_HEADER");
        assertCode(bytes("household\nA\n"), "CSV_HEADER");
        assertCode(bytes("household,first_name,colour\n"), "CSV_HEADER");
        assertCode(bytes("household,first_name,household\n"), "CSV_HEADER");
        assertCode(bytes("household,first_name\n" + "A,B\n".repeat(ImportCsv.MAX_ROWS + 1)), "CSV_TOO_MANY_ROWS");
        assertThat(ImportCsv.parse(bytes("household,first_name\n" + "A,B\n".repeat(ImportCsv.MAX_ROWS))))
                .hasSize(ImportCsv.MAX_ROWS);
        assertThatThrownBy(() -> ImportCsv.parse(bytes("household,first_name\n\"A,B\n")))
                .isInstanceOfSatisfying(DomainProblem.class, p -> assertThat(p.extensions().toString())
                        .contains("MALFORMED_BODY"));
    }

    private static void assertCode(byte[] file, String code) {
        assertThatThrownBy(() -> ImportCsv.parse(file)).as(code)
                .isInstanceOfSatisfying(DomainProblem.class, p -> assertThat(p.extensions()).containsEntry("code", code));
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
