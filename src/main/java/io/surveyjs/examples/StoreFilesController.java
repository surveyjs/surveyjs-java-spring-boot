package io.surveyjs.examples;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import io.surveyjs.integration.FileStore;
import io.surveyjs.integration.FileStore.StoredFile;
import io.surveyjs.integration.FileType;
import io.surveyjs.security.Permissions;
import io.surveyjs.security.User;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

/**
 * Store Files Separately: POST /api/files stores uploads, GET /api/files/{id} serves them after an access check.
 *
 * <p>Creator's uploads (creator-uploads) post to the same endpoint.
 */
@RestController
public class StoreFilesController {

    private static final long MAX_BYTES = 5L * 1024 * 1024;

    private final JdbcClient jdbc;
    private final FileStore fileStore;

    public StoreFilesController(JdbcClient jdbc, FileStore fileStore) {
        this.jdbc = jdbc;
        this.fileStore = fileStore;
    }

    // #region sjs:store-files.server
    @PostMapping(path = "/api/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public List<String> storeFiles(MultipartHttpServletRequest request) throws IOException {
        List<MultipartFile> files = request.getFiles("files[]");
        if (files.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Upload one or more files in a field named \"files[]\"");
        }
        for (MultipartFile file : files) {
            String problem = file.getSize() > MAX_BYTES ? "Each file must be 5 MB or less"
                    : FileType.detect(file) == null ? file.getOriginalFilename() + " is not a PNG, JPEG, WebP, GIF or PDF file" : null;
            if (problem != null) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, problem);
            }
        }
        List<String> ids = new ArrayList<>();
        for (MultipartFile file : files) {
            // Use a generated storage key and keep the original filename as metadata
            String id = UUID.randomUUID().toString();
            fileStore.write(id, file);
            jdbc.sql("INSERT INTO files (id, name, type) VALUES (?, ?, ?)").params(id, file.getOriginalFilename(), FileType.detect(file)).update();
            ids.add(id);
        }
        // Return IDs in upload order so that each ID can be matched to its file
        return ids;
    }
    // #endregion

    // #region sjs:store-files.download
    @GetMapping("/api/files/{id}")
    public ResponseEntity<Resource> downloadFile(@PathVariable String id, @AuthenticationPrincipal User user) {
        StoredFile file = jdbc.sql("SELECT id, name, type FROM files WHERE id = ?").param(id).query(StoredFile.class).optional().orElse(null);
        // Use the same status for missing and inaccessible files to conceal their existence
        if (file == null || !Permissions.canReadFile(user, file)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }

        // Sandbox the response to block scripts in uploaded documents
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(file.type()))
                .header("X-Content-Type-Options", "nosniff").header("Content-Security-Policy", "sandbox")
                .body(fileStore.read(file));
    }
    // #endregion
}
