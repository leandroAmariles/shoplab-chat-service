package com.shoplab.chat.shared.config;

import com.shoplab.chat.shared.infrastructure.out.database.ModuleSchema;
import com.shoplab.chat.shared.infrastructure.out.database.ModuleSchemaMigrator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * The database is mandatory: the schemas of all modules are migrated while the context starts, and a failure stops
 * the application. Beans that read or write data must declare {@code @DependsOn("moduleSchemaMigrator")} so they never
 * see a schema that is not ready.
 *
 * <p>Transitional (LAB-137, ADR-0041): Flyway migrates in code, schema by schema, from {@code spring.datasource.*}.
 * It uses a private {@code DataSource} without a pool, which opens a connection per use and is not a bean: in
 * {@code r2dbc} mode the application has no {@code DataSource} at all. The pooled one the JDBC adapters need lives in
 * {@code JdbcPersistenceConfig}. Both go away with the JDBC adapters (LAB-142).
 */
@Configuration
@EnableConfigurationProperties(DataSourceProperties.class)
public class DatabaseConfig {

    /** Migrates inside the method (not with {@code initMethod}) so the {@code DataSource} never leaves it. */
    @Bean
    public ModuleSchemaMigrator moduleSchemaMigrator(ObjectProvider<ModuleSchema> schemas,
            DataSourceProperties properties) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(properties.determineUrl(),
                properties.determineUsername(), properties.determinePassword());
        ModuleSchemaMigrator migrator = new ModuleSchemaMigrator(schemas.orderedStream().toList(), dataSource);
        migrator.migrate();
        return migrator;
    }
}
