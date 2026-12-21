package com.begics.rag.api;

import com.begics.rag.contract.ApiModels.PipelineInfoResponse;
import com.begics.rag.service.EvaluationAblation;
import com.begics.rag.service.PipelineInfoService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class PipelineInfoController {
  private final PipelineInfoService pipelineInfo;
  private final EvaluationAblation ablation;

  public PipelineInfoController(PipelineInfoService pipelineInfo, EvaluationAblation ablation) {
    this.pipelineInfo = pipelineInfo;
    this.ablation = ablation;
  }

  @GetMapping("/pipeline-info")
  public ResponseEntity<PipelineInfoResponse> current() {
    var response = ResponseEntity.ok();
    String arm = ablation.activeArm();
    if (!arm.isEmpty()) response.header("X-Rag-Evaluation-Ablation-Arm", arm);
    return response.body(pipelineInfo.current());
  }
}
