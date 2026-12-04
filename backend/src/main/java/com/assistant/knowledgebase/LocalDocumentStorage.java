package com.assistant.knowledgebase;

import com.assistant.config.AppProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Stores PDFs on local disk at {@code {root}/{organizationId}/{documentId}.pdf}. Paths are
 * built only from server-generated UUIDs, never from the uploaded filename, so a crafted
 * filename cannot escape the storage folder.
 */
@Component
public class LocalDocumentStorage implements DocumentStorage {

    private final Path root;

    public LocalDocumentStorage(AppProperties props) {
        this.root = Paths.get(props.storage().root()).toAbsolutePath().normalize();
    }

    @Override
    public void store(UUID organizationId, UUID documentId, byte[] content) throws IOException {
        Path path = pathFor(organizationId, documentId);
        Files.createDirectories(path.getParent());
        Files.write(path, content);
    }

    @Override
    public void delete(UUID organizationId, UUID documentId) throws IOException {
        Files.deleteIfExists(pathFor(organizationId, documentId));
    }

    @Override
    public boolean exists(UUID organizationId, UUID documentId) {
        return Files.exists(pathFor(organizationId, documentId));
    }

    @Override
    public byte[] read(UUID organizationId, UUID documentId) throws IOException {
        return Files.readAllBytes(pathFor(organizationId, documentId));
    }

    private Path pathFor(UUID organizationId, UUID documentId) {
        return root.resolve(organizationId.toString()).resolve(documentId + ".pdf");
    }
}
