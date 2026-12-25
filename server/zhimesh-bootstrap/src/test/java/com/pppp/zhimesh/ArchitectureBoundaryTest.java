package com.pppp.zhimesh;

import com.tngtech.archunit.base.DescribedPredicate;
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
 * R1-05 architecture boundary guardrails enforced via ArchUnit.
 *
 * <p>Protects the unidirectional module & domain boundaries:
 * {@code kernel <- contract <- common (platform/chat/knowledge/indexing) <- controllers/bootstrap},
 * prevents new cross-domain leaks into knowledge/indexing internals, and requires every
 * top-level package under {@code com.pppp.zhimesh.common} to be registered in
 * {@code docs/ARCHITECTURE.md}.</p>
 */
class ArchitectureBoundaryTest {

    private static final String COMMON_PREFIX = "com.pppp.zhimesh.common.";
    private static final Pattern REGISTERED_PKG_ROW =
            Pattern.compile("^\\|\\s*`com\\.pppp\\.zhimesh\\.common\\.([a-z][a-z0-9_]*)`\\s*\\|");

    /**
     * Pre-existing knowledge -> chat bridges recorded during R1 (tracked for S6 / post-R1 cleanup).
     * Do NOT add new classes here; only shrink this set.
     */
    private static final Set<String> FROZEN_KNOWLEDGE_TO_CHAT = Set.of(
            "com.pppp.zhimesh.common.knowledge.rag.CompositeRag",
            "com.pppp.zhimesh.common.knowledge.rag.EmbeddingRag",
            "com.pppp.zhimesh.common.knowledge.rag.intent.ContextualQueryRewriter",
            "com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseService",
            "com.pppp.zhimesh.common.knowledge.util.EmbeddingUtil"
    );

    /**
     * Pre-existing core (platform/chat) -> knowledge bridges recorded during R1
     * (shared memory retrieval / Neo4j embedding store / bootstrap lifecycle / legacy QA).
     * Do NOT add new classes here; new core -> knowledge interactions MUST go through zhimesh-contract.
     */
    private static final Set<String> FROZEN_CORE_TO_KNOWLEDGE = Set.of(
            "com.pppp.zhimesh.common.platform.config.Jobs",
            "com.pppp.zhimesh.common.platform.service.Initializer",
            "com.pppp.zhimesh.common.platform.languagemodel.tool.SearchKnowledgeTool",
            "com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext",
            "com.pppp.zhimesh.common.chat.helper.CharacterChatHelper",
            "com.pppp.zhimesh.common.chat.service.CharacterChatService",
            "com.pppp.zhimesh.common.chat.service.CharacterMessageRefEmbeddingService",
            "com.pppp.zhimesh.common.chat.service.CharacterMessageRefMemoryEmbeddingService",
            "com.pppp.zhimesh.common.chat.service.CharacterMessageService",
            "com.pppp.zhimesh.common.chat.service.CharacterService",
            "com.pppp.zhimesh.common.chat.service.KnowledgeBaseQaRecordReferenceService",
            "com.pppp.zhimesh.common.chat.service.LocalAgentService",
            "com.pppp.zhimesh.common.chat.service.embedding.neo4j.CharacterMemoryEmbeddingService",
            "com.pppp.zhimesh.common.chat.service.embedding.neo4j.EpisodicMemoryEmbeddingService",
            "com.pppp.zhimesh.common.chat.workflow.node.knowledgeretrieval.KnowledgeRetrievalNode"
    );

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
                        "com.pppp.zhimesh.common.knowledge.rag..",
                        "com.pppp.zhimesh.common.knowledge.mapper..",
                        "com.pppp.zhimesh.common.knowledge.entity..",
                        "com.pppp.zhimesh.common.knowledge.retrieval..",
                        "com.pppp.zhimesh.common.knowledge.write..",
                        "com.pppp.zhimesh.common.knowledge.remote..",
                        "com.pppp.zhimesh.common.knowledge.config..",
                        "com.pppp.zhimesh.common.knowledge.util..",
                        "com.pppp.zhimesh.common.indexing.."
                )
                .because("Public core controllers must interact with knowledge and indexing only through zhimesh-contract Ports")
                .check(productionClasses);
    }

    @Test
    void coreDomainsMustNotDependOnIndexingDomain() {
        noClasses()
                .that().resideInAnyPackage("com.pppp.zhimesh.common.platform..", "com.pppp.zhimesh.common.chat..")
                .should().dependOnClassesThat().resideInAPackage("com.pppp.zhimesh.common.indexing..")
                .because("Core domains must submit/query indexing work only through IndexingTaskPort in zhimesh-contract")
                .check(productionClasses);
    }

    @Test
    void indexingDomainMustNotDependOnChatDomain() {
        noClasses()
                .that().resideInAPackage("com.pppp.zhimesh.common.indexing..")
                .should().dependOnClassesThat().resideInAPackage("com.pppp.zhimesh.common.chat..")
                .because("Indexing execution belongs to the worker/knowledge side and must not depend on chat")
                .check(productionClasses);
    }

    @Test
    void knowledgeDomainMustNotDependOnChatDomainExceptFrozenLegacy() {
        noClasses()
                .that().resideInAPackage("com.pppp.zhimesh.common.knowledge..")
                .and(notInFrozenTopLevelClasses(FROZEN_KNOWLEDGE_TO_CHAT))
                .should().dependOnClassesThat().resideInAPackage("com.pppp.zhimesh.common.chat..")
                .because("Knowledge domain must not depend on chat domain (only frozen pre-R1 bridges are permitted)")
                .check(productionClasses);
    }

    @Test
    void coreDomainsMustNotAddNewDependenciesOnKnowledgeDomain() {
        noClasses()
                .that().resideInAnyPackage("com.pppp.zhimesh.common.platform..", "com.pppp.zhimesh.common.chat..")
                .and(notInFrozenTopLevelClasses(FROZEN_CORE_TO_KNOWLEDGE))
                .should().dependOnClassesThat().resideInAPackage("com.pppp.zhimesh.common.knowledge..")
                .because("Core domains must access knowledge only through zhimesh-contract Ports (no new legacy bridges allowed)")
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

    private static DescribedPredicate<JavaClass> notInFrozenTopLevelClasses(Set<String> frozenTopLevelFqns) {
        return new DescribedPredicate<>("not in frozen legacy allowlist") {
            @Override
            public boolean test(JavaClass javaClass) {
                String name = javaClass.getName();
                int dollar = name.indexOf('$');
                String topLevel = dollar >= 0 ? name.substring(0, dollar) : name;
                return !frozenTopLevelFqns.contains(topLevel);
            }
        };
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
