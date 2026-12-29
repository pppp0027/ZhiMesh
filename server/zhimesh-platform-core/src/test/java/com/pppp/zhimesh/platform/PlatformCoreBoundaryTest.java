package com.pppp.zhimesh.platform;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Module-level ArchUnit guardrail for {@code zhimesh-platform-core}.
 *
 * <p>Ensures shared cross-process runtime infrastructure never depends on
 * core-only {@code common}/{@code chat}/{@code admin} packages or on
 * {@code knowledge}/{@code worker} implementations.</p>
 */
class PlatformCoreBoundaryTest {

    private static JavaClasses platformClasses;

    @BeforeAll
    static void importPlatformClasses() {
        platformClasses = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.pppp.zhimesh.platform");
    }

    @Test
    void platformCoreMustNotDependOnCommonChatAdminKnowledgeOrWorker() {
        noClasses()
                .that().resideInAPackage("com.pppp.zhimesh.platform..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.pppp.zhimesh.common..",
                        "com.pppp.zhimesh.chat..",
                        "com.pppp.zhimesh.admin..",
                        "com.pppp.zhimesh.knowledge..",
                        "com.pppp.zhimesh.worker.."
                )
                .because("zhimesh-platform-core is shared across all 3 service processes and may only depend on kernel and contract")
                .check(platformClasses);
    }
}
