package com.weddingflow.shared;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** API.md §A4 string rules. */
class TextInputTest {

    @Test
    void normalizeTrimsFoldsCrLfAndComposesToNfc() {
        assertThat(TextInput.normalize(null)).isNull();
        assertThat(TextInput.normalize("  \t ")).isEmpty();
        assertThat(TextInput.normalize(" e\u0301 ")).isEqualTo("\u00e9");
        assertThat(TextInput.normalize("a\r\nb\r\n")).isEqualTo("a\nb");
        assertThat(TextInput.normalize("\u2003x\u3000")).isEqualTo("x");   // Unicode space separators strip too
    }

    @Test
    void controlCharactersAreForbiddenExceptALineFeedWhereAllowed() {
        assertThat(TextInput.hasForbiddenControlCharacters(null, false)).isFalse();
        assertThat(TextInput.hasForbiddenControlCharacters("plain text, \u05e9\u05dc\u05d5\u05dd", false)).isFalse();
        assertThat(TextInput.hasForbiddenControlCharacters("a\nb", true)).isFalse();
        assertThat(TextInput.hasForbiddenControlCharacters("a\nb", false)).isTrue();
        assertThat(TextInput.hasForbiddenControlCharacters("a\tb", true)).isTrue();
        assertThat(TextInput.hasForbiddenControlCharacters("a\u0000b", true)).isTrue();
        assertThat(TextInput.hasForbiddenControlCharacters("a\u0085b", true)).isTrue();   // C1 (NEL)
        assertThat(TextInput.hasForbiddenControlCharacters("a\u007fb", true)).isTrue();   // DEL
    }
}
