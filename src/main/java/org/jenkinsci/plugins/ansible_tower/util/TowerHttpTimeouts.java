package org.jenkinsci.plugins.ansible_tower.util;

import java.io.Serializable;
import java.math.BigDecimal;

/** HTTP timeouts belonging to one Tower operation, expressed in seconds. */
public final class TowerHttpTimeouts implements Serializable {
    private static final long serialVersionUID = 1L;
    public static final int DEFAULT_CONNECT_SECONDS = 10;
    public static final int DEFAULT_CONNECTION_POOL_SECONDS = 10;
    public static final int DEFAULT_READ_SECONDS = 30;
    public static final int DEFAULT_REQUEST_SECONDS = 120;
    public static final int MAX_SECONDS = Integer.MAX_VALUE / 1000;
    public static final TowerHttpTimeouts DEFAULTS = new TowerHttpTimeouts(null, null, null);

    private final int connectTimeoutSeconds;
    private final int connectionPoolTimeoutSeconds;
    private final Integer readTimeoutSeconds;
    private final Integer requestTimeoutSeconds;

    public TowerHttpTimeouts(Integer connectTimeoutSeconds, Integer connectionPoolTimeoutSeconds,
            Integer readTimeoutSeconds) {
        this(connectTimeoutSeconds, connectionPoolTimeoutSeconds, readTimeoutSeconds, null);
    }

    public TowerHttpTimeouts(Integer connectTimeoutSeconds, Integer connectionPoolTimeoutSeconds,
            Integer readTimeoutSeconds, Integer requestTimeoutSeconds) {
        this.connectTimeoutSeconds = valueOrDefault("connectTimeoutSeconds", connectTimeoutSeconds, DEFAULT_CONNECT_SECONDS);
        this.connectionPoolTimeoutSeconds = valueOrDefault("connectionPoolTimeoutSeconds", connectionPoolTimeoutSeconds,
            DEFAULT_CONNECTION_POOL_SECONDS);
        this.readTimeoutSeconds = validateSeconds("readTimeoutSeconds", readTimeoutSeconds);
        this.requestTimeoutSeconds = validateSeconds("requestTimeoutSeconds", requestTimeoutSeconds);
    }

    public int getConnectTimeoutSeconds() { return connectTimeoutSeconds; }
    public int getConnectionPoolTimeoutSeconds() { return connectionPoolTimeoutSeconds; }
    public int getReadTimeoutSeconds() { return readTimeoutSeconds == null ? DEFAULT_READ_SECONDS : readTimeoutSeconds; }

    public int getRequestTimeoutSeconds() {
        return requestTimeoutSeconds == null ? Math.max(DEFAULT_REQUEST_SECONDS, getReadTimeoutSeconds()) : requestTimeoutSeconds;
    }

    public TowerHttpTimeouts withRequestTimeoutDefault(Integer installationSeconds) {
        return new TowerHttpTimeouts(connectTimeoutSeconds, connectionPoolTimeoutSeconds, readTimeoutSeconds,
            requestTimeoutSeconds == null ? installationSeconds : requestTimeoutSeconds);
    }

    public TowerHttpTimeouts withReadTimeoutDefault(int installationSeconds) {
        return new TowerHttpTimeouts(connectTimeoutSeconds, connectionPoolTimeoutSeconds,
            readTimeoutSeconds == null ? Integer.valueOf(installationSeconds) : readTimeoutSeconds, requestTimeoutSeconds);
    }

    public static Integer validateSeconds(String name, Object value) {
        if(value == null || value instanceof String && ((String) value).isBlank()) { return null; }
        String message = name + " must be a whole number between 1 and " + MAX_SECONDS + " seconds";
        try {
            int seconds;
            if(value instanceof Number) {
                seconds = new BigDecimal(value.toString()).intValueExact();
            } else if(value instanceof String) {
                seconds = Integer.parseInt(((String) value).trim());
            } else {
                throw new IllegalArgumentException(message);
            }
            if(seconds < 1 || seconds > MAX_SECONDS) { throw new IllegalArgumentException(message); }
            return seconds;
        } catch(ArithmeticException | NumberFormatException invalid) {
            throw new IllegalArgumentException(message, invalid);
        }
    }

    private static int valueOrDefault(String name, Integer value, int fallback) {
        validateSeconds(name, value);
        return value == null ? fallback : value;
    }
}
