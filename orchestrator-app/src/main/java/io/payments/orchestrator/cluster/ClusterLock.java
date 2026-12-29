package io.payments.orchestrator.cluster;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/**
 * Postgres session advisory locks used to elect one worker per scheduled job.
 *
 * <p>The lock is held on a dedicated connection for the duration of the task.
 * If the instance dies, Postgres releases the lock with the connection, so the
 * other instance takes over on its next tick.
 */
@Component
public class ClusterLock {

    public static final String RECONCILIATION = "reconciliation";
    public static final String AUDIT = "audit";
    public static final String WEBHOOK_DISPATCH = "webhook-dispatch";

    private static final Logger log = LoggerFactory.getLogger(ClusterLock.class);

    private final DataSource dataSource;
    private final String owner = UUID.randomUUID().toString();

    public ClusterLock(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * Run {@code task} only if this instance acquired {@code name}.
     *
     * @return true if the task ran, false if another instance holds the lock
     */
    public boolean tryRun(String name, Runnable task) {
        return tryRun(name, 0, task);
    }

    /**
     * Run {@code task} at most once per lease window across the cluster.
     *
     * <p>The advisory lock prevents concurrent runs; the lease prevents a
     * second instance from running the same job immediately after the first
     * one finishes. The lease is left in place after a successful run so the
     * next eligible run is one interval later.
     */
    public boolean tryRun(String name, long leaseMs, Runnable task) {
        try (Connection connection = dataSource.getConnection()) {
            if (!tryLock(connection, name)) {
                return false;
            }
            try {
                if (leaseMs > 0 && !claimLease(connection, name, leaseMs)) {
                    return false;
                }
                task.run();
                return true;
            } finally {
                unlock(connection, name);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cluster lock " + name + " failed", e);
        }
    }

    private boolean claimLease(Connection connection, String name, long leaseMs) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO cluster_tasks (name, owner, locked_until)
                VALUES (?, ?, now() + (? * interval '1 millisecond'))
                ON CONFLICT (name) DO UPDATE
                    SET owner = excluded.owner, locked_until = excluded.locked_until
                    WHERE cluster_tasks.locked_until <= now()
                RETURNING name
                """)) {
            statement.setString(1, name);
            statement.setString(2, owner);
            statement.setDouble(3, leaseMs);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static boolean tryLock(Connection connection, String name) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT pg_try_advisory_lock(?)")) {
            statement.setLong(1, lockId(name));
            try (ResultSet result = statement.executeQuery()) {
                return result.next() && result.getBoolean(1);
            }
        }
    }

    private static void unlock(Connection connection, String name) {
        try (PreparedStatement statement = connection.prepareStatement("SELECT pg_advisory_unlock(?)")) {
            statement.setLong(1, lockId(name));
            statement.execute();
        } catch (SQLException e) {
            log.warn("could not release cluster lock {}; connection close will release it", name, e);
        }
    }

    static long lockId(String name) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(("payment-orchestrator:" + name).getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.wrap(digest, 0, Long.BYTES).getLong();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
