package com.weddingflow.platform.web;

import java.lang.annotation.Annotation;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.validation.ConstraintViolation;

import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.exc.InvalidFormatException;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;

/**
 * Maps Bean Validation constraints and Jackson read errors onto the closed field error codes of
 * PROBLEM_TYPES §5 ("never exposed by annotation name"). Used by {@link ProblemDetailsAdvice} and
 * {@link MergePatchReader}.
 */
public final class FieldErrorMapping {

    private static final Set<String> REQUIRED = Set.of("NotNull", "NotBlank", "NotEmpty");
    private static final Set<String> RANGE = Set.of("Min", "Max", "DecimalMin", "DecimalMax", "Positive",
            "PositiveOrZero", "Negative", "NegativeOrZero", "Range");

    private FieldErrorMapping() {
    }

    /** A constraint's code, given the annotation's simple name and the rejected value. */
    public static FieldErrorCode ofConstraint(String constraint, Object rejected, Map<String, Object> attributes) {
        if (REQUIRED.contains(constraint)) {
            return FieldErrorCode.REQUIRED;
        }
        if (RANGE.contains(constraint)) {
            return FieldErrorCode.OUT_OF_RANGE;
        }
        if ("Email".equals(constraint)) {
            return FieldErrorCode.INVALID_EMAIL;
        }
        if ("Size".equals(constraint) || "Length".equals(constraint)) {
            int min = attributes.get("min") instanceof Integer i ? i : 0;
            if (rejected instanceof Collection<?> || rejected instanceof Object[]) {
                int size = rejected instanceof Collection<?> c ? c.size() : ((Object[]) rejected).length;
                return size < min ? FieldErrorCode.TOO_FEW_ITEMS : FieldErrorCode.TOO_MANY_ITEMS;
            }
            int length = rejected instanceof CharSequence text ? text.length() : 0;
            return length < min ? FieldErrorCode.TOO_SHORT : FieldErrorCode.TOO_LONG;
        }
        return FieldErrorCode.INVALID_FORMAT;
    }

    public static Map<String, Object> item(ConstraintViolation<?> violation) {
        Annotation annotation = violation.getConstraintDescriptor().getAnnotation();
        return FieldErrors.item("/" + violation.getPropertyPath().toString().replace('.', '/'),
                ofConstraint(annotation.annotationType().getSimpleName(), violation.getInvalidValue(),
                        violation.getConstraintDescriptor().getAttributes()),
                "Invalid value.");
    }

    /** The {@code errors[]} item for an unreadable body; the Jackson message never reaches the client. */
    public static Map<String, Object> item(JacksonException e) {
        if (e instanceof UnrecognizedPropertyException unknown) {
            String pointer = pointer(unknown);
            return FieldErrors.item(pointer.isEmpty() ? "/" + unknown.getPropertyName() : pointer,
                    FieldErrorCode.UNKNOWN_PROPERTY, "Unknown property.");
        }
        if (e instanceof InvalidFormatException format && format.getTargetType() != null
                && format.getTargetType().isEnum()) {
            return FieldErrors.item(pointer(format), FieldErrorCode.UNKNOWN_VALUE, "Not an allowed value.");
        }
        if (e instanceof DatabindException bind && !(e instanceof StreamReadException)) {
            return FieldErrors.item(pointer(bind), FieldErrorCode.INVALID_FORMAT, "Invalid value.");
        }
        return FieldErrors.item("", FieldErrorCode.MALFORMED_BODY, "The body is not valid JSON.");
    }

    public static List<Map<String, Object>> items(JacksonException e) {
        return List.of(item(e));
    }

    /** RFC 6901 pointer of the failing property ({@code ""} for the whole body). */
    static String pointer(DatabindException e) {
        StringBuilder pointer = new StringBuilder();
        e.getPath().forEach(reference -> {
            pointer.append('/');
            String name = reference.getPropertyName();
            pointer.append(name != null ? name.replace("~", "~0").replace("/", "~1") : reference.getIndex());
        });
        return pointer.toString();
    }
}
