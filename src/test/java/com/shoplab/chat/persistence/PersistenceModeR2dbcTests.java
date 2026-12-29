package com.shoplab.chat.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.application.port.out.FeedbackStorePort;
import com.shoplab.chat.infrastructure.out.persistence.r2dbc.R2dbcConversationMemoryAdapter;
import com.shoplab.chat.infrastructure.out.persistence.r2dbc.R2dbcFeedbackAdapter;
import com.shoplab.chat.shared.infrastructure.out.database.ModuleSchemaMigrator;
import com.shoplab.chat.support.ReactivePersistenceIntegrationTestBase;
import com.shoplab.chat.support.TestDatabase;
import io.r2dbc.spi.ConnectionFactoryOptions;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.boot.r2dbc.autoconfigure.R2dbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Without defining {@code shoplab.persistence.mode} the application is in {@code r2dbc}: the reactive adapters serve
 * the ports and no JDBC bean exists, not even a {@code DataSource}. Flyway still migrates, with a private one.
 */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PersistenceModeR2dbcTests extends ReactivePersistenceIntegrationTestBase {

    @Autowired
    private ApplicationContext context;

    @Test
    void theReactiveAdaptersServeThePortsByDefault() {
        assertThat(context.getBean(ConversationMemoryPort.class)).isInstanceOf(R2dbcConversationMemoryAdapter.class);
        assertThat(context.getBean(FeedbackStorePort.class)).isInstanceOf(R2dbcFeedbackAdapter.class);
    }

    @Test
    void noBlockingBeanExistsAndTheSchemaWasMigratedAnyway() {
        assertThat(context.getBeansOfType(DataSource.class)).isEmpty();
        assertThat(context.getBeansOfType(JdbcTemplate.class)).isEmpty();
        assertThat(context.getBeansOfType(TransactionTemplate.class)).isEmpty();
        assertThat(context.getBeansOfType(ModuleSchemaMigrator.class)).hasSize(1);
    }

    /** No test may reach a database of the machine: both connections point at the throwaway container. */
    @Test
    void theApplicationIsWiredToTheThrowawayDatabase() {
        ConnectionFactoryOptions options =
                context.getBean(R2dbcConnectionDetails.class).getConnectionFactoryOptions();

        assertThat(options.getValue(ConnectionFactoryOptions.PORT))
                .isEqualTo(TestDatabase.instance().getMappedPort(5432));
        assertThat(context.getBean(DataSourceProperties.class).determineUrl())
                .isEqualTo(TestDatabase.instance().getJdbcUrl());
    }

    @Test
    void theActiveModeIsInTheStartLog(CapturedOutput output) throws Exception {
        // A cached context was started by another class, so the runner is run again instead of depending on it.
        context.getBean("persistenceModeLogger", ApplicationRunner.class).run(new DefaultApplicationArguments());

        assertThat(output.getAll()).contains("Persistence mode: r2dbc");
    }
}
