package com.weddingflow.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

/** The enum is the closed catalog of docs/api/PROBLEM_TYPES.md §2: same slugs, same statuses. */
class ProblemTypeTest {

    private static final Path CATALOG = Path.of("..", "docs", "api", "PROBLEM_TYPES.md");

    @Test
    void slugsAndStatusesMatchTheDocumentedCatalog() throws IOException {
        // §2 rows: "| `slug` | 400 | title |" in §2.1/§2.3, "| `slug` | title |" in §2.2 (all 409).
        String text = Files.readString(CATALOG);
        String catalog = text.substring(text.indexOf("## 2. Catalog"), text.indexOf("## 3."));
        Pattern row = Pattern.compile("^\\|\\s*`([a-z-]+)`\\s*\\|\\s*(\\d{3})?", Pattern.MULTILINE);
        Matcher matcher = row.matcher(catalog);
        Set<String> documented = new java.util.HashSet<>();
        while (matcher.find()) {
            documented.add(matcher.group(1) + "=" + (matcher.group(2) == null ? "409" : matcher.group(2)));
        }
        Set<String> implemented = Arrays.stream(ProblemType.values())
                .map(type -> type.slug() + "=" + type.status())
                .collect(Collectors.toSet());

        assertThat(documented).isNotEmpty();
        assertThat(implemented).isEqualTo(documented);
    }

    @Test
    void codeIsTheUpperSnakeSlugAndSlugsResolve() {
        for (ProblemType type : ProblemType.values()) {
            assertThat(type.code()).isEqualTo(type.slug().toUpperCase(java.util.Locale.ROOT).replace('-', '_'));
            assertThat(ProblemType.ofSlug(type.slug())).contains(type);
            assertThat(type.title()).isNotBlank();
        }
        assertThat(ProblemType.ofSlug("nope")).isEmpty();
    }
}
