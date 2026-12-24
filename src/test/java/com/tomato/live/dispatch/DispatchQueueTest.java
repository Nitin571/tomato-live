package com.tomato.live.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class DispatchQueueTest {
    /**
     * Regression test. When Postgres believed the table was tiny, it ran the inner query of claim() once per row,
     * so a worker asking for 2 jobs got all 21, and the dispatch loop crashed on the surprise.
     */
    @Test
    void claimNeverTakesMoreThanAsked() {
        try (var pg = new PostgreSQLContainer<>("postgres:17.12-alpine")) {
            pg.start();
            JdbcClient db = JdbcClient.create(new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword()));
            db.sql("""
                    CREATE TABLE dispatch_jobs (order_id uuid PRIMARY KEY, run_at timestamptz NOT NULL DEFAULT now(),
                        enqueued_at timestamptz NOT NULL DEFAULT now()) WITH (autovacuum_enabled = false)""").update();
            db.sql("INSERT INTO dispatch_jobs SELECT gen_random_uuid()").update();
            db.sql("ANALYZE dispatch_jobs").update();                      // from now on Postgres expects one row
            db.sql("INSERT INTO dispatch_jobs SELECT gen_random_uuid() FROM generate_series(1, 20)").update();

            DispatchQueue queue = new DispatchQueue(db);
            assertThat(queue.claim(2)).hasSize(2);
            assertThat(queue.claim(5)).hasSize(5);
            assertThat(queue.claim(100)).hasSize(14);
            assertThat(queue.claim(1)).isEmpty();
        }
    }
}
