package com.cuffcl.blackmarket.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * SQLite access on one dedicated thread.
 *
 * <p>Every unit of work runs in its own transaction, one after another. Because there is exactly one
 * writer, a unit that checks a balance or a stock level and then changes it can never race with
 * another: this is what makes purchases and reward claims atomic. Nothing here touches Bukkit.
 */
public final class Database implements AutoCloseable {

    @FunctionalInterface
    public interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "BlackMarket-Database");
        t.setDaemon(true);
        return t;
    });
    private final Connection connection;
    private final AtomicInteger queued = new AtomicInteger();
    private final AtomicLong operations = new AtomicLong();
    private final AtomicLong totalNanos = new AtomicLong();
    private final AtomicLong slowestNanos = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private volatile boolean closed;

    private Database(Connection connection) {
        this.connection = connection;
    }

    public static Database open(Path file) throws SQLException {
        try {
            Class.forName("org.sqlite.JDBC");
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
        } catch (ClassNotFoundException e) {
            throw new SQLException("SQLite driver not available", e);
        } catch (IOException e) {
            throw new SQLException("Cannot create data folder: " + e.getMessage(), e);
        }
        Connection c = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
        try (Statement st = c.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            // FULL: a committed purchase survives a power cut, at the cost of one fsync per transaction
            st.execute("PRAGMA synchronous=FULL");
            st.execute("PRAGMA foreign_keys=ON");
            st.execute("PRAGMA busy_timeout=5000");
        }
        c.setAutoCommit(false);
        Migrations.migrate(c);
        return new Database(c);
    }

    /** Runs the work in a transaction on the database thread. */
    public <T> CompletableFuture<T> submit(Work<T> work) {
        CompletableFuture<T> future = new CompletableFuture<>();
        if (closed) {
            future.completeExceptionally(new SQLException("database is closed"));
            return future;
        }
        queued.incrementAndGet();
        try {
            executor.execute(() -> {
                long start = System.nanoTime();
                try {
                    T result = work.run(connection);
                    connection.commit();
                    future.complete(result);
                } catch (Throwable t) {
                    failures.incrementAndGet();
                    try {
                        connection.rollback();
                    } catch (SQLException ignored) {
                        // the original failure is what matters
                    }
                    future.completeExceptionally(t);
                } finally {
                    long took = System.nanoTime() - start;
                    operations.incrementAndGet();
                    totalNanos.addAndGet(took);
                    slowestNanos.accumulateAndGet(took, Math::max);
                    queued.decrementAndGet();
                }
            });
        } catch (RuntimeException rejected) {
            queued.decrementAndGet();
            future.completeExceptionally(new SQLException("database is closed", rejected));
        }
        return future;
    }

    /** Blocks until the work is done. Only for startup, shutdown and tests. */
    public <T> T sync(Work<T> work) {
        return submit(work).join();
    }

    /** Waits until everything queued so far has run. */
    public void drain() {
        submit(c -> null).join();
    }

    public int queued() {
        return queued.get();
    }

    public long operations() {
        return operations.get();
    }

    public long failures() {
        return failures.get();
    }

    public double averageMillis() {
        long ops = operations.get();
        return ops == 0 ? 0 : totalNanos.get() / 1_000_000.0 / ops;
    }

    public double slowestMillis() {
        return slowestNanos.get() / 1_000_000.0;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(15, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        try {
            connection.close();
        } catch (SQLException ignored) {
            // closing
        }
    }
}
