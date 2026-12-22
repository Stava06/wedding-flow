package com.weddingflow.platform.web;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The authorization matrix of THREAT_MODEL §5, read from the document (one source of truth, AT-08). */
final class AuthorizationMatrix {

    private static final Path THREAT_MODEL = Path.of("..", "docs", "security", "THREAT_MODEL.md");
    private static final List<String> COLUMNS = List.of("OWNER", "EDITOR", "VIEWER", "Non-member", "Guest token",
            "Anonymous");
    private static final Pattern OPERATION_ID = Pattern.compile("`(\\w+)`");

    private AuthorizationMatrix() {
    }

    /** The operationIds whose cell in {@code column} is exactly {@code value}. */
    static Set<String> operationsWhere(String column, String value) {
        int index = COLUMNS.indexOf(column) + 1;
        if (index == 0) {
            throw new IllegalArgumentException(column);
        }
        Set<String> operations = new TreeSet<>();
        for (String row : matrixRows()) {
            String[] cells = row.split("\\|", -1);
            // "| first | OWNER | … | Anonymous |" splits into an empty cell, 7 cells and an empty cell.
            if (cells.length < COLUMNS.size() + 3 || !cells[index + 1].strip().equals(value)) {
                continue;
            }
            Matcher matcher = OPERATION_ID.matcher(cells[1]);
            while (matcher.find()) {
                operations.add(matcher.group(1));
            }
        }
        return operations;
    }

    private static List<String> matrixRows() {
        try {
            String document = Files.readString(THREAT_MODEL);
            String matrix = document.substring(document.indexOf("## 5."), document.indexOf("## 6."));
            return matrix.lines().filter(line -> line.startsWith("| ")).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
