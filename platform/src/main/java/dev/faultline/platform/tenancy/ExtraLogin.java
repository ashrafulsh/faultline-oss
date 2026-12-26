package dev.faultline.platform.tenancy;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.jdbc.support.JdbcTransactionManager;

public final class ExtraLogin {

  private ExtraLogin() {}

  public static HikariDataSource of(
      String url, String user, String password, String pool, int connections) {
    HikariDataSource login = new HikariDataSource();
    login.setJdbcUrl(url);
    login.setUsername(user);
    login.setPassword(password);
    login.setPoolName(pool);
    login.setMaximumPoolSize(connections);
    login.setConnectionTimeout(2_000);
    login.setValidationTimeout(1_000);
    login.addDataSourceProperty("connectTimeout", "2");
    login.addDataSourceProperty("socketTimeout", "5");
    login.addDataSourceProperty("logServerErrorDetail", "false");
    return login;
  }

  public static JdbcTransactionManager transactions(BeanFactory beans, String login) {
    return new JdbcTransactionManager(beans.getBean(login, DataSource.class));
  }
}
