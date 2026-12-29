package com.pppp.zhimesh.worker;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Module-level ArchUnit and POM guardrails for {@code zhimesh-indexing-worker} (R3).
 */
class WorkerBoundaryTest {

    private static JavaClasses workerClasses;

    @BeforeAll
    static void importWorkerClasses() {
        workerClasses = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.pppp.zhimesh.worker");
    }

    @Test
    void workerMustNotDependOnCommonChatOrAdmin() {
        noClasses()
                .that().resideInAPackage("com.pppp.zhimesh.worker..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.pppp.zhimesh.common..",
                        "com.pppp.zhimesh.chat..",
                        "com.pppp.zhimesh.admin.."
                )
                .because("zhimesh-indexing-worker must never depend on zhimesh-common, chat, or admin")
                .check(workerClasses);
    }

    @Test
    void workerPomMustNotDependOnZhimeshCommon() throws IOException {
        Path pom = Path.of("pom.xml").toAbsolutePath();
        assertThat(pom).exists();
        String content = Files.readString(pom);
        assertThat(content).doesNotContain("<artifactId>zhimesh-common</artifactId>");
    }
}
