package com.maximus.runner.infrastructure.connectors;

import com.google.gson.JsonObject;
import com.icegreen.greenmail.util.*;
import com.maximus.runner.*;
import com.maximus.runner.application.command.*;
import com.maximus.runner.configuration.connectors.ConnectorConfig;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class MailIntegrationTest {
    @TempDir Path directory;
    @Test void smtpSendImapListAndReadWithoutMarkingSeen() throws Exception {
        ServerSetup smtp = new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTP), imap = new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_IMAP);
        GreenMail mail = new GreenMail(new ServerSetup[]{smtp, imap}); mail.start(); mail.setUser("test@localhost", "test", "test-password");
        try {
            JsonObject connections = new JsonObject(), smtpProfile = new JsonObject(), imapProfile = new JsonObject();
            smtpProfile.addProperty("kind", "smtp"); smtpProfile.addProperty("host", "127.0.0.1"); smtpProfile.addProperty("port", mail.getSmtp().getPort());
            smtpProfile.addProperty("startTls", false); smtpProfile.addProperty("auth", false); smtpProfile.addProperty("from", "sender@localhost");
            imapProfile.addProperty("kind", "imap"); imapProfile.addProperty("host", "127.0.0.1"); imapProfile.addProperty("port", mail.getImap().getPort());
            imapProfile.addProperty("ssl", false); imapProfile.addProperty("username", "test"); imapProfile.addProperty("password", "test-password");
            connections.add("smtp", smtpProfile); connections.add("imap", imapProfile); JsonObject values = new JsonObject(); values.add("connections", connections);
            ConnectorConfig config = new ConnectorConfig(values, directory);
            try (CommandEngine engine = new CommandEngine(ConnectorRegistry.create(config), config)) {
                var sent = run(engine, "mail.send", MailRequest.newBuilder().setConnectionId("smtp").setOperation("send").addTo("test@localhost").setSubject("Connector test").setText("Hello from runner"));
                assertEquals(CommandResultStatus.SUCCEEDED, sent.getStatus(), sent.getError()); assertFalse(sent.getMail().getSentMessageId().isBlank());
                assertTrue(mail.waitForIncomingEmail(5000, 1));
                var list = run(engine, "mail.list", MailRequest.newBuilder().setConnectionId("imap").setOperation("list").setUnreadOnly(true));
                assertEquals(CommandResultStatus.SUCCEEDED, list.getStatus(), list.getError()); assertEquals(1, list.getMail().getMessagesCount());
                var read = run(engine, "mail.read", MailRequest.newBuilder().setConnectionId("imap").setOperation("read").setMessageId(list.getMail().getMessages(0).getMessageId()));
                assertEquals(CommandResultStatus.SUCCEEDED, read.getStatus(), read.getError()); assertTrue(read.getMail().getMessages(0).getText().contains("Hello from runner"));
                var unread = run(engine, "mail.list", MailRequest.newBuilder().setConnectionId("imap").setOperation("list").setUnreadOnly(true));
                assertEquals(1, unread.getMail().getMessagesCount());
            }
        } finally { mail.stop(); }
    }
    private static CommandResult run(CommandEngine engine, String type, MailRequest.Builder request) throws Exception {
        CompletableFuture<CommandResult> result = new CompletableFuture<>();
        engine.submit(Command.newBuilder().setCommandId(UUID.randomUUID().toString()).setType(type).setMail(request).build(), value -> { if (value.getFinal()) result.complete(value); });
        return result.get(15, TimeUnit.SECONDS);
    }
}
