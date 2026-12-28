package dev.faultline.intake.adapter.out.jdbc;

import dev.faultline.intake.domain.AuthProtocol;
import dev.faultline.intake.domain.KeyExtension;
import dev.faultline.intake.domain.Login;
import dev.faultline.intake.domain.PrivacyProtocol;
import dev.faultline.platform.web.Problems;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;

final class Rows {

  private Rows() {}

  static Instant moment(ResultSet row, String column) throws SQLException {
    return row.getObject(column, OffsetDateTime.class).toInstant();
  }

  static @Nullable Instant momentOrNull(ResultSet row, String column) throws SQLException {
    OffsetDateTime moment = row.getObject(column, OffsetDateTime.class);
    return moment == null ? null : moment.toInstant();
  }

  static Login login(ResultSet row) throws SQLException {
    return new Login(
        row.getString("name"),
        row.getString("user_name"),
        AuthProtocol.valueOf(row.getString("auth_proto")),
        PrivacyProtocol.valueOf(row.getString("priv_proto")),
        KeyExtension.valueOf(row.getString("key_extension")));
  }

  static void unlessTaken(Runnable write) {
    try {
      write.run();
    } catch (DuplicateKeyException taken) {
      String message = String.valueOf(taken.getMessage());
      if (message.contains("credential_profile_name")
          || message.contains("event_source_name")
          || message.contains("tenant_ca_name")) {
        throw Problems.refusal(HttpStatus.CONFLICT, "name-taken", "This name is taken.");
      }
      if (message.contains("source_binding_value") || message.contains("engine_owner_pkey")) {
        throw Problems.refusal(
            HttpStatus.CONFLICT,
            "binding-taken",
            "This engine ID, this community or host name with this address, or this common name of an authority, belongs to a source already.");
      }
      if (message.contains("tenant_ca_own_key")) {
        throw Problems.refusal(
            HttpStatus.CONFLICT,
            "authority-registered",
            "An authority with this key is registered here already. Remove it first.");
      }
      if (message.contains("tenant_ca_proven_key")) {
        throw Problems.refusal(
            HttpStatus.CONFLICT,
            "authority-taken",
            "Another operator has proven this authority. Ask the platform administrator.");
      }
      throw taken;
    }
  }
}
