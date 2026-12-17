package com.weddingflow.identity.internal.domain;

/**
 * The personal workspace every user gets at first login (IAM-3, D-01, D-04). Its name is fixed
 * rather than derived from the user's name, so no extra copy of PII is stored and nothing goes
 * stale when the name changes in Keycloak.
 */
public final class PersonalWorkspace {

    public static final String NAME = "Personal workspace";

    private PersonalWorkspace() {
    }
}
