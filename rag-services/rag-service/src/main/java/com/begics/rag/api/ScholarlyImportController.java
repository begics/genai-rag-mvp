package com.begics.rag.api;

import com.begics.rag.contract.ApiModels;
import com.begics.rag.preparation.scholarly.ScholarlyImportService;
import com.begics.rag.service.WorkspaceAccessService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Imports an open-access paper as an upload. 201 when the paper was imported now, 200 when it was already in the
 * workspace. Needs the full-access role: these routes are not in ApiAccessPolicy's open list.
 */
@RestController
@RequestMapping("/api/uploads")
public class ScholarlyImportController {
  private final ScholarlyImportService imports;
  private final WorkspaceAccessService workspaces;

  public ScholarlyImportController(ScholarlyImportService imports, WorkspaceAccessService workspaces) {
    this.imports = imports;
    this.workspaces = workspaces;
  }

  @PostMapping("/arxiv")
  public ResponseEntity<ApiModels.UploadResponse> importArxiv(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.ArxivImportRequest request) {
    UUID workspaceId = workspaces.resolve(authentication, workspace);
    return respond(imports.importArxiv(request.arxivId(), workspaceId, authentication.getName()));
  }

  @PostMapping("/doi")
  public ResponseEntity<ApiModels.UploadResponse> importDoi(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.DoiImportRequest request) {
    UUID workspaceId = workspaces.resolve(authentication, workspace);
    return respond(imports.importDoi(request.doi(), workspaceId, authentication.getName()));
  }

  /** An openly licensed text that catalog search found; the server fetches it again from the catalog itself. */
  @PostMapping("/catalog-text")
  public ResponseEntity<ApiModels.UploadResponse> importCatalogText(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody ApiModels.CatalogTextImportRequest request) {
    UUID workspaceId = workspaces.resolve(authentication, workspace);
    return respond(imports.importCatalogText(request.source(), request.id(), workspaceId, authentication.getName()));
  }

  private static ResponseEntity<ApiModels.UploadResponse> respond(ScholarlyImportService.Result result) {
    return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.upload());
  }
}
