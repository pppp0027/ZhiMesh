package com.pppp.zhimesh;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Architecture boundary guardrails enforced via ArchUnit (R1 + R2 zero-exemption hardening).
 *
 * <p>Protects the unidirectional module & domain boundaries:
 * {@code kernel <- contract <- common (platform/chat/knowledge/indexing) <- controllers/bootstrap},
 * enforces unconditional separation between core ({@code platform}/{@code chat}) and
 * {@code knowledge}/{@code indexing} internals, and requires every top-level package under
 * {@code com.pppp.zhimesh.common} to be registered in {@code docs/ARCHITECTURE.md}.</p>
 */
class ArchitectureBoundaryTest {

    private static final String COMMON_PREFIX = "com.pppp.zhimesh.common.";
    private static final Pattern REGISTERED_PKG_ROW =
            Pattern.compile("^\\|\\s*`com\\.pppp\\.zhimesh\\.common\\.([a-z][a-z0-9_]*)`\\s*\\|");

    private static JavaClasses productionClasses;

    @BeforeAll
    static void importProductionClasses() {
        productionClasses = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.pppp.zhimesh");
    }

    @Test
    void kernelMustNotDependOnContractOrBusinessPackages() {
        noClasses()
                .that().resideInAPackage("com.pppp.zhimesh.kernel..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.pppp.zhimesh.contract..",
                        "com.pppp.zhimesh.platform..",
                        "com.pppp.zhimesh.common..",
                        "com.pppp.zhimesh.chat..",
                        "com.pppp.zhimesh.admin..",
                        "com.pppp.zhimesh.knowledge..",
                        "com.pppp.zhimesh.worker.."
                )
                .because("zhimesh-kernel is the shared non-business foundation and must never depend on contracts or business domains")
                .check(productionClasses);
    }

    @Test
    void contractMustNotDependOnImplementationPackages() {
        noClasses()
                .that().resideInAPackage("com.pppp.zhimesh.contract..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.pppp.zhimesh.platform..",
                        "com.pppp.zhimesh.common..",
                        "com.pppp.zhimesh.chat..",
                        "com.pppp.zhimesh.admin..",
                        "com.pppp.zhimesh.knowledge..",
                        "com.pppp.zhimesh.worker.."
                )
                .because("zhimesh-contract defines pure service-to-service boundaries and may only depend on zhimesh-kernel")
                .check(productionClasses);
    }

    @Test
    void contractMustNotContainSpringComponents() {
        noClasses()
                .that().resideInAPackage("com.pppp.zhimesh.contract..")
                .should().beMetaAnnotatedWith(Component.class)
                .because("zhimesh-contract must contain only interfaces and data models, never Spring components")
                .check(productionClasses);
    }

    @Test
    void publicControllersMustNotBypassPortsIntoKnowledgeOrIndexingInternals() {
        noClasses()
                .that().resideInAnyPackage("com.pppp.zhimesh.chat.controller..", "com.pppp.zhimesh.admin.controller..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.pppp.zhimesh.knowledge..",
                        "com.pppp.zhimesh.common.knowledge..",
                        "com.pppp.zhimesh.common.indexing.."
                )
                .because("Public core controllers must interact with knowledge and indexing only through zhimesh-contract Ports")
                .check(productionClasses);
    }

    @Test
    void coreDomainsMustNotDependOnIndexingDomain() {
        noClasses()
                .that().resideInAnyPackage("com.pppp.zhimesh.platform..", "com.pppp.zhimesh.common.platform..", "com.pppp.zhimesh.common.chat..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.pppp.zhimesh.knowledge.indexing..",
                        "com.pppp.zhimesh.common.indexing.."
                )
                .because("Core domains must submit/query indexing work only through IndexingTaskPort in zhimesh-contract")
                .check(productionClasses);
    }

    @Test
    void indexingDomainMustNotDependOnChatDomain() {
        noClasses()
                .that().resideInAPackage("com.pppp.zhimesh.knowledge.indexing..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.pppp.zhimesh.common..",
                        "com.pppp.zhimesh.chat..",
                        "com.pppp.zhimesh.admin.."
                )
                .because("Indexing execution belongs to zhimesh-knowledge-core and must never depend on zhimesh-common or chat")
                .check(productionClasses);
    }

    @Test
    void knowledgeDomainMustNotDependOnCommonOrChatDomain() {
        noClasses()
                .that().resideInAPackage("com.pppp.zhimesh.knowledge..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.pppp.zhimesh.common..",
                        "com.pppp.zhimesh.chat..",
                        "com.pppp.zhimesh.admin.."
                )
                .because("Knowledge module must never depend on zhimesh-common, chat, or admin (zero exemptions)")
                .check(productionClasses);
    }

    @Test
    void coreDomainsMustNotDependOnKnowledgeDomain() {
        noClasses()
                .that().resideInAnyPackage("com.pppp.zhimesh.platform..", "com.pppp.zhimesh.common.platform..", "com.pppp.zhimesh.common.chat..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.pppp.zhimesh.knowledge..",
                        "com.pppp.zhimesh.common.knowledge.."
                )
                .because("Core domains must access knowledge only through zhimesh-contract Ports or shared platform abstractions (zero exemptions)")
                .check(productionClasses);
    }

    @Test
    void commonTopLevelPackagesMustBeRegisteredInArchitectureDoc() throws IOException {
        Path repoRoot = resolveRepoRoot();
        Path architectureDoc = repoRoot.resolve("docs/ARCHITECTURE.md");
        assertThat(architectureDoc).exists();

        Set<String> registered = new TreeSet<>();
        for (String line : Files.readAllLines(architectureDoc)) {
            Matcher matcher = REGISTERED_PKG_ROW.matcher(line);
            if (matcher.find()) {
                registered.add(matcher.group(1));
            }
        }
        assertThat(registered)
                .as("Registered com.pppp.zhimesh.common.<domain> rows in docs/ARCHITECTURE.md")
                .isNotEmpty();

        Set<String> bytecodeTopPackages = new TreeSet<>();
        for (JavaClass clazz : productionClasses) {
            String pkg = clazz.getPackageName();
            if (pkg.equals("com.pppp.zhimesh.common")) {
                bytecodeTopPackages.add("(root)");
            } else if (pkg.startsWith(COMMON_PREFIX)) {
                String rest = pkg.substring(COMMON_PREFIX.length());
                int dot = rest.indexOf('.');
                bytecodeTopPackages.add(dot >= 0 ? rest.substring(0, dot) : rest);
            }
        }
        assertThat(bytecodeTopPackages)
                .as("Every top-level package under com.pppp.zhimesh.common must be registered in docs/ARCHITECTURE.md")
                .isSubsetOf(registered);

        Path commonSrc = repoRoot.resolve("server/zhimesh-common/src/main/java/com/pppp/zhimesh/common");
        assertThat(commonSrc).isDirectory();
        Set<String> sourceTopEntries = new TreeSet<>();
        try (Stream<Path> children = Files.list(commonSrc)) {
            children.forEach(path -> sourceTopEntries.add(path.getFileName().toString()));
        }
        assertThat(sourceTopEntries)
                .as("Top-level entries in zhimesh-common source tree must match registered domains in docs/ARCHITECTURE.md")
                .isEqualTo(registered);
    }

    @Test
    void publicControllersMustNotAccessMappersDirectly() {
        noClasses()
                .that().resideInAnyPackage("com.pppp.zhimesh.chat.controller..", "com.pppp.zhimesh.admin.controller..")
                .should().dependOnClassesThat().resideInAPackage("..mapper..")
                .because("Public core controllers must go through service facades and never access MyBatis mappers directly (R4)")
                .check(productionClasses);
    }

    @Test
    void platformLlmPackageMustNotDependOnChatServicesOrMappers() {
        noClasses()
                .that().resideInAPackage("com.pppp.zhimesh.common.platform.llm..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.pppp.zhimesh.common.chat.service..",
                        "com.pppp.zhimesh.common.chat.mapper..",
                        "com.pppp.zhimesh.chat..",
                        "com.pppp.zhimesh.admin.."
                )
                .because("platform.llm collaborators must stay decoupled from chat services, mappers, and controllers (R4)")
                .check(productionClasses);
    }

    @Test
    void characterChatFacadeMustNotDependOnMappersDirectly() {
        noClasses()
                .that().haveFullyQualifiedName("com.pppp.zhimesh.common.chat.character.CharacterChatService")
                .or().haveFullyQualifiedName("com.pppp.zhimesh.common.chat.character.CharacterChatRetrievalService")
                .or().haveFullyQualifiedName("com.pppp.zhimesh.common.chat.character.CharacterChatCheckpointCoordinator")
                .or().haveFullyQualifiedName("com.pppp.zhimesh.common.chat.character.CharacterChatAgenticAssembler")
                .should().dependOnClassesThat().resideInAPackage("..mapper..")
                .because("CharacterChatService and its orchestration collaborators must delegate DB mapper access to CharacterChatPersistenceService or domain services (R4)")
                .check(productionClasses);
    }

    @Test
    void mavenModuleDependenciesEnforceKnowledgePhysicalIndependence() throws IOException {
        Path serverRoot = resolveRepoRoot().resolve("server");
        for (String module : java.util.List.of("zhimesh-platform-core", "zhimesh-knowledge-core",
                "zhimesh-knowledge", "zhimesh-indexing-worker")) {
            String pom = Files.readString(serverRoot.resolve(module).resolve("pom.xml"));
            assertThat(pom)
                    .as("%s must not depend on zhimesh-common", module)
                    .doesNotContain("<artifactId>zhimesh-common</artifactId>");
        }
        for (String coreBizModule : java.util.List.of("zhimesh-common", "zhimesh-chat", "zhimesh-admin")) {
            String pom = Files.readString(serverRoot.resolve(coreBizModule).resolve("pom.xml"));
            assertThat(pom)
                    .as("%s must not depend on zhimesh-knowledge-core or zhimesh-knowledge", coreBizModule)
                    .doesNotContain("<artifactId>zhimesh-knowledge-core</artifactId>")
                    .doesNotContain("<artifactId>zhimesh-knowledge</artifactId>");
        }
        String bootstrapPom = Files.readString(serverRoot.resolve("zhimesh-bootstrap/pom.xml"));
        assertThat(bootstrapPom)
                .as("zhimesh-bootstrap must never depend on zhimesh-knowledge (internal HTTP controllers)")
                .doesNotContain("<artifactId>zhimesh-knowledge</artifactId>");
    }

    private static Path resolveRepoRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.exists(current.resolve("docs/ARCHITECTURE.md"))
                    && Files.exists(current.resolve("server/pom.xml"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("Unable to locate repository root containing docs/ARCHITECTURE.md");
    }
}
