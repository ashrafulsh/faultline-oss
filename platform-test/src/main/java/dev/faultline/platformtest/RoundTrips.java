package dev.faultline.platformtest;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.apache.kafka.clients.producer.Producer;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.web.client.RestClient;

public final class RoundTrips implements BeanPostProcessor, ClientHttpRequestInterceptor {

  private static final String TENANT_SETTING = "set_config('app.tenant_id'";

  private static final Set<String> WAITS_FOR_THE_BROKER = Set.of("flush", "commitTransaction");

  private final ThreadLocal<List<String>> seen = new ThreadLocal<>();

  public interface Work<E extends Exception> {
    void run() throws E;
  }

  public <E extends Exception> List<String> during(Work<E> work) throws E {
    List<String> trips = new ArrayList<>();
    seen.set(trips);
    try {
      work.run();
      return trips;
    } finally {
      seen.remove();
    }
  }

  public DataSource watching(DataSource source) {
    return (DataSource) watching(source, DataSource.class, "");
  }

  public <K, V> ProducerFactory<K, V> watching(ProducerFactory<K, V> producers) {
    producers.addPostProcessor(this::watching);
    return producers;
  }

  @Override
  public ClientHttpResponse intercept(
      HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
    count(request.getMethod() + " " + request.getURI());
    return execution.execute(request, body);
  }

  @Override
  public Object postProcessAfterInitialization(Object bean, String name) {
    return switch (bean) {
      case DataSource source -> watching(source);
      case ProducerFactory<?, ?> producers -> watching(producers);
      case RestClient.Builder client -> client.requestInterceptor(this);
      default -> bean;
    };
  }

  @SuppressWarnings("unchecked")
  private <K, V> Producer<K, V> watching(Producer<K, V> producer) {
    InvocationHandler handler =
        (proxy, method, arguments) -> {
          if (WAITS_FOR_THE_BROKER.contains(method.getName())) {
            count("kafka " + method.getName());
          }
          return answer(producer, method, arguments);
        };
    return (Producer<K, V>)
        Proxy.newProxyInstance(
            Producer.class.getClassLoader(), new Class<?>[] {Producer.class}, handler);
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
