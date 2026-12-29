package io.payments.orchestrator.cluster;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Small shared settings table so runtime admin changes apply to every
 * orchestrator instance behind the load balancer.
 */
@Repository
public class ClusterSettings {

    private static final String ROUTING_STRATEGY = "routing.strategy";

    private final JdbcTemplate jdbc;

    public ClusterSettings(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String routingStrategy(String fallback) {
        List<String> values = jdbc.queryForList(
                "SELECT value FROM cluster_settings WHERE key = ?",
                String.class, ROUTING_STRATEGY);
        if (!values.isEmpty()) {
            return values.get(0);
        }
        jdbc.update("""
                        INSERT INTO cluster_settings (key, value, updated_at)
                        VALUES (?, ?, now())
                        ON CONFLICT (key) DO NOTHING
                        """,
                ROUTING_STRATEGY, fallback);
        return fallback;
    }

    public void setRoutingStrategy(String strategy) {
        jdbc.update("""
                        INSERT INTO cluster_settings (key, value, updated_at)
                        VALUES (?, ?, now())
                        ON CONFLICT (key) DO UPDATE
                            SET value = excluded.value, updated_at = now()
                        """,
                ROUTING_STRATEGY, strategy);
    }
}
