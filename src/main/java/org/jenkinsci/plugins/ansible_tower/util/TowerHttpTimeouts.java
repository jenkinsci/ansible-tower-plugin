package org.jenkinsci.plugins.ansible_tower.util;

import java.io.Serializable;

/** HTTP timeouts belonging to one Tower operation, expressed in seconds. */
public final class TowerHttpTimeouts implements Serializable {
    private static final long serialVersionUID = 1L;
    public static final int DEFAULT_CONNECT_SECONDS = 10;
    public static final int DEFAULT_CONNECTION_POOL_SECONDS = 10;
    public static final int DEFAULT_READ_SECONDS = 30;
    public static final int MAX_SECONDS = Integer.MAX_VALUE / 1000;
    public static final TowerHttpTimeouts DEFAULTS = new TowerHttpTimeouts(null, null, null);

    private final int connectTimeoutSeconds;
    private final int connectionPoolTimeoutSeconds;
    private final int readTimeoutSeconds;

    public TowerHttpTimeouts(Integer connectTimeoutSeconds, Integer connectionPoolTimeoutSeconds,
            Integer readTimeoutSeconds) {
        this.connectTimeoutSeconds = valueOrDefault("connectTimeoutSeconds", connectTimeoutSeconds, DEFAULT_CONNECT_SECONDS);
        this.connectionPoolTimeoutSeconds = valueOrDefault("connectionPoolTimeoutSeconds", connectionPoolTimeoutSeconds,
            DEFAULT_CONNECTION_POOL_SECONDS);
        this.readTimeoutSeconds = valueOrDefault("readTimeoutSeconds", readTimeoutSeconds, DEFAULT_READ_SECONDS);
    }

    public int getConnectTimeoutSeconds() { return connectTimeoutSeconds; }
    public int getConnectionPoolTimeoutSeconds() { return connectionPoolTimeoutSeconds; }
    public int getReadTimeoutSeconds() { return readTimeoutSeconds; }

    public static Integer validateSeconds(String name, Integer value) {
        if(value != null && (value < 1 || value > MAX_SECONDS)) {
            throw new IllegalArgumentException(name + " must be a whole number between 1 and " + MAX_SECONDS + " seconds");
        }
        return value;
    }

    private static int valueOrDefault(String name, Integer value, int fallback) {
        validateSeconds(name, value);
        return value == null ? fallback : value;
    }
}
