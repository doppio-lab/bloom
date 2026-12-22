package lab.doppio.bloom.data

import lab.doppio.bloom.data.persistence.Db
import lab.doppio.bloom.data.persistence.DbConfig
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.testcontainers.postgresql.PostgreSQLContainer

/**
 * One Postgres container for the whole test run, migrated by Flyway exactly like production.
 * Tests call [reset] to start from empty tables.
 */
object TestDatabase {
    private val container = PostgreSQLContainer("postgres:16-alpine").apply { start() }

    init {
        Db.connect(DbConfig(container.jdbcUrl, container.username, container.password, maxPool = 4))
    }

    fun reset() = transaction {
        val tables = TransactionManager.current().exec(
            "SELECT string_agg(quote_ident(tablename), ', ') FROM pg_tables WHERE schemaname = 'public' AND tablename <> 'flyway_schema_history'",
        ) { rs -> if (rs.next()) rs.getString(1) else null }
        if (tables != null) exec("TRUNCATE $tables RESTART IDENTITY CASCADE")
    }

    /** What a second instance would get: tries the advisory lock from another session. */
    fun otherSessionGetsInstanceLock(): Boolean =
        java.sql.DriverManager.getConnection(container.jdbcUrl, container.username, container.password).use { conn ->
            conn.createStatement().use { st -> st.executeQuery("SELECT pg_try_advisory_lock(${0x626c6f6f6dL})").use { it.next() && it.getBoolean(1) } }
        }

    /** Kills the session holding the instance lock, as a server restart or a network cut would. */
    fun killInstanceLockHolder() {
        // A 64-bit advisory key shows in pg_locks as classid (high 32 bits) and objid (low 32 bits)
        val key = 0x626c6f6f6dL
        java.sql.DriverManager.getConnection(container.jdbcUrl, container.username, container.password).use { conn ->
            conn.createStatement().use { st ->
                st.execute(
                    "SELECT pg_terminate_backend(pid) FROM pg_locks WHERE locktype = 'advisory' AND granted " +
                        "AND classid = ${key ushr 32} AND objid = ${key and 0xffffffffL}",
                )
            }
        }
    }
}
