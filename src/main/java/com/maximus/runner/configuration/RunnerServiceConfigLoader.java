package com.maximus.runner.configuration;

import com.maximus.runner.security.RunnerHmacSigner;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

/**
 * Loads a headless service configuration without a console or a desktop keyring.
 * Relative secret paths are resolved against the configuration file directory.
 */
public final class RunnerServiceConfigLoader {

    private static final Set<String> ALLOWED_PROPERTIES = Set.of(
            "host", "port", "tls", "runner-id", "credential-file", "key-file",
            "runner-version", "protocol-version", "reconnect-initial-ms",
            "reconnect-max-ms", "heartbeat-interval-ms");
    private static final long MAX_CONFIG_BYTES = 16_384;
    private static final long MAX_SECRET_BYTES = 8_192;

    private RunnerServiceConfigLoader() {
    }

    public static boolean isRequested(String[] args) {
        if (args == null) {
            return false;
        }
        for (String arg : args) {
            if ("--service".equals(arg) || "--check-config".equals(arg)
                    || arg.startsWith("--service=") || arg.startsWith("--check-config=")
                    || "--config".equals(arg) || arg.startsWith("--config=")) {
                return true;
            }
        }
        return false;
    }

    public static RunnerConfig load(String[] args) {
        boolean service = false;
        String configFile = null;
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            String name = arg.contains("=") ? arg.substring(0, arg.indexOf('=')) : arg;
            if (!seen.add(name)) {
                throw new IllegalArgumentException("Repeated service argument: " + name);
            }
            switch (name) {
                case "--service" -> {
                    if (!arg.equals(name)) {
                        throw new IllegalArgumentException("--service does not take a value");
                    }
                    service = true;
                }
                case "--check-config" -> {
                    if (!arg.equals(name)) {
                        throw new IllegalArgumentException("--check-config does not take a value");
                    }
                }
                case "--config" -> {
                    if (arg.startsWith("--config=")) {
                        configFile = arg.substring("--config=".length());
                    } else if (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                        configFile = args[++i];
                    } else {
                        throw new IllegalArgumentException("Missing file path for --config");
                    }
                }
                default -> throw new IllegalArgumentException("Unsupported service argument; use --service --config=FILE [--check-config]");
            }
        }
        if (!service || configFile == null || configFile.isBlank()) {
            throw new IllegalArgumentException("Service mode requires --service --config=FILE");
        }
        return load(Path.of(configFile));
    }

    public static RunnerConfig load(Path file) {
        Path absoluteFile = file.toAbsolutePath().normalize();
        Properties properties = new Properties();
        try {
            properties.load(new StringReader(readText(absoluteFile, MAX_CONFIG_BYTES)));
        } catch (IOException exception) {
            throw new IllegalArgumentException("Cannot read service configuration: " + absoluteFile, exception);
        }
        for (String name : properties.stringPropertyNames()) {
            if (!ALLOWED_PROPERTIES.contains(name)) {
                throw new IllegalArgumentException("Unknown service property: " + name);
            }
        }

        RunnerConfig defaults = RunnerConfig.defaults();
        String runnerId = required(properties, "runner-id");
        try {
            if (!UUID.fromString(runnerId).toString().equalsIgnoreCase(runnerId)) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("runner-id must be a UUID provisioned in ExternosAPI");
        }
        String host = required(properties, "host");
        if (!host.matches("[a-zA-Z0-9._:-]+") || host.length() > 253) {
            throw new IllegalArgumentException("Provide the server name without scheme, port or path");
        }
        boolean tls = switch (value(properties, "tls", "true")) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("tls must be true or false");
        };
        if (!tls && !host.equals("127.0.0.1") && !host.equals("::1")) {
            throw new IllegalArgumentException("Service mode requires TLS outside loopback");
        }
        String credential = readSecret(absoluteFile, required(properties, "credential-file"));
        String key = readSecret(absoluteFile, required(properties, "key-file"));
        RunnerHmacSigner.validateSecretKey(key);

        return new RunnerConfig(
                host,
                intValue(properties, "port", null),
                credential,
                key,
                runnerId,
                value(properties, "runner-version", defaults.runnerVersion()),
                intValue(properties, "protocol-version", defaults.protocolVersion()),
                longValue(properties, "reconnect-initial-ms", defaults.initialReconnectDelayMs()),
                longValue(properties, "reconnect-max-ms", defaults.maxReconnectDelayMs()),
                longValue(properties, "heartbeat-interval-ms", defaults.fallbackHeartbeatIntervalMs()),
                tls
        );
    }

    private static String readSecret(Path configFile, String location) {
        Path path = Path.of(location);
        if (!path.isAbsolute()) {
            path = configFile.getParent().resolve(path);
        }
        path = path.toAbsolutePath().normalize();
        try {
            String secret = readText(path, MAX_SECRET_BYTES).strip();
            if (secret.isEmpty() || secret.contains("\n") || secret.contains("\r")) {
                throw new IllegalArgumentException("Secret file must contain one non-empty line: " + path);
            }
            return secret;
        } catch (IOException exception) {
            throw new IllegalArgumentException("Cannot read secret file: " + path, exception);
        }
    }

    // NSIS writes Unicode with a BOM. Hand-written configurations normally use UTF-8.
    private static String readText(Path path, long maxBytes) throws IOException {
        if (!Files.isRegularFile(path) || Files.size(path) > maxBytes) {
            throw new IllegalArgumentException("Expected a regular file of at most " + maxBytes + " bytes: " + path);
        }
        try (var stream = Files.newInputStream(path)) {
            boolean utf16 = stream.read() == 0xff && stream.read() == 0xfe;
            String text = Files.readString(path, utf16 ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_8);
            return text.startsWith("\uFEFF") ? text.substring(1) : text;
        }
    }

    private static String required(Properties properties, String name) {
        String value = properties.getProperty(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing service property: " + name);
        }
        return value.strip();
    }

    private static String value(Properties properties, String name, String defaultValue) {
        String value = properties.getProperty(name);
        return value == null ? defaultValue : required(properties, name);
    }

    private static int intValue(Properties properties, String name, Integer defaultValue) {
        String value = defaultValue == null ? required(properties, name)
                : value(properties, name, defaultValue.toString());
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Service property must be an integer: " + name);
        }
    }

    private static long longValue(Properties properties, String name, long defaultValue) {
        try {
            return Long.parseLong(value(properties, name, Long.toString(defaultValue)));
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Service property must be an integer: " + name);
        }
    }
}
