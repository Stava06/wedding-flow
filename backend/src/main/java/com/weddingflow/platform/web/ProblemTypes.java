package com.weddingflow.platform.web;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import com.weddingflow.shared.ProblemType;

/**
 * The Problem types an operation can return (API.md §C1). The OpenAPI customizer turns it into
 * the {@code x-problem-types} vendor extension and one {@code application/problem+json} response
 * per status. Being an enum, every entry is in the PROBLEM_TYPES catalog by construction.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ProblemTypes {

    ProblemType[] value();
}
