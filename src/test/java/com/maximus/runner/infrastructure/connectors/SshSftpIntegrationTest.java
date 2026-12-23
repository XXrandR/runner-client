package com.maximus.runner.infrastructure.connectors;

import com.google.gson.JsonObject;
import com.maximus.runner.*;
import com.maximus.runner.application.command.*;
import com.maximus.runner.configuration.connectors.ConnectorConfig;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class SshSftpIntegrationTest {
    @TempDir Path directory;
    @Test void sftpRoundtripAndStrictHostKeyVerification() throws Exception {
        Path remote = Files.createDirectories(directory.resolve("remote"));
        SshServer server = SshServer.setUpDefaultServer(); server.setHost("127.0.0.1"); server.setPort(0);
        SimpleGeneratorHostKeyProvider keys = new SimpleGeneratorHostKeyProvider(directory.resolve("host-key")); keys.setAlgorithm("RSA");
        server.setKeyPairProvider(keys); server.setPasswordAuthenticator((user, password, session) -> user.equals("test") && password.equals("test-password"));
        server.setSubsystemFactories(List.of(new SftpSubsystemFactory.Builder().build())); server.setFileSystemFactory(new VirtualFileSystemFactory(remote));
        server.setCommandFactory((channel, text) -> new EchoCommand()); server.start();
        try {
            Path knownHosts = directory.resolve("known_hosts");
            Files.writeString(knownHosts, "[127.0.0.1]:" + server.getPort() + " " + PublicKeyEntry.toString(keys.loadKeys(null).iterator().next().getPublic()) + "\n");
            JsonObject connections = new JsonObject(), profile = new JsonObject();
            profile.addProperty("kind", "ssh"); profile.addProperty("host", "127.0.0.1"); profile.addProperty("port", server.getPort());
            profile.addProperty("username", "test"); profile.addProperty("password", "test-password"); profile.addProperty("knownHosts", knownHosts.toString());
            connections.add("ssh", profile); JsonObject document = new JsonObject(); document.add("connections", connections); ConnectorConfig config = new ConnectorConfig(document, directory);
            byte[] bytes = "SFTP roundtrip".getBytes(java.nio.charset.StandardCharsets.UTF_8); Files.write(config.workspace().resolve("source.txt"), bytes);
            try (CommandEngine engine = new CommandEngine(ConnectorRegistry.create(config), config)) {
                CompletableFuture<CommandResult> execution = new CompletableFuture<>();
                engine.submit(Command.newBuilder().setCommandId(UUID.randomUUID().toString()).setType("ssh.exec")
                        .setSsh(SshRequest.newBuilder().setConnectionId("ssh").setCommand("echo-test").setStdin("hello SSH")).build(), result -> { if (result.getFinal()) execution.complete(result); });
                var ssh = execution.get(15, TimeUnit.SECONDS);
                assertEquals(CommandResultStatus.SUCCEEDED, ssh.getStatus(), ssh.getError()); assertEquals("hello SSH", ssh.getSsh().getStdout().toStringUtf8());
                var put = run(engine, "sftp.put", SftpRequest.newBuilder().setConnectionId("ssh").setOperation("put").setLocalPath("source.txt").setRemotePath("upload.txt"));
                assertEquals(CommandResultStatus.SUCCEEDED, put.getStatus(), put.getError()); assertArrayEquals(bytes, Files.readAllBytes(remote.resolve("upload.txt")));
                var overwrite = run(engine, "sftp.put", SftpRequest.newBuilder().setConnectionId("ssh").setOperation("put").setLocalPath("source.txt").setRemotePath("upload.txt"));
                assertEquals(CommandResultStatus.FAILED, overwrite.getStatus());
                var get = run(engine, "sftp.get", SftpRequest.newBuilder().setConnectionId("ssh").setOperation("get").setRemotePath("upload.txt").setLocalPath("download.txt"));
                assertEquals(CommandResultStatus.SUCCEEDED, get.getStatus(), get.getError()); assertArrayEquals(bytes, Files.readAllBytes(config.workspace().resolve("download.txt")));
                var list = run(engine, "sftp.list", SftpRequest.newBuilder().setConnectionId("ssh").setOperation("list").setRemotePath("/"));
                assertEquals(CommandResultStatus.SUCCEEDED, list.getStatus(), list.getError()); assertTrue(list.getSftp().getFilesList().stream().anyMatch(file -> file.getName().equals("upload.txt")));
            }
            Files.writeString(knownHosts, "");
            try (CommandEngine engine = new CommandEngine(ConnectorRegistry.create(config), config)) {
                var reject = run(engine, "sftp.list", SftpRequest.newBuilder().setConnectionId("ssh").setOperation("list").setRemotePath("/"));
                assertEquals(CommandResultStatus.FAILED, reject.getStatus());
            }
        } finally { server.stop(true); }
    }
    @Test void remotePathsRejectEscapeAndUsePosixRules() {
        assertEquals("/home/runner/inbox/a.txt", SftpCommandExecutor.remotePath("/home/runner", "inbox/a.txt"));
        assertThrows(IllegalArgumentException.class, () -> SftpCommandExecutor.remotePath("/home/runner", "../../etc/passwd"));
        assertThrows(IllegalArgumentException.class, () -> SftpCommandExecutor.remotePath("/home/runner", "..\\secret"));
    }
    private static CommandResult run(CommandEngine engine, String type, SftpRequest.Builder request) throws Exception {
        CompletableFuture<CommandResult> result = new CompletableFuture<>();
        engine.submit(Command.newBuilder().setCommandId(UUID.randomUUID().toString()).setType(type).setSftp(request).build(), value -> { if (value.getFinal()) result.complete(value); });
        return result.get(15, TimeUnit.SECONDS);
    }
    private static final class EchoCommand implements org.apache.sshd.server.command.Command {
        java.io.InputStream input; java.io.OutputStream output, error; org.apache.sshd.server.ExitCallback exit;
        Thread thread;
        public void setInputStream(java.io.InputStream stream) { input = stream; }
        public void setOutputStream(java.io.OutputStream stream) { output = stream; }
        public void setErrorStream(java.io.OutputStream stream) { error = stream; }
        public void setExitCallback(org.apache.sshd.server.ExitCallback callback) { exit = callback; }
        public void start(org.apache.sshd.server.channel.ChannelSession channel, org.apache.sshd.server.Environment environment) {
            thread = new Thread(() -> { try { output.write(input.readAllBytes()); output.flush(); exit.onExit(0); } catch (Exception exception) { exit.onExit(1); } }, "test-ssh-exec");
            thread.setDaemon(true); thread.start();
        }
        public void destroy(org.apache.sshd.server.channel.ChannelSession channel) { if (thread != null) thread.interrupt(); }
    }
}
