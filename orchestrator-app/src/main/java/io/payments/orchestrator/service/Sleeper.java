package io.payments.orchestrator.service;

@FunctionalInterface
public interface Sleeper {

    void sleep(long millis) throws InterruptedException;
}
