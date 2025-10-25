# Database Replication Service

A robust, Spring Boot-based database replication service that synchronizes multiple MySQL databases from a remote server to a local MySQL instance with automatic table creation, intelligent upsert logic, and concurrent processing.

## Features

- **Multi-Database Sync**: Automatically discovers and replicates all databases from remote MySQL server
- **Automatic Schema Creation**: Creates databases and tables on local server if they don't exist
- **Intelligent Data Synchronization**: 
  - Upsert logic based on primary keys
  - Timestamp-based update detection using `updated_at` columns
  - Handles tables with or without primary keys
- **Concurrent Processing**: Multi-threaded table synchronization for improved performance
- **Chunked Data Transfer**: Processes large tables in configurable chunks to manage memory
- **Scheduled Execution**: Automatic sync every 5 hours (configurable)
- **Comprehensive Logging**: Detailed progress tracking and error reporting

## Architecture

```
Remote MySQL Server → DatabaseReplicationService → Local MySQL Server
                            ↓
                    ┌───────────────────┐
                    │  Thread Pool (5)  │
                    └───────────────────┘
                            ↓
                    Table 1, Table 2, ... Table N
                    (Processed Concurrently)
```

## Prerequisites

- Java 17 or higher
- Spring Boot 3.x
- MySQL 8.0+ (both remote and local instances)
- Maven or Gradle

## Installation

### 1. Clone the Repository

```bash
git clone https://github.com/okpakomarvis/database-replication-service.git
cd database-replication-service
```

### 2. Configure Database Connections

Update `application.properties` or `application.yml` with your database credentials:

```properties
# Remote Database Configuration
spring.datasource.remote.url=jdbc:mysql://remote-host:3306/
spring.datasource.remote.username=remote_user
spring.datasource.remote.password=remote_password
spring.datasource.remote.driver-class-name=com.mysql.cj.jdbc.Driver

# Local Database Configuration
spring.datasource.local.url=jdbc:mysql://localhost:3306/
spring.datasource.local.username=local_user
spring.datasource.local.password=local_password
spring.datasource.local.driver-class-name=com.mysql.cj.jdbc.Driver
```




### 3. Build and Run

```bash
# Using Maven
mvn clean install
mvn spring-boot:run

# Using Gradle
./gradlew clean build
./gradlew bootRun
```

## Configuration

### Customizable Parameters

In `DatabaseReplicationService.java`:

```java
private static final int CHUNK_SIZE = 500;           // Rows per chunk
private static final int THREAD_POOL_SIZE = 5;       // Concurrent threads

@Scheduled(fixedRate = 5 * 60 * 60 * 1000)          // Sync interval (5 hours)
```

### Excluded Databases

The service automatically excludes system databases:
- `information_schema`
- `mysql`
- `performance_schema`
- `sys`

## How It Works

### Synchronization Process

1. **Database Discovery**: Queries remote server for all databases
2. **Database Creation**: Creates missing databases on local server
3. **Table Discovery**: Lists all tables in each database
4. **Schema Replication**: Copies table structure using `SHOW CREATE TABLE`
5. **Data Synchronization**: 
   - Fetches data in chunks (default: 500 rows)
   - For each row:
     - If primary key doesn't exist locally → **INSERT**
     - If exists and has `updated_at` column → Compare timestamps → **UPDATE** if newer
     - If exists without `updated_at` → **UPDATE** always

### Primary Key Detection

The service automatically detects primary keys for each table:
- Uses `information_schema.KEY_COLUMN_USAGE`
- Adapts query ordering based on primary key availability
- Handles tables without primary keys gracefully

### Update Logic

```
┌─────────────────────────────────────┐
│ Check if row exists (by primary key)│
└──────────────┬──────────────────────┘
               │
       ┌───────┴────────┐
       │                │
     NO               YES
       │                │
   INSERT       ┌───────┴────────┐
                │ Has updated_at? │
                └───────┬─────────┘
                        │
                ┌───────┴────────┐
              YES               NO
                │                │
       Compare timestamps    UPDATE
                │
          ┌─────┴──────┐
       NEWER        OLDER
          │             │
       UPDATE        SKIP
```

## Usage

### Manual Trigger

To manually trigger a synchronization:

```java
@Autowired
private DatabaseReplicationService replicationService;

// Trigger manual sync
replicationService.syncAllDatabases();
```

### Scheduled Sync

The service automatically runs every 5 hours (configurable via `@Scheduled` annotation).


## Logging

The service provides detailed console output:

```
=== Starting full DB sync at 2025-10-25T10:30:00 ===
Created local database: production_db
Syncing `production_db`.`users` with 1250 rows...
Chunk 1/3: fetched 500 rows
Chunk 2/3: fetched 500 rows
Chunk 3/3: fetched 250 rows
✓ Synced table: production_db.users (1250 rows)
Completed database: production_db
=== DB sync completed at 2025-10-25T10:35:00 ===
```

## Error Handling

- **Network Issues**: Logs errors and continues with next table/database
- **Schema Mismatches**: Reports and skips problematic tables
- **Data Type Issues**: Logs row data for debugging
- **Missing Primary Keys**: Falls back to insert-only mode

## Performance Considerations

### Optimization Tips

1. **Adjust Chunk Size**: Larger chunks = fewer queries but more memory
2. **Thread Pool Size**: Increase for more concurrent table processing
3. **Network Bandwidth**: Consider sync schedule based on network load
4. **Indexing**: Ensure primary keys and `updated_at` columns are indexed

### Estimated Performance

| Tables | Avg Rows/Table | Estimated Time |
|--------|----------------|----------------|
| 10     | 1,000         | 1-2 minutes    |
| 50     | 10,000        | 5-10 minutes   |
| 100    | 100,000       | 30-60 minutes  |

*Times vary based on network speed and hardware*

## Limitations

- **MySQL Only**: Currently supports MySQL databases only




## Contributing

1. Fork the repository
2. Create a feature branch (`git checkout -b feature/amazing-feature`)
3. Commit your changes (`git commit -m 'Add amazing feature'`)
4. Push to the branch (`git push origin feature/amazing-feature`)
5. Open a Pull Request

## License

This project is licensed under the MIT License - see the [LICENSE](LICENSE) file for details.

## Roadmap

- [ ] Support for PostgreSQL and other databases
- [ ] Bidirectional synchronization
- [ ] Web-based dashboard for monitoring
- [ ] Selective table/database filtering
- [ ] Incremental sync based on change data capture (CDC)
- [ ] Support for handling schema changes
- [ ] Retry mechanism for failed operations
- [ ] Metrics and monitoring integration (Prometheus/Grafana)

## Support

For issues, questions, or contributions:
- **GitHub Issues**: [Create an issue](https://github.com/okpakomarvis/database-replication-service/issues)


## Acknowledgments

- Built with [Spring Boot](https://spring.io/projects/spring-boot)
- Inspired by database replication needs in microservices architecture
- Thanks to all contributors and the open-source community

---

**Note**: This is a backup/replication tool. Always test thoroughly in a staging environment before production use. Regular backups of your local database are recommended.
