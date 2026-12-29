package com.shoplab.chat.architecture.persistence.violations;

import javax.sql.DataSource;

/** Fixture: the migrator of the schema of a module, which the rule allows to use a {@code DataSource}. */
public class ModuleSchemaMigrator {

    public int migrate(DataSource dataSource) throws java.sql.SQLException {
        return dataSource.getLoginTimeout();
    }
}
