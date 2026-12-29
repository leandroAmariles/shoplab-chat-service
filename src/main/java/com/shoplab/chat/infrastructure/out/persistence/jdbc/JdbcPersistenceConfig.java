package com.shoplab.chat.infrastructure.out.persistence.jdbc;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The pooled {@code DataSource} of the JDBC adapters, only in {@code shoplab.persistence.mode=jdbc}. Spring Boot does
 * not configure it by itself once a reactive {@code ConnectionFactory} exists; with it, the {@code JdbcTemplate} and
 * the {@code TransactionTemplate} the adapters use are configured as always. Removed with the adapters (LAB-142).
 */
@Configuration
@ConditionalOnProperty(prefix = "shoplab.persistence", name = "mode", havingValue = "jdbc")
public class JdbcPersistenceConfig {

    @Bean
    @ConfigurationProperties("spring.datasource.hikari")
    public HikariDataSource dataSource(DataSourceProperties properties) {
        return properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
    }
}
