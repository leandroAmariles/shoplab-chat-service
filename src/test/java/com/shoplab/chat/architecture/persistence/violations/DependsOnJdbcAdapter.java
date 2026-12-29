package com.shoplab.chat.architecture.persistence.violations;

import com.shoplab.chat.architecture.persistence.violations.persistence.jdbc.LegacyAdapterInItsPackage;

/** Fixture: code outside the JDBC package that depends on it, so it could not be deleted on its own. */
public class DependsOnJdbcAdapter {

    public String use(LegacyAdapterInItsPackage adapter) {
        return adapter.name();
    }
}
