package com.maximus.demo;

import com.google.protobuf.ByteString;
import com.maximus.runner.*;
import com.maximus.runner.configuration.RunnerConfig;
import com.maximus.runner.infrastructure.logging.RunnerLog;
import com.maximus.runner.security.RunnerHmacSigner;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;

import java.net.InetSocketAddress;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

/**
 * Separate demo application. Only this JAR simulates the server. It binds to an
 * ephemeral loopback port before starting the unmodified client lifecycle.
 */
public final class LocalDemo extends RunnerServiceGrpc.RunnerServiceImplBase {
    private final SecureRandom random = new SecureRandom();
    private final String id = UUID.randomUUID().toString();
    private final String token = UUID.randomUUID().toString();
    private final String key = Base64.getEncoder().encodeToString(randomBytes());

    private byte[] randomBytes() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return bytes;
    }

    public static void main(String[] args) throws Exception {
        var demo = new LocalDemo();
        var loopback = new InetSocketAddress("127.0.0.1", 0);
        Server server = NettyServerBuilder.forAddress(loopback).addService(demo).build().start();
        Runtime.getRuntime().addShutdownHook(new Thread(server::shutdownNow, "stop-demo-api"));
        RunnerLog.info("DEMO LOCAL | API simulada. Sin acceso a sistemas del cliente.");
        RunnerApplication.start(new RunnerConfig("127.0.0.1", server.getPort(), demo.token,
                demo.key, demo.id, "1.0.0", 1, 500, 5000, 5000, false));
    }

    @Override
    public StreamObserver<RunnerRequest> connect(StreamObserver<ServerResponse> output) {
        return new DemoSession(output);
    }

    private enum Phase { AUTH, HANDSHAKE, PROOF, ACTIVE, CLOSED }

    private final class DemoSession implements StreamObserver<RunnerRequest> {
        private final StreamObserver<ServerResponse> output;
        private final String pingId = UUID.randomUUID().toString();
        private Phase phase = Phase.AUTH;
        private byte[] challenge;
        private long expiresAt;

        DemoSession(StreamObserver<ServerResponse> output) {
            this.output = output;
        }

        @Override
        public void onNext(RunnerRequest request) {
            switch (phase) {
                case AUTH -> {
                    if (!token.equals(request.getAuthenticate().getCredential())) { reject(); return; }
                    phase = Phase.HANDSHAKE;
                    output.onNext(ServerResponse.newBuilder()
                            .setAuthentication(AuthenticationResponse.newBuilder().setAccepted(true)).build());
                }
                case HANDSHAKE -> {
                    if (!id.equals(request.getHandshake().getRunnerId())) { reject(); return; }
                    challenge = randomBytes();
                    expiresAt = System.currentTimeMillis() + 30_000;
                    phase = Phase.PROOF;
                    output.onNext(ServerResponse.newBuilder().setHandshakeChallenge(HandshakeChallenge.newBuilder()
                            .setNonce(ByteString.copyFrom(challenge)).setExpiresAtEpochMillis(expiresAt)).build());
                }
                case PROOF -> {
                    byte[] proof = request.getHandshakeProof().getHmac().toByteArray();
                    if (System.currentTimeMillis() >= expiresAt ||
                            !MessageDigest.isEqual(RunnerHmacSigner.signNonce(key, challenge), proof)) {
                        reject();
                        return;
                    }
                    phase = Phase.ACTIVE;
                    output.onNext(ServerResponse.newBuilder().setHandshake(HandshakeResponse.newBuilder()
                            .setAccepted(true).setSessionId(UUID.randomUUID().toString())
                            .setProtocolVersion(1).setHeartbeatIntervalSeconds(5)).build());
                    output.onNext(ServerResponse.newBuilder().setCommand(Command.newBuilder()
                            .setCommandId(pingId).setType("runner.ping").setExpectsResult(true)
                            .setGeneric(GenericCommand.getDefaultInstance())).build());
                }
                case ACTIVE -> {
                    if (request.hasHeartbeat()) {
                        output.onNext(ServerResponse.newBuilder().setHeartbeat(request.getHeartbeat()).build());
                    }
                    if (request.hasCommandResult()) verifyPing(request.getCommandResult());
                }
                case CLOSED -> { }
            }
        }

        private void verifyPing(CommandResult result) {
            if (!pingId.equals(result.getCommandId()) || !result.getFinal()) return;
            boolean alive = result.getGeneric().getResult().getFieldsMap()
                    .getOrDefault("alive", com.google.protobuf.Value.getDefaultInstance()).getBoolValue();
            if (alive && result.getStatus() == CommandResultStatus.SUCCEEDED) {
                RunnerLog.info("DEMO LOCAL | ACTIVE | runner.ping OK | respuesta verificada");
            } else {
                RunnerLog.warning("DEMO LOCAL | runner.ping FALLO");
            }
        }

        private void reject() {
            phase = Phase.CLOSED;
            output.onError(Status.UNAUTHENTICATED.asRuntimeException());
        }

        @Override public void onError(Throwable error) { phase = Phase.CLOSED; }
        @Override public void onCompleted() {
            if (phase != Phase.CLOSED) output.onCompleted();
            phase = Phase.CLOSED;
        }
    }
}
