package com.begics.rag.catalog;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import tools.jackson.databind.json.JsonMapper;

/** Answers catalog requests from fixtures and records which addresses were asked. */
final class FakeHttp extends CatalogHttp {
  final List<URI> asked = new ArrayList<>();
  private final Function<URI, String> answers;

  FakeHttp(String body) {
    this(uri -> body);
  }

  FakeHttp(Function<URI, String> answers) {
    super(null, JsonMapper.builder().build());
    this.answers = answers;
  }

  final List<java.util.Map<String, String>> headers = new ArrayList<>();

  @Override
  byte[] bytes(URI uri, String accept, java.util.Map<String, String> sent) {
    headers.add(sent);
    asked.add(uri);
    String body = answers.apply(uri);
    if (body == null) throw new CatalogUnavailableException("answered with status 404");
    return body.getBytes(StandardCharsets.UTF_8);
  }

  String last() {
    return java.net.URLDecoder.decode(asked.getLast().toString(), StandardCharsets.UTF_8);
  }
}
