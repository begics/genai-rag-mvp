package com.begics.rag.cache;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Encodes embedding vectors for the shared tier as Base64 big-endian floats; still reads legacy JSON arrays. */
final class VectorCodec {
  static final String BINARY_PREFIX = "b64:";

  private VectorCodec() {}

  static String encode(float[] vector) {
    ByteBuffer buffer = ByteBuffer.allocate(vector.length * Float.BYTES).order(ByteOrder.BIG_ENDIAN);
    for (float value : vector) {
      buffer.putFloat(value);
    }
    return BINARY_PREFIX + Base64.getEncoder().encodeToString(buffer.array());
  }

  static float[] decode(String value, ObjectMapper objectMapper) throws JacksonException {
    if (value.startsWith(BINARY_PREFIX)) {
      byte[] bytes = Base64.getDecoder().decode(value.substring(BINARY_PREFIX.length()));
      if (bytes.length % Float.BYTES != 0) {
        throw new IllegalArgumentException("Malformed binary vector length");
      }
      ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
      float[] vector = new float[bytes.length / Float.BYTES];
      for (int i = 0; i < vector.length; i++) {
        vector[i] = buffer.getFloat();
      }
      return vector;
    }
    return objectMapper.readValue(value, float[].class);
  }
}
