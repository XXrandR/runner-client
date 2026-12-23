package com.maximus.runner.configuration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class RunnerServiceConfigLoaderTest {
    @TempDir Path root;
    private Path config;
    private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);
    private static final String UUID_VALUE = UUID.randomUUID().toString();

    @BeforeEach void prepare() throws Exception {
        Path folder = Files.createDirectory(root.resolve("Carpeta con espacios"));
        config = folder.resolve("runner.properties");
        Files.writeString(config, "host=api.example.org\nport=9090\nrunner-id=" + UUID_VALUE
                + "\ncredential-file=credential.txt\nkey-file=hmac.key\n");
        Files.writeString(folder.resolve("credential.txt"), "token-only-for-tests");
        Files.writeString(folder.resolve("hmac.key"), KEY);
    }

    @Test void serviceWithNoConsoleUsesTlsAndPathsRelativeToConfig() {
        RunnerConfig value = RunnerServiceConfigLoader.load(new String[]{"--service", "--config=" + config, "--check-config"});
        assertTrue(value.tls());
        assertEquals("api.example.org", value.serverHost());
        assertEquals(UUID_VALUE, value.runnerId());
        assertEquals("token-only-for-tests", value.credential());
        assertFalse(value.toString().contains(value.credential()));
        assertFalse(value.toString().contains(KEY));
    }

    @Test void readsWindowsInstallerUnicodeFiles() throws Exception {
        for (String name : new String[]{"runner.properties", "credential.txt", "hmac.key"}) {
            Path file = config.resolveSibling(name);
            Files.writeString(file, "\uFEFF" + Files.readString(file), StandardCharsets.UTF_16LE);
        }
        assertEquals(KEY, RunnerServiceConfigLoader.load(new String[]{"--service", "--config", config.toString()}).key());
    }

    @Test void localEndpointMayUsePlaintext() throws Exception {
        Files.writeString(config, Files.readString(config).replace("api.example.org", "127.0.0.1") + "tls=false\n");
        assertFalse(RunnerServiceConfigLoader.load(config).tls());
    }

    @ParameterizedTest
    @ValueSource(strings={"tls=false", "tls=off", "runner-id=wrong", "port=70000", "port=-5",
            "host=https://invalid", "unknown=setting", "key-file=missing", "credential-file=missing",
            "heartbeat-interval-ms=0", "protocol-version=0", "reconnect-max-ms=1"})
    void invalidSettingsFailWithoutPrompting(String override) throws Exception {
        Files.writeString(config, Files.readString(config) + override + "\n");
        assertThrows(IllegalArgumentException.class, () -> RunnerServiceConfigLoader.load(config));
    }

    @ParameterizedTest
    @ValueSource(strings={"", "bad!value", "AAAA", "first\nsecond"})
    void invalidKeysAreRejected(String key) throws Exception {
        Files.writeString(config.resolveSibling("hmac.key"), key);
        assertThrows(IllegalArgumentException.class, () -> RunnerServiceConfigLoader.load(config));
    }

    @Test void invalidCliDoesNotFallBackToInteractiveMode() {
        assertTrue(RunnerServiceConfigLoader.isRequested(new String[]{"--service"}));
        assertFalse(RunnerServiceConfigLoader.isRequested(new String[]{"--host=localhost", "--port=9090"}));
        assertThrows(IllegalArgumentException.class, () -> RunnerServiceConfigLoader.load(new String[]{"--service"}));
        assertThrows(IllegalArgumentException.class, () -> RunnerServiceConfigLoader.load(new String[]{
                "--service", "--service", "--config=" + config}));
        assertThrows(IllegalArgumentException.class, () -> RunnerServiceConfigLoader.load(new String[]{
                "--service", "--key=forbidden", "--config=" + config}));
    }
}
