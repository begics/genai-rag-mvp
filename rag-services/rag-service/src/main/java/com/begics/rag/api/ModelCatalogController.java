package com.begics.rag.api;

import com.begics.rag.contract.ApiModels.ModelCatalogResponse;
import com.begics.rag.service.ModelCatalogService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ModelCatalogController {
  private final ModelCatalogService models;

  public ModelCatalogController(ModelCatalogService models) { this.models = models; }

  @GetMapping("/api/models")
  public ModelCatalogResponse models() { return models.current(); }
}
