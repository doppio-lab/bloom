package lab.doppio.bloom.data.persistence

import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** V14 on a database at schema version 13 filled by a test mode that recorded its simulations as real sends. */
class SimulatedSendsMigrationTest {
    private val container = PostgreSQLContainer("postgres:16-alpine")

    private fun flyway(target: String?) = Flyway.configure()
        .dataSource(container.jdbcUrl, container.username, container.password)
        .locations("classpath:db/migration")
        .apply { if (target != null) target(target) }
        .load()

    private fun <T> connected(block: (Connection) -> T): T =
        DriverManager.getConnection(container.jdbcUrl, container.username, container.password).use { it.autoCommit = true; block(it) }

    private fun Connection.run(sql: String) = createStatement().use { it.execute(sql) }

    /** Rows as text, columns joined by a bar, "-" for null. */
    private fun Connection.rows(sql: String): List<String> = createStatement().use { st ->
        st.executeQuery(sql).use { rs -> buildList { while (rs.next()) add((1..rs.metaData.columnCount).joinToString("|") { rs.getString(it) ?: "-" }) } }
    }

    private fun Connection.enrollment(id: Int, status: String, nextStep: Int, thread: String? = null) {
        run("INSERT INTO contacts (id, account_id, full_name, role, persona, data_source) VALUES ($id, 1, 'P $id', 'CTO', 'CTO', 'x')")
        run("INSERT INTO enrollments (id, contact_id, sequence_id, status, next_step, thread_message_id) VALUES ($id, $id, 1, '$status', $nextStep, ${thread?.let { "'$it'" } ?: "NULL"})")
    }

    private fun Connection.draft(id: Int, enrollment: Int, step: Int, status: String, channel: String = "EMAIL", sentAt: String? = null, messageId: String? = null, more: String = "") {
        fun q(v: String?) = v?.let { "'$it'" } ?: "NULL"
        run(
            "INSERT INTO drafts (id, enrollment_id, step_index, channel, body, rationale, status, sent_at, message_id, mailbox, decided_at) " +
                "VALUES ($id, $enrollment, $step, '$channel', 'Bonjour', 'why', '$status', ${q(sentAt)}, ${q(messageId)}, ${q(messageId?.let { "me@x.fr" })}, '2026-11-02T08:00:00Z')",
        )
        if (more.isNotEmpty()) run("UPDATE drafts SET $more WHERE id = $id")
    }

    @BeforeTest
    fun start() {
        container.start()
        flyway("13").migrate()
        connected {
            it.run("INSERT INTO accounts (id, name, slug) VALUES (1, 'Acme', 'acme')")
            it.run("INSERT INTO sequences (id, name, offer, steps) VALUES (1, 's', 'DISCOVERY', '[]')")
        }
    }

    @AfterTest
    fun stop() = container.stop()

    @Test
    fun `les anciens envois deviennent des simulations, le reste ne change pas`() {
        connected { c ->
            // 1: a whole sequence, email then LinkedIn done by hand then follow-up
            c.enrollment(1, "COMPLETED", 3, "<m1@x>")
            c.draft(1, 1, 0, "SENT", sentAt = "2026-11-03T09:00:00Z", messageId = "<m1@x>")
            c.draft(2, 1, 1, "TASK_DONE", channel = "LINKEDIN")
            c.draft(3, 1, 2, "SENT", sentAt = "2026-11-10T09:00:00Z", messageId = "<m3@x>")
            // 2: first email sent, LinkedIn note waiting
            c.enrollment(2, "ACTIVE", 1, "<m4@x>")
            c.draft(4, 2, 0, "SENT", sentAt = "2026-11-04T09:00:00Z", messageId = "<m4@x>")
            c.draft(5, 2, 1, "APPROVED", channel = "LINKEDIN")
            // 3: interrupted while simulating, then found FAILED at the next start
            c.enrollment(3, "ACTIVE", 0)
            c.draft(6, 3, 0, "FAILED", messageId = "<m6@x>", more = "send_attempts = 1, last_error = 'Interrompu', next_attempt_at = '2026-11-04T09:00:00Z'")
            // 4: still SENDING, the process was killed
            c.enrollment(4, "ACTIVE", 0)
            c.draft(7, 4, 0, "SENDING", messageId = "<m7@x>")
            // 5: FAILED, with another draft already open for the same step
            c.enrollment(5, "ACTIVE", 0)
            c.draft(8, 5, 0, "FAILED", messageId = "<m8@x>")
            c.draft(9, 5, 0, "PENDING_REVIEW")
            // 6: two FAILED for the same step
            c.enrollment(6, "ACTIVE", 0)
            c.draft(10, 6, 0, "FAILED", messageId = "<m10@x>")
            c.draft(11, 6, 0, "FAILED", messageId = "<m11@x>")
            // 7: nothing sent yet. 8: a send with no date
            c.enrollment(7, "ACTIVE", 0)
            c.draft(12, 7, 0, "APPROVED")
            c.draft(13, 7, 1, "REJECTED")
            c.enrollment(8, "STOPPED_UNSUBSCRIBE", 1, "<m14@x>")
            c.draft(14, 8, 0, "SENT", messageId = "<m14@x>")
            listOf("EMAIL_SENT" to 1, "EMAIL_SENT" to 3, "EMAIL_SENT" to 4, "LINKEDIN_TASK_DONE" to 2, "DRAFT_APPROVED" to 12)
                .forEach { (type, draft) -> c.run("INSERT INTO events (type, account_id, draft_id, occurred_at) VALUES ('$type', 1, $draft, '2026-11-03T09:00:00Z')") }
        }

        flyway(null).migrate()

        connected { c ->
            assertEquals(
                listOf(
                    "1|SIMULATED", "2|TASK_DONE", "3|SIMULATED", "4|SIMULATED", "5|APPROVED", "6|PENDING_REVIEW", "7|PENDING_REVIEW",
                    "8|REJECTED", "9|PENDING_REVIEW", "10|REJECTED", "11|PENDING_REVIEW", "12|APPROVED", "13|REJECTED", "14|SIMULATED",
                ),
                c.rows("SELECT id, status FROM drafts ORDER BY id"),
            )
            assertEquals(listOf("0"), c.rows("SELECT count(*) FROM drafts WHERE sent_at IS NOT NULL OR message_id IS NOT NULL"), "no trace of a real send")
            assertEquals(listOf("t"), c.rows("SELECT simulated_at = '2026-11-03T09:00:00Z'::timestamptz FROM drafts WHERE id = 1"), "the date of the simulation is kept")
            assertEquals(listOf("t"), c.rows("SELECT simulated_at = decided_at FROM drafts WHERE id = 14"), "a send with no date takes the date of its approval")
            assertEquals(listOf("0|-|-|-"), c.rows("SELECT send_attempts, last_error, next_attempt_at, decided_at FROM drafts WHERE id = 6"), "back to review with a clean slate")
            assertEquals(listOf("0"), c.rows("SELECT count(*) FROM enrollments WHERE thread_message_id IS NOT NULL"))
            assertEquals(
                listOf("1|COMPLETED|3", "2|ACTIVE|1", "3|ACTIVE|0", "4|ACTIVE|0", "5|ACTIVE|0", "6|ACTIVE|0", "7|ACTIVE|0", "8|STOPPED_UNSUBSCRIBE|1"),
                c.rows("SELECT id, status, next_step FROM enrollments ORDER BY id"), "sequences keep their place",
            )
            assertEquals(
                listOf("DRAFT_APPROVED|1", "EMAIL_SIMULATED|3", "LINKEDIN_TASK_DONE|1"),
                c.rows("SELECT type, count(*) FROM events GROUP BY type ORDER BY type"),
            )
            assertEquals(listOf("TEST|-"), c.rows("SELECT mode, since FROM sending_mode"))
        }
    }

    @Test
    fun `une réponse enregistrée arrête la migration sans rien changer`() {
        connected { c ->
            c.enrollment(1, "REPLIED", 1, "<m1@x>")
            c.draft(1, 1, 0, "SENT", sentAt = "2026-11-03T09:00:00Z", messageId = "<m1@x>")
            c.run("INSERT INTO replies (enrollment_id, from_address, body, intent, confidence, summary, received_at) VALUES (1, 'p@x.fr', 'Merci', 'INTERESTED', 1, 's', now())")
        }

        val error = assertFailsWith<FlywayException> { flyway(null).migrate() }

        assertTrue("DRY_RUN=false" in error.message.orEmpty(), error.message)
        connected { c ->
            assertEquals(listOf("SENT|<m1@x>"), c.rows("SELECT status, message_id FROM drafts"))
            assertEquals(listOf("0"), c.rows("SELECT count(*) FROM information_schema.tables WHERE table_name = 'sending_mode'"))
        }
    }

    @Test
    fun `une base neuve démarre en mode test`() {
        flyway(null).migrate()
        connected { c -> assertEquals(listOf("TEST|-"), c.rows("SELECT mode, since FROM sending_mode")) }
    }
}
