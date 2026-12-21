package com.begics.rag.api;

import com.begics.rag.service.DraftVerificationService;
import com.begics.rag.service.WorkspaceAccessService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Checks a draft's claims against the caller's workspace (at most twelve claims, one model call each). */
@RestController
public class DraftVerificationController {
  private final DraftVerificationService verification;
  private final WorkspaceAccessService workspaces;

  public DraftVerificationController(DraftVerificationService verification, WorkspaceAccessService workspaces) {
    this.verification = verification;
    this.workspaces = workspaces;
  }

  public record DraftRequest(@NotBlank @Size(max = 20_000) String text) {}

  @PostMapping("/api/drafts/verify")
  public DraftVerificationService.Report verify(Authentication authentication,
      @RequestHeader(name = "X-Workspace-ID", required = false) String workspace,
      @Valid @RequestBody DraftRequest request) {
    UUID workspaceId = workspaces.resolve(authentication, workspace);
    return verification.verify(request.text(), workspaceId);
  }
}
