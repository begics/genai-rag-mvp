package de.begics.documentstore.domain.repository;

import static org.assertj.core.api.Assertions.assertThat;

import de.begics.documentstore.domain.model.WorkspaceMemberRole;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class DocumentStoreStoresIntegrationTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("pgvector/pgvector:pg17")
        .withDatabaseName("document_store")
        .withUsername("document_store")
        .withPassword("document_store");

    private JdbcTemplate jdbc;
    private DocumentStore documents;
    private WorkspaceStore workspaces;

    @BeforeEach
    void createDatabaseSchema() {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
            POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("drop schema public cascade");
        jdbc.execute("create schema public");
        new ResourceDatabasePopulator(new ClassPathResource("db/document-store-integration-schema.sql"))
            .execute(dataSource);
        documents = new DocumentStore(jdbc);
        workspaces = new WorkspaceStore(jdbc);
    }

    @Test
    void scopesDocumentReadsAndDeletesToTheWorkspace() {
        UUID workspace = createWorkspace("A");
        UUID other = createWorkspace("B");
        UUID documentId = UUID.randomUUID();
        jdbc.update("insert into documents (id, source, workspace_id, document_type) values (?, 'a.pdf', ?, 'pdf')",
            documentId, workspace);
        jdbc.update("insert into chunks (id, document_id, content) values (?, ?, 'text')", UUID.randomUUID(), documentId);

        assertThat(documents.findByWorkspaceId(workspace)).singleElement()
            .satisfies(d -> assertThat(d.documentType()).isEqualTo("pdf"));
        assertThat(documents.findByIdAndWorkspaceId(documentId, other)).isEmpty();
        assertThat(documents.delete(documentId, other)).isFalse();
        assertThat(documents.delete(documentId, workspace)).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from chunks", Integer.class)).isZero();
    }

    @Test
    void managesMembersAndIgnoresDuplicates() {
        UUID workspace = createWorkspace("Team");
        assertThat(workspaces.addMember(workspace, "owner", WorkspaceMemberRole.OWNER)).isPresent();
        assertThat(workspaces.addMember(workspace, "owner", WorkspaceMemberRole.MEMBER)).isEmpty();
        assertThat(workspaces.addMember(workspace, "bob", WorkspaceMemberRole.MEMBER)).isPresent();

        assertThat(workspaces.countOwners(workspace)).isEqualTo(1);
        assertThat(workspaces.findMembers(workspace)).hasSize(2);
        assertThat(workspaces.removeMember(workspace, "bob")).isTrue();
        assertThat(workspaces.removeMember(workspace, "bob")).isFalse();
        assertThat(workspaces.rename(workspace, "Renamed")).isTrue();
        assertThat(workspaces.findById(workspace)).get().extracting("name").isEqualTo("Renamed");
    }

    private UUID createWorkspace(String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into workspaces (id, name) values (?, ?)", id, name);
        return id;
    }
}
