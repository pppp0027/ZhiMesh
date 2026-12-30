package com.pppp.zhimesh.knowledge;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Module-level ArchUnit and POM guardrails for {@code zhimesh-knowledge-core} (R3).
 */
class KnowledgeCoreBoundaryTest {

    private static JavaClasses knowledgeCoreClasses;

    @BeforeAll
    static void importKnowledgeCoreClasses() {
        knowledgeCoreClasses = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.pppp.zhimesh.knowledge");
    }

    @Test
    void knowledgeCoreMustNotDependOnCommonChatAdminOrWorker() {
        noClasses()
                .that().resideInAPackage("com.pppp.zhimesh.knowledge..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.pppp.zhimesh.common..",
                        "com.pppp.zhimesh.chat..",
                        "com.pppp.zhimesh.admin..",
                        "com.pppp.zhimesh.worker.."
                )
                .because("zhimesh-knowledge-core must never depend on zhimesh-common, chat, admin, or worker")
                .check(knowledgeCoreClasses);
    }

    @Test
    void knowledgeCoreMustNotContainRestControllers() {
        noClasses()
                .that().resideInAPackage("com.pppp.zhimesh.knowledge..")
                .should().beAnnotatedWith(RestController.class)
                .because("Internal HTTP controllers belong strictly in zhimesh-knowledge so bootstrap local-mode never exposes /internal/**")
                .check(knowledgeCoreClasses);
    }

    @Test
    void knowledgeCorePomMustNotDependOnZhimeshCommon() throws IOException {
        Path pom = Path.of("pom.xml").toAbsolutePath();
        assertThat(pom).exists();
        String content = Files.readString(pom);
        assertThat(content).doesNotContain("<artifactId>zhimesh-common</artifactId>");
    }
}
