package org.backupdb.sync;

import jakarta.annotation.PreDestroy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;

@Service
public class DatabaseReplicationService {

    private final JdbcTemplate remoteJdbc;
    private final JdbcTemplate localJdbc;
    private final ExecutorService executor;

    private static final int CHUNK_SIZE = 500;
    private static final int THREAD_POOL_SIZE = 5;

    @Autowired
    public DatabaseReplicationService(
            @Qualifier("remoteJdbc") JdbcTemplate remoteJdbc,
            @Qualifier("localJdbc") JdbcTemplate localJdbc) {
        this.remoteJdbc = remoteJdbc;
        this.localJdbc = localJdbc;
        this.executor = Executors.newFixedThreadPool(THREAD_POOL_SIZE);
    }

    @PreDestroy
    public void shutdownExecutor() {
        executor.shutdown();
    }

    @Scheduled(fixedRate = 5 * 60 * 60 * 1000)
    public void scheduledSync() {
        syncAllDatabases();
    }

    public void syncAllDatabases() {
        System.out.println("=== Starting full DB sync at " + LocalDateTime.now() + " ===");

        List<String> databases = remoteJdbc.queryForList("SHOW DATABASES", String.class);
        databases.removeIf(db -> List.of("information_schema", "mysql", "performance_schema", "sys").contains(db));

        for (String db : databases) {
            ensureLocalDatabaseExists(db);
            syncDatabase(db);
        }

        System.out.println("=== DB sync completed at " + LocalDateTime.now() + " ===");
    }

    private void ensureLocalDatabaseExists(String dbName) {
        String quotedDb = quote(dbName);
        List<String> localDbs = localJdbc.queryForList("SHOW DATABASES", String.class);
        if (!localDbs.contains(dbName)) {
            localJdbc.execute("CREATE DATABASE IF NOT EXISTS " + quotedDb);
            System.out.println("Created local database: " + dbName);
        }
    }

    private void syncDatabase(String dbName) {
        String quotedDb = quote(dbName);
        List<String> tables = remoteJdbc.queryForList("SHOW TABLES FROM " + quotedDb, String.class);

        List<Future<?>> tasks = new ArrayList<>();
        for (String table : tables) {
            tasks.add(executor.submit(() -> {
                try {
                    ensureLocalTableExists(dbName, table);
                    syncTableChunked(dbName, table);
                } catch (Exception e) {
                    System.err.println("Error syncing " + dbName + "." + table + ": " + e.getMessage());
                    e.printStackTrace();
                }
            }));
        }

        for (Future<?> f : tasks) {
            try {
                f.get();
            } catch (Exception e) {
                System.err.println("Task execution failed: " + e.getMessage());
                e.printStackTrace();
            }
        }

        System.out.println("Completed database: " + dbName);
    }

    private void ensureLocalTableExists(String dbName, String table) {
        String quotedDb = quote(dbName);
        String quotedTable = quote(table);

        String createSQL = remoteJdbc.queryForObject(
                "SHOW CREATE TABLE " + quotedDb + "." + quotedTable,
                (rs, rowNum) -> rs.getString("Create Table"));

        String checkTable = "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=? AND table_name=?";
        Integer exists = localJdbc.queryForObject(checkTable, Integer.class, dbName, table);

        if (exists == null || exists == 0) {
            localJdbc.execute(createSQL.replace("CREATE TABLE ", "CREATE TABLE " + quotedDb + "."));
            System.out.println("Created table: " + dbName + "." + table);
        }
    }

    private void syncTableChunked(String dbName, String table) {
        String quotedDb = quote(dbName);
        String quotedTable = quote(table);
        String fullTable = quotedDb + "." + quotedTable;

        try {
            // Get primary key column(s)
            String pkColumn = getPrimaryKeyColumn(dbName, table);

            Integer total = remoteJdbc.queryForObject("SELECT COUNT(*) FROM " + fullTable, Integer.class);
            if (total == null || total == 0) {
                System.out.println("Table " + fullTable + " is empty, skipping.");
                return;
            }

            System.out.println("Syncing " + fullTable + " with " + total + " rows...");
            int chunks = (int) Math.ceil((double) total / CHUNK_SIZE);

            for (int i = 0; i < chunks; i++) {
                int offset = i * CHUNK_SIZE;

                // Build query with or without ORDER BY depending on PK
                String sql;
                if (pkColumn != null) {
                    sql = "SELECT * FROM " + fullTable + " ORDER BY " + quote(pkColumn) +
                            " LIMIT " + CHUNK_SIZE + " OFFSET " + offset;
                } else {
                    sql = "SELECT * FROM " + fullTable + " LIMIT " + CHUNK_SIZE + " OFFSET " + offset;
                }

                List<Map<String, Object>> remoteRows = remoteJdbc.queryForList(sql);
                System.out.println("Chunk " + (i + 1) + "/" + chunks + ": fetched " + remoteRows.size() + " rows");

                for (Map<String, Object> row : remoteRows) {
                    upsertRow(dbName, table, row, pkColumn);
                }
            }

            System.out.println("✓ Synced table: " + dbName + "." + table + " (" + total + " rows)");
        } catch (Exception e) {
            System.err.println("✗ Failed to sync " + fullTable);
            e.printStackTrace();
        }
    }

    private String getPrimaryKeyColumn(String dbName, String table) {
        try {
            String sql = "SELECT COLUMN_NAME FROM information_schema.KEY_COLUMN_USAGE " +
                    "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND CONSTRAINT_NAME = 'PRIMARY' " +
                    "ORDER BY ORDINAL_POSITION LIMIT 1";
            List<String> pks = remoteJdbc.queryForList(sql, String.class, dbName, table);
            return pks.isEmpty() ? null : pks.get(0);
        } catch (Exception e) {
            System.err.println("Could not determine primary key for " + dbName + "." + table);
            return null;
        }
    }

    private boolean hasColumn(String dbName, String table, String columnName) {
        try {
            String sql = "SELECT COUNT(*) FROM information_schema.COLUMNS " +
                    "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND COLUMN_NAME = ?";
            Integer count = remoteJdbc.queryForObject(sql, Integer.class, dbName, table, columnName);
            return count != null && count > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private void upsertRow(String dbName, String table, Map<String, Object> row, String pkColumn) {
        if (pkColumn == null || row.get(pkColumn) == null) {
            // No primary key, just insert (may cause duplicates)
            insertRow(localJdbc, quote(dbName) + "." + quote(table), row);
            return;
        }

        Object pkValue = row.get(pkColumn);
        String fullTable = quote(dbName) + "." + quote(table);

        // Check if row exists
        String checkSql = "SELECT COUNT(*) FROM " + fullTable + " WHERE " + quote(pkColumn) + "=?";
        Integer count = localJdbc.queryForObject(checkSql, Integer.class, pkValue);

        if (count == null || count == 0) {
            // Insert new row
            insertRow(localJdbc, fullTable, row);
        } else {
            // Update existing row - check updated_at if it exists
            boolean hasUpdatedAt = hasColumn(dbName, table, "updated_at");

            if (hasUpdatedAt) {
                String selectSql = "SELECT updated_at FROM " + fullTable + " WHERE " + quote(pkColumn) + "=?";
                List<Map<String, Object>> localResult = localJdbc.queryForList(selectSql, pkValue);

                if (!localResult.isEmpty()) {
                    Timestamp localUpdated = (Timestamp) localResult.get(0).get("updated_at");
                    Timestamp remoteUpdated = (Timestamp) row.get("updated_at");

                    if (remoteUpdated != null && (localUpdated == null || remoteUpdated.after(localUpdated))) {
                        updateRow(localJdbc, fullTable, row, pkColumn);
                    }
                }
            } else {
                // No updated_at column, always update
                updateRow(localJdbc, fullTable, row, pkColumn);
            }
        }
    }

    private void insertRow(JdbcTemplate jdbc, String fullTable, Map<String, Object> row) {
        try {
            String cols = row.keySet().stream().map(this::quote).collect(Collectors.joining(", "));
            String placeholders = row.keySet().stream().map(k -> "?").collect(Collectors.joining(", "));
            String sql = "INSERT INTO " + fullTable + " (" + cols + ") VALUES (" + placeholders + ")";
            jdbc.update(sql, row.values().toArray());
        } catch (Exception e) {
            System.err.println("Insert failed for table " + fullTable);
            System.err.println("Row data: " + row);
            e.printStackTrace();
        }
    }

    private void updateRow(JdbcTemplate jdbc, String fullTable, Map<String, Object> row, String pkColumn) {
        try {
            String setClause = row.keySet().stream()
                    .filter(k -> !k.equalsIgnoreCase(pkColumn))
                    .map(k -> quote(k) + "=?")
                    .collect(Collectors.joining(", "));

            if (setClause.isEmpty()) {
                return; // Nothing to update
            }

            String sql = "UPDATE " + fullTable + " SET " + setClause + " WHERE " + quote(pkColumn) + "=?";

            List<Object> values = row.keySet().stream()
                    .filter(k -> !k.equalsIgnoreCase(pkColumn))
                    .map(row::get)
                    .collect(Collectors.toCollection(ArrayList::new));
            values.add(row.get(pkColumn));

            jdbc.update(sql, values.toArray());
        } catch (Exception e) {
            System.err.println("Update failed for table " + fullTable);
            System.err.println("Row data: " + row);
            e.printStackTrace();
        }
    }

    private String quote(String name) {
        return "`" + name.replace("`", "``") + "`";
    }
}