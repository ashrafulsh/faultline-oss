package dev.faultline.platform.audit;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

final class Chain {

  static final String START = "0".repeat(64);

  static final String ROW =
      """
      (jsonb_strip_nulls(to_jsonb(e) - 'prev_hash' - 'hash' - 'before' - 'after')
         || case when e.before is null then '{}' else jsonb_build_object('before', e.before) end
         || case when e.after is null then '{}' else jsonb_build_object('after', e.after) end
         || jsonb_build_object('at',
              to_char(e.at at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z" BC')))::text
      """;

  private static final int LONGEST_NUMBER = 200_000;
  private static final TypeReference<Map<String, Object>> FIELDS = new TypeReference<>() {};
  private static final JsonMapper JSON =
      JsonMapper.builder(
              JsonFactory.builder()
                  .streamReadConstraints(
                      StreamReadConstraints.builder().maxNumberLength(LONGEST_NUMBER).build())
                  .build())
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
          .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
          .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
          .build();

  private Chain() {}

  static Map<String, Object> fields(String row) {
    return JSON.readValue(row, FIELDS);
  }

  static String next(String previous, Map<String, ?> entry) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      digest.update(previous.getBytes(StandardCharsets.US_ASCII));
      return HexFormat.of()
          .formatHex(
              digest.digest(JSON.writeValueAsString(entry).getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException missing) {
      throw new IllegalStateException(missing);
    }
  }
}
