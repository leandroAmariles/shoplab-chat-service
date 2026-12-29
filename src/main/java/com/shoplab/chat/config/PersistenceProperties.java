package com.shoplab.chat.config;

import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Which pair of persistence adapters serves the memory and the feedback: {@code r2dbc} by default, {@code jdbc} as the
 * way back while both coexist (ADR-0041, LAB-137). The adapters pick themselves with
 * {@code @ConditionalOnProperty(prefix = "shoplab.persistence", name = "mode")}; this class only rejects an invalid
 * value at start-up, so the context never starts without adapters and fails later and worse.
 *
 * @param mode {@code jdbc} or {@code r2dbc}, in any letter case
 */
@ConfigurationProperties("shoplab.persistence")
public record PersistenceProperties(@DefaultValue("r2dbc") String mode) {

    public static final String JDBC = "jdbc";
    public static final String R2DBC = "r2dbc";

    public PersistenceProperties {
        String normalized = mode == null ? "" : mode.strip().toLowerCase(Locale.ROOT);
        if (!JDBC.equals(normalized) && !R2DBC.equals(normalized)) {
            throw new IllegalArgumentException("shoplab.persistence.mode must be '" + JDBC + "' or '" + R2DBC
                    + "' but it is '" + mode + "'");
        }
        mode = normalized;
    }
}
