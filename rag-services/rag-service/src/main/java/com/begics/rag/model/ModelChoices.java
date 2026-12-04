package com.begics.rag.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

final class ModelChoices<T> {
  private final String defaultModel;
  private final Map<String, T> models = new LinkedHashMap<>();

  ModelChoices(String defaultModel, String additionalModels, Function<String, T> factory) {
    this.defaultModel = defaultModel;
    add(defaultModel, factory);
    for (String id : additionalModels.split(",")) {
      if (!id.isBlank()) add(id.strip(), factory);
    }
    if (models.size() > 16) throw new IllegalStateException("At most 16 models may be enabled per role");
  }

  private void add(String id, Function<String, T> factory) {
    if (id == null || !id.matches("[A-Za-z0-9][A-Za-z0-9._:/-]{0,199}") || id.contains("://")) {
      throw new IllegalStateException("Invalid configured model ID");
    }
    models.computeIfAbsent(id, factory);
  }

  String defaultModel() { return defaultModel; }

  List<String> ids() { return List.copyOf(models.keySet()); }

  T select(String id) {
    T model = models.get(id == null || id.isBlank() ? defaultModel : id);
    if (model == null) throw new IllegalArgumentException("Model is not enabled for this role");
    return model;
  }
}
