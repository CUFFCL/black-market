package com.cuffcl.blackmarket.util;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

public final class Futures {

    private Futures() {
    }

    /** A future completed on {@code executor} (the server thread) with the value or the error of {@code work}. */
    public static <T> CompletableFuture<T> on(Executor executor, CompletableFuture<T> work) {
        CompletableFuture<T> out = new CompletableFuture<>();
        work.whenComplete((value, error) -> executor.execute(() -> {
            if (error != null) {
                out.completeExceptionally(error);
            } else {
                out.complete(value);
            }
        }));
        return out;
    }
}
