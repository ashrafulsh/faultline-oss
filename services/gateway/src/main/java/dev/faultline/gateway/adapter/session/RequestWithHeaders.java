package dev.faultline.gateway.adapter.session;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

final class RequestWithHeaders extends HttpServletRequestWrapper {

  private final Map<String, String> own = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
  private final Set<String> dropped = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

  RequestWithHeaders(
      HttpServletRequest request, Map<String, String> own, Collection<String> dropped) {
    super(request);
    this.own.putAll(own);
    this.dropped.addAll(dropped);
  }

  @Override
  public @Nullable String getHeader(String name) {
    if (own.containsKey(name)) {
      return own.get(name);
    }
    return dropped.contains(name) ? null : super.getHeader(name);
  }

  @Override
  public Enumeration<String> getHeaders(String name) {
    if (own.containsKey(name)) {
      return Collections.enumeration(List.of(own.get(name)));
    }
    return dropped.contains(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
  }

  @Override
  public Enumeration<String> getHeaderNames() {
    Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    names.addAll(Collections.list(super.getHeaderNames()));
    names.removeAll(dropped);
    names.addAll(own.keySet());
    return Collections.enumeration(names);
  }
}
