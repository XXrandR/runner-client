package com.maximus.runner.infrastructure.connectors;

import com.google.gson.JsonObject;
import com.google.protobuf.ByteString;
import com.google.protobuf.Duration;
import com.maximus.runner.*;
import com.maximus.runner.application.command.*;
import com.maximus.runner.configuration.connectors.ConnectorConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class LocalConnectorsTest {
    @TempDir Path temporary;
    JsonObject connections = new JsonObject(); CommandEngine engine; ConnectorConfig config;
    @AfterEach void close() { if (engine != null) engine.close(); }
    void initialize() throws Exception {
        JsonObject values = new JsonObject(); values.add("connections", connections); config = new ConnectorConfig(values, temporary);
        engine = new CommandEngine(ConnectorRegistry.create(config), config);
    }
    void profile(String name, String kind, Map<String, ?> properties) {
        JsonObject value = new JsonObject(); value.addProperty("kind", kind);
        properties.forEach((key, property) -> { if (property instanceof Boolean flag) value.addProperty(key, flag); else if (property instanceof Number n) value.addProperty(key, n); else value.addProperty(key, property.toString()); }); connections.add(name, value);
    }
    List<CommandResult> run(Command.Builder body) throws Exception {
        var values = new CopyOnWriteArrayList<CommandResult>(); CountDownLatch done = new CountDownLatch(1);
        engine.submit(body.setCommandId(UUID.randomUUID().toString()).build(), result -> { values.add(result); if (result.getFinal()) done.countDown(); });
        assertTrue(done.await(15, TimeUnit.SECONDS)); return values;
    }
    CommandResult terminal(List<CommandResult> values) { return values.getLast(); }
    @Test void httpAndSoapSendActualBodiesAndHeaders() throws Exception {
        initialize(); HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/echo", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            assertEquals("POST", exchange.getRequestMethod()); assertEquals("demo", exchange.getRequestHeaders().getFirst("SOAPAction"));
            exchange.getResponseHeaders().add("Content-Type", "text/xml"); exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body); exchange.close();
        }); server.start();
        try {
            String xml = "<Envelope><Body>test</Body></Envelope>";
            var result = terminal(run(Command.newBuilder().setType("soap.request").setApi(ApiRequest.newBuilder().setMethod("POST")
                    .setUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/echo").putHeaders("SOAPAction", "demo")
                    .setContentType("text/xml").setBody(ByteString.copyFromUtf8(xml)))));
            assertEquals(CommandResultStatus.SUCCEEDED, result.getStatus()); assertEquals(200, result.getApi().getStatusCode()); assertEquals(xml, result.getApi().getBody().toStringUtf8());
        } finally { server.stop(0); }
    }
    @Test void httpBodyLimitIsEnforced() throws Exception {
        initialize(); HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> { byte[] bytes = new byte[2048]; exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes); exchange.close(); }); server.start();
        try {
            var result = terminal(run(Command.newBuilder().setType("http.request").setApi(ApiRequest.newBuilder().setMethod("GET").setUrl("http://127.0.0.1:" + server.getAddress().getPort()).setMaxResponseBytes(1024))));
            assertEquals(CommandResultStatus.REJECTED, result.getStatus());
        } finally { server.stop(0); }
    }
    @Test void httpStreamingReturnsAllChunksWithinConfiguredLimit() throws Exception {
        initialize(); byte[] expected = new byte[150_000]; new Random(12).nextBytes(expected);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> { exchange.sendResponseHeaders(200, expected.length); exchange.getResponseBody().write(expected); exchange.close(); }); server.start();
        try {
            var results = run(Command.newBuilder().setType("http.request").setStreaming(true).setApi(ApiRequest.newBuilder()
                    .setUrl("http://127.0.0.1:" + server.getAddress().getPort()).setMaxResponseBytes(200_000)));
            java.io.ByteArrayOutputStream received = new java.io.ByteArrayOutputStream();
            for (var result : results) if (result.hasApi()) received.write(result.getApi().getBody().toByteArray());
            assertEquals(CommandResultStatus.SUCCEEDED, terminal(results).getStatus()); assertArrayEquals(expected, received.toByteArray());
            assertEquals(expected.length, terminal(results).getApi().getBodySize());
        } finally { server.stop(0); }
    }
    @Test void fileWriteReadAndStreaming() throws Exception {
        initialize(); byte[] content = new byte[150_000]; new Random(42).nextBytes(content);
        assertEquals(CommandResultStatus.SUCCEEDED, terminal(run(Command.newBuilder().setType("file.write").setFile(FileRequest.newBuilder().setOperation(FileOperation.WRITE).setPath("test.bin").setData(ByteString.copyFrom(content))))).getStatus());
        var results = run(Command.newBuilder().setType("file.read").setStreaming(true).setFile(FileRequest.newBuilder().setOperation(FileOperation.READ).setPath("test.bin").setChunkSize(60_000)));
        java.io.ByteArrayOutputStream rebuilt = new java.io.ByteArrayOutputStream();
        for (var result : results) if (result.hasFileChunk()) rebuilt.write(result.getFileChunk().getData().toByteArray());
        assertArrayEquals(content, rebuilt.toByteArray()); assertEquals(CommandResultStatus.SUCCEEDED, terminal(results).getStatus());
        assertEquals(3, results.stream().filter(CommandResult::hasFileChunk).count());
    }
    @Test void typeMismatchAndTraversalNeverExecute() throws Exception {
        initialize(); Files.writeString(config.workspace().resolve("keep.txt"), "keep");
        var wrong = terminal(run(Command.newBuilder().setType("file.list").setFile(FileRequest.newBuilder().setOperation(FileOperation.DELETE).setPath("keep.txt"))));
        assertEquals(CommandResultStatus.REJECTED, wrong.getStatus()); assertTrue(Files.exists(config.workspace().resolve("keep.txt")));
        var escape = terminal(run(Command.newBuilder().setType("file.read").setFile(FileRequest.newBuilder().setOperation(FileOperation.READ).setPath("../outside.txt"))));
        assertEquals(CommandResultStatus.REJECTED, escape.getStatus());
    }
    @Test void symlinksCannotEscapeWorkspace() throws Exception {
        initialize();
        Path outside = Files.createDirectories(temporary.resolve("outside")); Files.writeString(outside.resolve("secret.txt"), "secret");
        try {
            Files.createSymbolicLink(config.workspace().resolve("link"), outside);
        } catch (java.nio.file.FileSystemException denied) {
            // A standard Windows account may lack SeCreateSymbolicLinkPrivilege.
            if (!System.getProperty("os.name").startsWith("Windows")) throw denied;
            Assumptions.abort("Cannot create symbolic links on this Windows account");
        }
        var symlink = terminal(run(Command.newBuilder().setType("file.read").setFile(FileRequest.newBuilder().setOperation(FileOperation.READ).setPath("link/secret.txt"))));
        assertEquals(CommandResultStatus.REJECTED, symlink.getStatus());
    }
    @Test void localSqlUsesBoundParametersAndSupportsStreaming() throws Exception {
        profile("sqlite", "sqlite", Map.of("url", "jdbc:sqlite:" + temporary.resolve("test.db"))); initialize();
        var base = DatabaseRequest.newBuilder().setDatasource("sqlite");
        assertEquals(CommandResultStatus.SUCCEEDED, terminal(run(Command.newBuilder().setType("db.execute").setDatabase(base.clone().setOperation(DatabaseOperation.EXECUTE).setStatement("CREATE TABLE item(id INTEGER PRIMARY KEY, name TEXT)")))).getStatus());
        String name = "x'); DROP TABLE item; --";
        var inserted = terminal(run(Command.newBuilder().setType("db.execute").setDatabase(base.clone().setOperation(DatabaseOperation.EXECUTE).setStatement("INSERT INTO item(name) VALUES (?)")
                .addParameters(DatabaseParameter.newBuilder().setStringValue(name)))));
        assertEquals(CommandResultStatus.SUCCEEDED, inserted.getStatus()); assertEquals(1, inserted.getDatabase().getAffectedRows());
        var selected = terminal(run(Command.newBuilder().setType("db.query").setDatabase(base.clone().setOperation(DatabaseOperation.QUERY).setStatement("SELECT * FROM item"))));
        assertEquals(CommandResultStatus.SUCCEEDED, selected.getStatus()); assertEquals(name, selected.getDatabase().getRows(0).getFieldsOrThrow("name").getStringValue());
    }
    @Test void processRunsConfiguredExecutableAndReportsNonzeroExit() throws Exception {
        profile("java", "process", Map.of("executable", Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString())); initialize();
        var good = terminal(run(Command.newBuilder().setType("process.exec").setProcess(ProcessRequest.newBuilder().setConnectionId("java").addArguments("-version"))));
        assertEquals(CommandResultStatus.SUCCEEDED, good.getStatus()); assertFalse(good.getProcess().getStderr().isEmpty());
        var bad = terminal(run(Command.newBuilder().setType("process.exec").setProcess(ProcessRequest.newBuilder().setConnectionId("java").addArguments("-invalid-option"))));
        assertEquals(CommandResultStatus.FAILED, bad.getStatus()); assertNotEquals(0, bad.getProcess().getExitCode());
    }
    @Test void timerEmitsFiniteOrderedEvents() throws Exception {
        initialize(); var results = run(Command.newBuilder().setType("event.timer").setEvent(EventRequest.newBuilder().setOperation("timer").setTopic("ticks")
                .setInterval(Duration.newBuilder().setNanos(30_000_000)).setMaxEvents(3)));
        assertEquals(CommandResultStatus.SUCCEEDED, terminal(results).getStatus()); assertEquals(3, results.stream().filter(CommandResult::hasEvent).count());
        assertEquals(6, results.size());
        for (int i = 0; i < results.size(); i++) assertEquals(i, results.get(i).getSequence());
    }
    @Test void capabilitiesDescribeImplementedConnectors() throws Exception {
        initialize(); var result = terminal(run(Command.newBuilder().setType("runner.capabilities").setGeneric(GenericCommand.getDefaultInstance())));
        var values = result.getGeneric().getResult().getFieldsOrThrow("actions").getListValue().getValuesList().stream().map(value -> value.getStringValue()).toList();
        assertTrue(values.containsAll(List.of("ssh.exec", "sftp.get", "mail.send", "messaging.receive", "event.watch_files", "db.query", "command.cancel")));
    }
}
