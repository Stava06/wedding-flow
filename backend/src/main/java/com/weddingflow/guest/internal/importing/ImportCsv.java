package com.weddingflow.guest.internal.importing;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import de.siegmar.fastcsv.reader.CsvParseException;
import de.siegmar.fastcsv.reader.CsvReader;
import de.siegmar.fastcsv.reader.CsvRecord;
import de.siegmar.fastcsv.reader.FieldMismatchStrategy;

import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;

/**
 * Reads an uploaded guest CSV (API.md §B5, GST-5): strict UTF-8 (a byte-order mark is stripped),
 * comma delimiter, RFC 4180 quoting (FastCSV, D-49), a required header row whose names are
 * case-insensitive, at most {@value #MAX_ROWS} data rows. Empty lines are skipped. File-level
 * problems are 400 {@code validation-failed} at {@code /file} with the top-level {@code code}
 * {@code CSV_ENCODING}, {@code CSV_HEADER} or {@code CSV_TOO_MANY_ROWS} (PROBLEM_TYPES §5); a
 * file FastCSV can't parse (an unclosed quote, characters after a closing quote, or a row with
 * more than FastCSV's default 16,384 fields) is {@code MALFORMED_BODY}. A NUL character anywhere
 * is {@code CSV_ENCODING}. Row-level problems are
 * left to {@link ImportRowValidator}.
 */
public final class ImportCsv {

    public static final int MAX_ROWS = 2000;
    /** API.md §B5: the request limit; Spring's multipart limit (1 MB) normally rejects bigger files first. */
    public static final int MAX_BYTES = 1024 * 1024;

    /** The import template, in export order (API.md §B5). */
    public static final List<String> TEMPLATE = List.of("household", "first_name", "last_name", "age_group",
            "needs_seat", "email", "phone", "tags", "household_email", "household_phone", "plus_one_allowance",
            "notes", "side", "relation", "closeness");
    /** The export's read-only columns: accepted in a header so an export can be re-imported, and ignored. */
    public static final Set<String> EXPORT_ONLY = Set.of("rsvp_status", "meal", "dietary_notes", "table", "origin",
            "guest_plus_one_allowance", "brought_by");
    /** D-112: {@code household} is optional; a row without one becomes a solo guest. */
    public static final Set<String> REQUIRED = Set.of("first_name");

    private static final String POINTER = "/file";
    private static final char BOM = '\uFEFF';

    private ImportCsv() {
    }

    /** One data row: its 1-based number and the template columns' raw values ({@code null} when empty or absent). */
    public record RawRow(int rowNo, Map<String, String> values) {

        public RawRow {
            values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }

        public String get(String column) {
            return values.get(column);
        }
    }

    public static List<RawRow> parse(byte[] file) {
        String text = decode(file);
        if (!text.isEmpty() && text.charAt(0) == BOM) {
            text = text.substring(1);
        }
        CsvReader<CsvRecord> reader = CsvReader.builder()
                .skipEmptyLines(true)
                .extraFieldStrategy(FieldMismatchStrategy.IGNORE)
                .missingFieldStrategy(FieldMismatchStrategy.IGNORE)
                .allowUnclosedQuote(false)   // FastCSV 4 accepts one at the end of input by default
                .ofCsvRecord(text);
        try (reader) {
            Map<Integer, String> columns = null;
            List<RawRow> rows = new ArrayList<>();
            for (CsvRecord record : reader) {
                if (columns == null) {
                    columns = header(record.getFields());
                    continue;
                }
                if (isBlank(record.getFields())) {
                    continue;
                }
                if (rows.size() == MAX_ROWS) {
                    throw FieldErrors.named(POINTER, FieldErrorCode.CSV_TOO_MANY_ROWS,
                            "The file has more than " + MAX_ROWS + " rows.");
                }
                rows.add(row(rows.size() + 1, record.getFields(), columns));
            }
            if (columns == null) {
                throw FieldErrors.named(POINTER, FieldErrorCode.CSV_HEADER, "The file has no header row.");
            }
            return rows;
        } catch (CsvParseException e) {
            throw FieldErrors.single(POINTER, FieldErrorCode.MALFORMED_BODY, "The file isn't valid CSV.");
        } catch (DomainProblem e) {
            throw e;
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);   // reading from a String doesn't fail
        }
    }

    /**
     * Undoes the export's CSV-injection guard (LLD §3.8): a leading {@code '} before {@code =},
     * {@code +}, {@code -}, {@code @}, TAB or CR is dropped, so an exported {@code '+972…} phone
     * number imports as {@code +972…}. Anything else is kept verbatim.
     */
    static String unguard(String cell) {
        if (cell.length() >= 2 && cell.charAt(0) == '\'') {
            char next = cell.charAt(1);
            if (next == '=' || next == '+' || next == '-' || next == '@' || next == '\t' || next == '\r') {
                return cell.substring(1);
            }
        }
        return cell;
    }

    private static String decode(byte[] file) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(file))
                    .toString();
        } catch (CharacterCodingException e) {
            throw FieldErrors.named(POINTER, FieldErrorCode.CSV_ENCODING, "The file isn't valid UTF-8.");
        }
        // U+0000 is valid UTF-8 but no text: PostgreSQL can't store it (text or jsonb), and no
        // spreadsheet writes it into a cell on purpose. The whole file is refused (TM-T9); other
        // control characters are reported per cell as INVALID_CHARACTERS by the row validator.
        if (text.indexOf('\u0000') >= 0) {
            throw FieldErrors.named(POINTER, FieldErrorCode.CSV_ENCODING, "The file contains a NUL character.");
        }
        return text;
    }

    /** Column index → template column; export-only columns map to {@code null} (ignored). */
    private static Map<Integer, String> header(List<String> names) {
        Map<Integer, String> columns = new HashMap<>();
        Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i).strip().toLowerCase(Locale.ROOT);
            if (name.isEmpty() && i == names.size() - 1 && i > 0) {
                continue;   // a trailing delimiter some spreadsheet programs add
            }
            if (!seen.add(name)) {
                throw headerProblem("The column '" + safe(name) + "' appears twice.");
            }
            if (TEMPLATE.contains(name)) {
                columns.put(i, name);
            } else if (!EXPORT_ONLY.contains(name)) {
                throw headerProblem("Unknown column '" + safe(name) + "'.");
            }
        }
        for (String required : REQUIRED) {
            if (!columns.containsValue(required)) {
                throw headerProblem("The required column '" + required + "' is missing.");
            }
        }
        return columns;
    }

    private static RawRow row(int rowNo, List<String> fields, Map<Integer, String> columns) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String column : TEMPLATE) {
            values.put(column, null);
        }
        columns.forEach((index, column) -> {
            if (index < fields.size()) {
                String cell = unguard(fields.get(index));
                values.put(column, cell.isEmpty() ? null : cell);
            }
        });
        return new RawRow(rowNo, values);
    }

    private static boolean isBlank(List<String> fields) {
        return fields.stream().allMatch(String::isBlank);
    }

    private static DomainProblem headerProblem(String detail) {
        return FieldErrors.named(POINTER, FieldErrorCode.CSV_HEADER, detail);
    }

    /** A header name in a detail: it comes from the client, so it's cut short and kept to safe characters. */
    private static String safe(String name) {
        String cut = name.length() > 40 ? name.substring(0, 40) : name;
        return cut.replaceAll("[^\\p{L}\\p{N} _.-]", "?");
    }
}
