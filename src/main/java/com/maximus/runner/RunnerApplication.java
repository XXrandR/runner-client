package com.maximus.runner;

import com.maximus.runner.application.RunnerService;
import com.maximus.runner.configuration.RunnerConfig;
import com.maximus.runner.configuration.RunnerConfigLoader;
import com.maximus.runner.configuration.RunnerServiceConfigLoader;
import com.maximus.runner.infrastructure.logging.RunnerLog;

import java.util.Arrays;

public final class RunnerApplication {

    private RunnerApplication() {
    }

    public static void main(String[] args) {
        try {
            run(args);
        } catch (RuntimeException exception) {
            RunnerLog.error("Runner startup failed", exception);
            System.exit(1);
        }
    }

    private static void run(String[] args) {
        boolean serviceMode = RunnerServiceConfigLoader.isRequested(args);
        RunnerConfig config = serviceMode
                ? RunnerServiceConfigLoader.load(args)
                : RunnerConfigLoader.load(args);

        if (serviceMode && Arrays.asList(args).contains("--check-config")) {
            RunnerLog.info("Service configuration is valid; no network connection was opened");
            return;
        }
        start(config);
    }

    /** Common entry point for the interactive runner, the service and the local demonstration. */
    public static void start(RunnerConfig config) {
        RunnerService runner = new RunnerService(config);

        RunnerLog.info("Starting Runner; target=" + config.serverHost() + ":" + config.serverPort() + " | TLS=" + config.tls());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            RunnerLog.info("Shutting down...");
            runner.shutdown();
        }, "runner-shutdown"));

        runner.start();
        RunnerLog.info("Runner stopped");
    }
}
