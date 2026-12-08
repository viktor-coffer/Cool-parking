package coolparking.booking;

import java.time.Duration;
import java.time.Instant;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

final class BookingDatabaseFixtures {

    private final JdbcClient jdbc;

    BookingDatabaseFixtures(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void synchronizeReservationsForSpot(PlatformTransactionManager transactions, String spotId, Runnable race) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            jdbc.sql("SELECT id FROM parking_spots WHERE id = :id FOR NO KEY UPDATE")
                    .param("id", spotId).query(String.class).single();
            race.run();
            awaitWaitingTransactions(2);
        });
    }

    void failAtCommit() {
        jdbc.sql("""
                CREATE FUNCTION booking_test_reject_commit() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'Test commit failure'
                        USING ERRCODE = '23P01', CONSTRAINT = 'booking_test_commit_failure';
                END;
                $$
                """).update();
        jdbc.sql("""
                CREATE CONSTRAINT TRIGGER booking_test_reject_commit AFTER INSERT OR UPDATE ON reservations
                DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
                EXECUTE FUNCTION booking_test_reject_commit()
                """).update();
    }

    void restoreCommits() {
        jdbc.sql("DROP TRIGGER booking_test_reject_commit ON reservations").update();
        jdbc.sql("DROP FUNCTION booking_test_reject_commit()").update();
    }

    void awaitWaitingTransactions(int expected) {
        Instant deadline = Instant.now().plusSeconds(10);
        do {
            long waiting = jdbc.sql("""
                    WITH RECURSIVE blocked(pid) AS (
                        SELECT pg_backend_pid()
                        UNION
                        SELECT waiter.pid FROM (SELECT DISTINCT pid FROM pg_locks WHERE NOT granted) waiter
                        JOIN blocked ON blocked.pid = ANY(pg_blocking_pids(waiter.pid))
                    )
                    SELECT count(*) - 1 FROM blocked
                    """).query(Long.class).single();
            if (waiting == expected) {
                return;
            }
            try {
                Thread.sleep(Duration.ofMillis(20));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for concurrent reservation writes", interrupted);
            }
        } while (Instant.now().isBefore(deadline));
        throw new AssertionError(expected + " transactions did not wait for the test transaction");
    }
}
