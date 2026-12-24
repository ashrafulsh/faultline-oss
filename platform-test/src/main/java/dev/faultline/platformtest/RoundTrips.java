package dev.faultline.platformtest;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;

public final class RoundTrips implements BeanPostProcessor {

  private static final String TENANT_SETTING = "set_config('app.tenant_id'";

  private final ThreadLocal<List<String>> seen = new ThreadLocal<>();

  public List<String> during(Runnable work) {
    List<String> trips = new ArrayList<>();
    seen.set(trips);
    try {
      work.run();
      return trips;
    } finally {
      seen.remove();
    }
  }

  @Override
  public Object postProcessAfterInitialization(Object bean, String name) {
    return bean instanceof DataSource source ? watching(source, DataSource.class, "") : bean;
  }

  private Object watching(Object target, Class<?> type, String sql) {
    InvocationHandler handler =
        (proxy, method, arguments) -> {
          String text =
              arguments != null && arguments.length > 0 && arguments[0] instanceof String first
                  ? first
                  : sql;
          if (target instanceof Statement && method.getName().startsWith("execute")) {
            count(text);
          }
          Object result = answer(target, method, arguments);
          Class<?> kind = method.getReturnType();
          return Connection.class.isAssignableFrom(kind) || Statement.class.isAssignableFrom(kind)
              ? watching(result, kind, text)
              : result;
        };
    return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
  }

  private void count(String text) {
    if (seen.get() != null && !text.contains(TENANT_SETTING)) {
      seen.get().add(text);
    }
  }

  private static Object answer(Object target, Method method, Object[] arguments) throws Throwable {
    try {
      return method.invoke(target, arguments);
    } catch (InvocationTargetException failed) {
      throw failed.getCause();
    }
  }
}
