package dev.faultline.platform.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

class TenantTransactionManagerTest {

  @Test
  void connectionIsGivenBackWhenTheTenantCannotBeSet() throws SQLException {
    Connection connection = mock(Connection.class);
    when(connection.prepareStatement(anyString())).thenThrow(new SQLException("gone"));
    DataSource source = mock(DataSource.class);
    when(source.getConnection()).thenReturn(connection);
    var transactions = new TransactionTemplate(new TenantTransactionManager(source));

    assertThatThrownBy(
            () ->
                TenantContext.run(
                    UUID.randomUUID(), () -> transactions.executeWithoutResult(begun -> {})))
        .isInstanceOf(CannotCreateTransactionException.class);

    verify(connection).close();
    assertThat(TransactionSynchronizationManager.hasResource(source)).isFalse();
  }

  @Test
  void missingTenantIsAFaultOfTheCaller() {
    assertThatThrownBy(() -> TenantContext.run(null, () -> {}))
        .isInstanceOf(NullPointerException.class);
  }
}
