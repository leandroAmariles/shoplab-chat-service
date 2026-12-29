package com.shoplab.chat.architecture.persistence;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.CompositeArchRule;
import java.util.List;
import reactor.core.scheduler.Schedulers;

/**
 * The rule of the reactive persistence: nothing of a service touches JDBC or {@code BlockingCalls}, except what
 * Flyway needs to migrate (ADR-0041). It is a source file that each service copies, not a shared library.
 *
 * <p>While a service keeps both persistence modes ({@code shoplab.persistence.mode=jdbc|r2dbc}) it uses
 * {@link #noJdbcOutsideFlyway(List, List)}: its legacy JDBC adapters live in a package of their own (for example
 * {@code ..persistence.jdbc..}), next to {@code ..blocking..} and the class {@code DatabaseConfig}, so the new R2DBC
 * adapters of {@code ..persistence..} stay checked. Once JDBC is gone it uses {@link #noJdbcOutsideFlyway()}.
 */
public final class ReactivePersistenceArchitectureRules {

    private static final String BLOCKING_CALLS = "BlockingCalls";
    private static final String FLYWAY_PACKAGE = "..flyway..";
    private static final String MODULE_SCHEMA_MIGRATOR = "ModuleSchemaMigrator";

    private ReactivePersistenceArchitectureRules() {
    }

    /** No transitional exception: the rule of a service that no longer has JDBC. */
    public static ArchRule noJdbcOutsideFlyway() {
        return noJdbcOutsideFlyway(List.of(), List.of());
    }

    /**
     * The rule with the exceptions of a service in migration.
     *
     * @param transitionalPackages package patterns ({@code ..jdbc..}) of the legacy classes that may still use JDBC
     * @param transitionalClassSimpleNames simple names of classes ({@code DatabaseConfig}) that may still use JDBC
     */
    public static ArchRule noJdbcOutsideFlyway(
            List<String> transitionalPackages, List<String> transitionalClassSimpleNames) {
        DescribedPredicate<JavaClass> transitional = transitional(transitionalPackages, transitionalClassSimpleNames);
        DescribedPredicate<JavaClass> allowedToUseJdbc = transitional
                .or(JavaClass.Predicates.resideInAPackage(FLYWAY_PACKAGE))
                .or(topLevelSimpleName(MODULE_SCHEMA_MIGRATOR));

        ArchRule noDependencies = noClasses().that(DescribedPredicate.not(allowedToUseJdbc))
                .should().dependOnClassesThat(jdbcOrBlockingCalls())
                .because("the application is reactive: JDBC is only for Flyway and BlockingCalls bridges to it")
                .allowEmptyShould(true);
        ArchRule noLeftoverBlockingCalls = noClasses().that(DescribedPredicate.not(transitional))
                .should().haveSimpleName(BLOCKING_CALLS)
                .because("a BlockingCalls that nobody uses any more must be deleted with the JDBC adapters")
                .allowEmptyShould(true);

        return CompositeArchRule.of(noDependencies).and(noLeftoverBlockingCalls).allowEmptyShould(true);
    }

    /** A reactive adapter is already non-blocking: it never picks a scheduler. */
    public static ArchRule noSchedulersInReactivePersistence() {
        return noClasses().that().resideInAPackage("..persistence.r2dbc..")
                .should().dependOnClassesThat().belongToAnyOf(Schedulers.class)
                .because("R2DBC does not block, so there is nothing to move to another thread");
    }

    /** The JDBC adapters are deleted as a whole when JDBC is retired, so nothing else may depend on them. */
    public static ArchRule noDependencyOnJdbcAdapters() {
        return noClasses().that().resideOutsideOfPackage("..persistence.jdbc..")
                .should().dependOnClassesThat().resideInAPackage("..persistence.jdbc..")
                .because("the package is removed with the jdbc mode (ADR-0041)");
    }

    private static DescribedPredicate<JavaClass> transitional(List<String> packages, List<String> simpleNames) {
        DescribedPredicate<JavaClass> transitional = DescribedPredicate.alwaysFalse();
        for (String packagePattern : packages) {
            transitional = transitional.or(JavaClass.Predicates.resideInAPackage(packagePattern));
        }
        for (String simpleName : simpleNames) {
            transitional = transitional.or(topLevelSimpleName(simpleName));
        }
        return transitional;
    }

    private static DescribedPredicate<JavaClass> jdbcOrBlockingCalls() {
        return JavaClass.Predicates.resideInAnyPackage("java.sql..", "javax.sql..", "org.springframework.jdbc..")
                .or(topLevelSimpleName(BLOCKING_CALLS));
    }

    /** The name of the class that holds it, so a nested class of {@code ModuleSchemaMigrator} is also that one. */
    private static DescribedPredicate<JavaClass> topLevelSimpleName(String simpleName) {
        return DescribedPredicate.describe("have the simple name '" + simpleName + "'",
                javaClass -> topLevel(javaClass).getSimpleName().equals(simpleName));
    }

    private static JavaClass topLevel(JavaClass javaClass) {
        JavaClass current = javaClass;
        while (current.getEnclosingClass().isPresent()) {
            current = current.getEnclosingClass().get();
        }
        return current;
    }
}
