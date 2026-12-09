package com.oxtore.backend.common.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Client amendment 2026-11-15 (addendum §21): the app is now Tunisia-only, so every boutique's currency is forced
 * to TND regardless of what it currently holds (some demo/seed data used XOF/MAD). Idempotent, run at startup.
 * Same statement as db/manual/2026-12-09_tnd_currency.sql.
 */
@Slf4j
@Component
public class TndCurrencyMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    public TndCurrencyMigration(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        int changed = jdbcTemplate.update(
                "UPDATE stores SET currency = 'TND' WHERE currency IS DISTINCT FROM 'TND'");
        if (changed > 0) log.info("Currency migration: {} boutique(s) set to TND", changed);
    }
}
