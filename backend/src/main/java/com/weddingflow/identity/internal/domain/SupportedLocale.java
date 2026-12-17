package com.weddingflow.identity.internal.domain;

import java.util.Locale;

/** UI languages of the MVP (PRD §6, DATABASE_DESIGN §4.1 {@code app_user.locale}). */
public enum SupportedLocale {
    EN("en"), HE("he");

    private final String tag;

    SupportedLocale(String tag) {
        this.tag = tag;
    }

    public String tag() {
        return tag;
    }

    public Locale toLocale() {
        return Locale.forLanguageTag(tag);
    }

    /**
     * Maps an OIDC {@code locale} claim (BCP 47, e.g. {@code he-IL}) to a supported language;
     * anything unknown or absent is English (D-03: English-first). {@code iw} is the legacy code
     * for Hebrew.
     */
    public static SupportedLocale fromClaim(String claim) {
        if (claim == null || claim.isBlank()) {
            return EN;
        }
        String language = Locale.forLanguageTag(claim.trim().replace('_', '-')).getLanguage();
        return switch (language) {
            case "he", "iw" -> HE;
            default -> EN;
        };
    }

    public static SupportedLocale fromTag(String tag) {
        for (SupportedLocale locale : values()) {
            if (locale.tag.equals(tag)) {
                return locale;
            }
        }
        throw new IllegalArgumentException("unsupported locale");
    }
}
