package com.weddingflow.identity;

/** Resolves the {@link CurrentUser}; 401 {@code unauthenticated} Problem when nobody is signed in. */
public interface CurrentUserProvider {

    CurrentUser current();
}
