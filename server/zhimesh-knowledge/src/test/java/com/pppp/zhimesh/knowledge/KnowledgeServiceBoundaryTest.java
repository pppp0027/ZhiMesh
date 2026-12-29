package com.pppp.zhimesh.knowledge;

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
 * Module-level ArchUnit and POM guardrails for standalone {@code zhimesh-knowledge} (R3).
 */
class KnowledgeServiceBoundaryTest {

    private static JavaClasses knowledgeClasses;

    @BeforeAll
    static void importKnowledgeClasses() {
        knowledgeClasses = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.pppp.zhimesh.knowledge");
    }

    @Test
    void knowledgeServiceMustNotDependOnCommonChatAdminOrWorker() {
        noClasses()
                .that().resideInAPackage("com.pppp.zhimesh.knowledge..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.pppp.zhimesh.common..",
                        "com.pppp.zhimesh.chat..",
                        "com.pppp.zhimesh.admin..",
                        "com.pppp.zhimesh.worker.."
                )
                .because("zhimesh-knowledge must be physically independent from zhimesh-common, chat, admin, and worker")
                .check(knowledgeClasses);
    }

    @Test
    void knowledgeServicePomMustNotDependOnZhimeshCommon() throws IOException {
        Path pom = Path.of("pom.xml").toAbsolutePath();
        assertThat(pom).exists();
        String content = Files.readString(pom);
        assertThat(content).doesNotContain("<artifactId>zhimesh-common</artifactId>");
    }
}
