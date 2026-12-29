package com.shoplab.chat.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.config.PersistenceProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** {@code shoplab.persistence.mode} picks the adapters: {@code r2dbc} by default, an invalid value stops. */
class PersistencePropertiesTests {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfiguration.class);

    @Test
    void theDefaultModeIsR2dbc() {
        runner.run(context -> assertThat(context.getBean(PersistenceProperties.class).mode())
                .isEqualTo(PersistenceProperties.R2DBC));
    }

    @Test
    void jdbcIsTheWayBack() {
        runner.withPropertyValues("shoplab.persistence.mode=jdbc")
                .run(context -> assertThat(context.getBean(PersistenceProperties.class).mode())
                        .isEqualTo(PersistenceProperties.JDBC));
    }

    @Test
    void theValueIsAcceptedWithoutDistinguishingCase() {
        runner.withPropertyValues("shoplab.persistence.mode=JDBC")
                .run(context -> assertThat(context.getBean(PersistenceProperties.class).mode())
                        .isEqualTo(PersistenceProperties.JDBC));
    }

    @Test
    void anInvalidValueStopsTheStartAndNamesThePropertyAndTheValidOnes() {
        runner.withPropertyValues("shoplab.persistence.mode=otro").run(context -> {
            assertThat(context).hasFailed();
            Throwable root = context.getStartupFailure();
            while (root.getCause() != null && root.getCause() != root) {
                root = root.getCause();
            }
            assertThat(root.getMessage()).contains("shoplab.persistence.mode", "jdbc", "r2dbc");
        });
    }

    @Test
    void aBlankValueIsInvalidToo() {
        runner.withPropertyValues("shoplab.persistence.mode= ")
                .run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(PersistenceProperties.class)
    static class PropertiesConfiguration {
    }
}
