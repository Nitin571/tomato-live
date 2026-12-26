package com.tomato.live;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tomato.live.dispatch.DispatchService;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The architecture rules from ARCHITECTURE.md, checked on the compiled code. Breaking one fails the build. */
class ArchitectureTest {
    private static final JavaClasses APP = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests()).importPackages("com.tomato.live");

    @Test
    void onlyTheWorkerDispatches() {
        noClasses().that().doNotHaveSimpleName("DispatchWorker")
                .should().callMethod(DispatchService.class, "process", UUID.class)
                .because("finding a rider must never happen inside an HTTP request").check(APP);
    }

    @Test
    void locationPingsNeverUsePostgres() {
        noClasses().that().haveSimpleName("LocationStore")
                .should().dependOnClassesThat().resideInAnyPackage("org.springframework.jdbc..", "java.sql..", "javax.sql..")
                .because("a ping every 5 seconds from every rider belongs in Redis only").check(APP);
    }

    @Test
    void trackingDoesNotKnowAboutDispatch() {
        noClasses().that().resideInAPackage("..tracking..")
                .should().dependOnClassesThat().resideInAPackage("..dispatch..")
                .because("the gateway only shows what happened, it never decides").check(APP);
    }
}
