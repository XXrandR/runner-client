package com.maximus.runner.configuration;

/**
 * Immutable runner configuration.
 * The service loader chooses TLS by default. The original CLI keeps its previous transport.
 */
public record RunnerConfig(
        String serverHost,
        int serverPort,
        String credential,
        String key,
        String runnerId,
        String runnerVersion,
        int protocolVersion,
        long initialReconnectDelayMs,
        long maxReconnectDelayMs,
        long fallbackHeartbeatIntervalMs,
        boolean tls
) {

    public RunnerConfig {
        if (serverHost == null || serverHost.isBlank() || serverPort < 1 || serverPort > 65_535) {
            throw new IllegalArgumentException("A valid server host and port are required");
        }
        if (credential == null || credential.isBlank() || runnerId == null || runnerId.isBlank()) {
            throw new IllegalArgumentException("Credential and runner ID are required");
        }
        if (protocolVersion <= 0 || fallbackHeartbeatIntervalMs <= 0) {
            throw new IllegalArgumentException("Protocol version and heartbeat interval must be positive");
        }
        if (initialReconnectDelayMs <= 0 || maxReconnectDelayMs < initialReconnectDelayMs) {
            throw new IllegalArgumentException("Reconnect delays must be positive and max >= initial");
        }
    }

    /** Preserves the constructor used by existing CLI clients and integration tests. */
    public RunnerConfig(String host, int port, String credential, String key, String id,
                        String version, int protocol, long initial, long max, long interval) {
        this(host, port, credential, key, id, version, protocol, initial, max, interval, false);
    }

    @Override
    public String toString() {
        return "RunnerConfig[serverHost=" + serverHost + ", serverPort=" + serverPort
                + ", runnerId=" + runnerId + ", tls=" + tls + "]";
    }

    public static RunnerConfig defaults() {
        return new RunnerConfig(
                "45.55.104.90",
                9090,
                "runner-credential",
                "",
                "runner-1",
                "1.0.0",
                1,
                1_000,
                30_000,
                5_000
        );
    }
}
