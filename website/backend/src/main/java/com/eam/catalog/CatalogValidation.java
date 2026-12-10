package com.eam.catalog;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.web.server.ResponseStatusException;

final class CatalogValidation {
    private static final Pattern CODE = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}");
    private static final Pattern REFERENCE = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._:/@-]{0,127}");
    private static final Pattern ID = Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

    enum Kind { TEXT, REFERENCE, ID, ID_LIST, REFERENCES, TEXT_LIST, CHOICE, INTEGER, DECIMAL, DATE, INSTANT,
        CRON, ZONE, CURRENCY }

    record Field(String name, Kind type, boolean required, List<String> values, Integer min, Integer max) {
        void validate(JsonNode value, String path) {
            switch (type) {
                case TEXT -> text(value, path, 2000, false);
                case REFERENCE -> match(value, path, REFERENCE);
                case ID -> match(value, path, ID);
                case ID_LIST -> list(value, path, ID);
                case REFERENCES -> list(value, path, REFERENCE);
                case TEXT_LIST -> list(value, path, null);
                case CHOICE -> {
                    if (!value.isTextual() || !values.contains(value.textValue())) {
                        throw invalid(path + " must be one of " + String.join(", ", values));
                    }
                }
                case INTEGER, DECIMAL -> {
                    if (!value.isNumber() || (type == Kind.INTEGER && !value.isIntegralNumber())
                            || (value.isFloatingPointNumber() && !Double.isFinite(value.doubleValue()))) {
                        throw invalid(path + " must be a " + type.name().toLowerCase());
                    }
                    var number = value.decimalValue();
                    if (number.compareTo(BigDecimal.valueOf(min)) < 0
                            || number.compareTo(BigDecimal.valueOf(max)) > 0) {
                        throw invalid(path + " must be between " + min + " and " + max);
                    }
                }
                case DATE, INSTANT, CRON, ZONE, CURRENCY -> formatted(value, path, type);
            }
        }
    }

    static Field field(String name, Kind type) {
        return new Field(name, type, true, List.of(), null, null);
    }

    static Field optional(String name, Kind type) {
        return new Field(name, type, false, List.of(), null, null);
    }

    static Field choice(String name, String... options) {
        return new Field(name, Kind.CHOICE, true, List.of(options), null, null);
    }

    static Field number(String name, Kind type, int min, int max) {
        return new Field(name, type, true, List.of(), min, max);
    }

    static Field optionalNumber(String name, Kind type, int min, int max) {
        return new Field(name, type, false, List.of(), min, max);
    }

    static void fields(ObjectNode data, List<Field> fields, String path) {
        var allowed = new HashSet<String>();
        for (var field : fields) {
            allowed.add(field.name());
            JsonNode value = data.get(field.name());
            if (value == null) {
                if (field.required()) {
                    throw invalid(path + "." + field.name() + " is required");
                }
            } else {
                field.validate(value, path + "." + field.name());
            }
        }
        keys(data, allowed, path);
    }

    static void keys(ObjectNode data, Set<String> allowed, String path) {
        data.fieldNames().forEachRemaining(key -> {
            if (!allowed.contains(key)) {
                throw invalid("Unknown field " + path + "." + key);
            }
        });
    }

    static ObjectNode object(JsonNode node, String path) {
        if (node instanceof ObjectNode value) {
            return value;
        }
        throw invalid(path + " must be an object");
    }

    static String text(JsonNode node, String path, int max, boolean allowEmpty) {
        if (node == null || !node.isTextual()) {
            throw invalid(path + " must be a string");
        }
        String value = node.textValue().strip();
        if ((!allowEmpty && value.isEmpty()) || value.length() > max || value.indexOf('\0') >= 0) {
            throw invalid("Invalid " + path + " (maximum length " + max + ")");
        }
        return value;
    }

    static String code(JsonNode node) {
        return match(node, "code", CODE);
    }

    static String reference(JsonNode node, String path) {
        return match(node, path, REFERENCE);
    }

    static String id(JsonNode node, String path) {
        return match(node, path, ID);
    }

    private static String match(JsonNode node, String path, Pattern pattern) {
        if (node == null || !node.isTextual() || !pattern.matcher(node.textValue()).matches()) {
            throw invalid("Invalid " + path);
        }
        return node.textValue();
    }

    private static void list(JsonNode node, String path, Pattern itemPattern) {
        if (!node.isArray() || node.size() > 100) {
            throw invalid(path + " must be an array of at most 100 items");
        }
        var seen = new HashSet<String>();
        for (JsonNode item : node) {
            String value = itemPattern == null ? text(item, path, 200, false) : match(item, path, itemPattern);
            if (!seen.add(value)) {
                throw invalid(path + " contains a duplicate item");
            }
        }
    }

    static void nonEmpty(JsonNode data, String field) {
        if (data.path(field).isEmpty()) {
            throw invalid(field + " must contain at least one entry");
        }
    }

    private static void formatted(JsonNode node, String path, Kind kind) {
        String value = text(node, path, 128, false);
        if (!value.equals(node.textValue())) {
            throw invalid("Invalid " + path);
        }
        try {
            switch (kind) {
                case DATE -> LocalDate.parse(value);
                case INSTANT -> Instant.parse(value);
                case CRON -> CronExpression.parse(value);
                case ZONE -> ZoneId.of(value);
                case CURRENCY -> Currency.getInstance(value);
                default -> throw new IllegalArgumentException();
            }
        } catch (DateTimeException | IllegalArgumentException ex) {
            throw invalid("Invalid " + path + " for " + kind.name().toLowerCase());
        }
    }

    static void checkRevision(JsonNode revision, long current, boolean required) {
        if (revision == null && !required) {
            return;
        }
        if (revision == null || !revision.isIntegralNumber() || !revision.canConvertToLong()
                || revision.longValue() < 1) {
            throw invalid("A positive revision is required");
        }
        if (revision.longValue() != current) {
            throw conflict("Record revision has changed");
        }
    }

    static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    static ResponseStatusException missing(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }

    static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private CatalogValidation() {}
}
