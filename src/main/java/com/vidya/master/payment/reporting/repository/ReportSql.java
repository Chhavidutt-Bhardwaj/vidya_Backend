package com.vidya.master.payment.reporting.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Builds the read-only native queries of the payment reports. Every value from a filter is a bound parameter; the SQL text
 * itself is made only of fixed fragments chosen by the code (never of request text). A parameter is bound only when the
 * finished SQL uses it, so optional filters simply leave their fragment out.
 */
public final class ReportSql {

    private final Map<String, Object> params = new LinkedHashMap<>();

    /** Adds a parameter and returns its placeholder ({@code :name}). */
    String param(String name, Object value) {
        params.put(name, value instanceof Instant i ? Timestamp.from(i) : value);
        return ":" + name;
    }

    /**
     * Condition that {@code column} falls in [from, to): "TRUE" without bounds. {@code from} and {@code to} are the
     * parameters {@code :fromTs} / {@code :toTs}.
     */
    String range(String column, Instant from, Instant to) {
        StringBuilder sb = new StringBuilder("(TRUE");
        if (from != null) {
            sb.append(" AND ").append(column).append(" >= ").append(param("fromTs", from));
        }
        if (to != null) {
            sb.append(" AND ").append(column).append(" < ").append(param("toTs", to));
        }
        return sb.append(')').toString();
    }

    @SuppressWarnings("unchecked")
    List<Object[]> rows(EntityManager em, String sql) {
        return bind(em.createNativeQuery(sql), sql).getResultList();
    }

    long count(EntityManager em, String sql) {
        Object value = bind(em.createNativeQuery(sql), sql).getSingleResult();
        return value == null ? 0 : ((Number) value).longValue();
    }

    private Query bind(Query query, String sql) {
        params.forEach((name, value) -> {
            if (Pattern.compile(":" + name + "\\b").matcher(sql).find()) {
                query.setParameter(name, value);
            }
        });
        return query;
    }

    // ------------------------------------------------------------------ result conversion

    static long lng(Object value) {
        return value == null ? 0 : ((Number) value).longValue();
    }

    static BigDecimal dec(Object value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        return value instanceof BigDecimal b ? b : new BigDecimal(value.toString());
    }

    static BigDecimal decOrNull(Object value) {
        return value == null ? null : dec(value);
    }

    static boolean bool(Object value) {
        return value instanceof Boolean b ? b : value != null && "true".equalsIgnoreCase(value.toString());
    }

    static String str(Object value) {
        return value == null ? null : value.toString();
    }

    static UUID uuid(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof UUID u ? u : UUID.fromString(value.toString());
    }

    static Instant instant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant i) {
            return i;
        }
        if (value instanceof Timestamp t) {
            return t.toInstant();
        }
        if (value instanceof OffsetDateTime o) {
            return o.toInstant();
        }
        if (value instanceof ZonedDateTime z) {
            return z.toInstant();
        }
        if (value instanceof LocalDateTime l) {
            return l.toInstant(ZoneOffset.UTC);
        }
        if (value instanceof java.util.Date d) {
            return d.toInstant();
        }
        throw new IllegalStateException("Unexpected timestamp type " + value.getClass().getName());
    }

    public static <E extends Enum<E>> E enumOf(Class<E> type, Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.toString());
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }
}
