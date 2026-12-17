package com.weddingflow.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

/** The enum is exactly the closed table of docs/api/PROBLEM_TYPES.md §5 (G-2). */
class FieldErrorCodeTest {

    private static final Path CATALOG = Path.of("..", "docs", "api", "PROBLEM_TYPES.md");

    @Test
    void codesMatchTheDocumentedTable() throws IOException {
        String text = Files.readString(CATALOG);
        String table = text.substring(text.indexOf("## 5. Field error codes"), text.indexOf("## 6."));
        Matcher row = Pattern.compile("^\\|\\s*`([A-Z_]+)`\\s*\\|", Pattern.MULTILINE).matcher(table);
        Set<String> documented = new LinkedHashSet<>();
        while (row.find()) {
            documented.add(row.group(1));
        }
        assertThat(documented).isNotEmpty();
        assertThat(Arrays.stream(FieldErrorCode.values()).map(Enum::name).collect(Collectors.toSet()))
                .isEqualTo(documented);
    }

    @Test
    void namedErrorsCarryTheCodeOnTopAndInTheItem() {
        DomainProblem problem = FieldErrors.named("/confirmName", FieldErrorCode.CONFIRMATION_MISMATCH, "No.");
        assertThat(problem.type()).isEqualTo(ProblemType.VALIDATION_FAILED);
        assertThat(problem.extensions()).containsEntry("code", "CONFIRMATION_MISMATCH");
        assertThat(problem.extensions().get("errors")).asList().singleElement().isEqualTo(
                java.util.Map.of("pointer", "/confirmName", "code", "CONFIRMATION_MISMATCH", "detail", "No."));
        assertThat(FieldErrors.single("/x", FieldErrorCode.REQUIRED, "R").extensions()).doesNotContainKey("code");
    }
}
