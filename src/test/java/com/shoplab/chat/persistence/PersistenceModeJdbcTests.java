package com.shoplab.chat.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.application.port.out.FeedbackStorePort;
import com.shoplab.chat.infrastructure.out.persistence.jdbc.JdbcConversationMemoryAdapter;
import com.shoplab.chat.infrastructure.out.persistence.jdbc.JdbcFeedbackAdapter;
import com.shoplab.chat.support.ReactivePersistenceIntegrationTestBase;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** With {@code shoplab.persistence.mode=jdbc} the JDBC adapters and the blocking beans they need exist. */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "shoplab.persistence.mode=jdbc")
class PersistenceModeJdbcTests extends ReactivePersistenceIntegrationTestBase {

    @Autowired
    private ApplicationContext context;

    @Test
    void theJdbcAdaptersServeThePorts() {
        assertThat(context.getBean(ConversationMemoryPort.class)).isInstanceOf(JdbcConversationMemoryAdapter.class);
        assertThat(context.getBean(FeedbackStorePort.class)).isInstanceOf(JdbcFeedbackAdapter.class);
    }

    @Test
    void theDataSourceTheJdbcTemplateAndTheTransactionTemplateExist() {
        assertThat(context.getBeansOfType(DataSource.class)).hasSize(1);
        assertThat(context.getBeansOfType(JdbcTemplate.class)).hasSize(1);
        assertThat(context.getBeansOfType(TransactionTemplate.class)).hasSize(1);
    }

    @Test
    void theActiveModeIsInTheStartLog(CapturedOutput output) throws Exception {
        // A cached context was started by another class, so the runner is run again instead of depending on it.
        context.getBean("persistenceModeLogger", ApplicationRunner.class).run(new DefaultApplicationArguments());

        assertThat(output.getAll()).contains("Persistence mode: jdbc");
    }
}
