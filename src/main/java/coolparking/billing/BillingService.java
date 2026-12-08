package coolparking.billing;

import java.time.Instant;
import java.time.ZoneOffset;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
@Profile("booking")
public class BillingService {

    private final JdbcClient jdbc;

    BillingService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public String tariffVersionAt(Instant enteredAt) {
        return jdbc.sql("""
                SELECT id FROM tariff_versions WHERE effective_at <= :enteredAt
                ORDER BY effective_at DESC LIMIT 1
                """).param("enteredAt", enteredAt.atOffset(ZoneOffset.UTC)).query(String.class).single();
    }
}
