package dev.faultline.inventory.domain;

import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public record ImportRow(int number, Map<String, String> cells, RowFault fault) {

  private static final Pattern NUMBER = Pattern.compile("\\d{1,5}");

  public String dn() {
    return cell("dn");
  }

  public String parentDn() {
    return cell("parent_dn");
  }

  public Set<String> names() {
    Set<String> names = new HashSet<>(powerUnits());
    needs().ifPresent(names::addAll);
    names.add(dn());
    names.add(parentDn());
    return names;
  }

  Set<String> powerUnits() {
    return list(cell("powered_by"));
  }

  Optional<Set<String>> needs() {
    return Optional.ofNullable(cells.get(ImportFile.NEEDS)).map(ImportRow::list);
  }

  private static Set<String> list(String cell) {
    return Arrays.stream(cell.split(";"))
        .map(String::strip)
        .filter(name -> !name.isEmpty())
        .collect(Collectors.toCollection(LinkedHashSet::new));
  }

  public String serial() {
    return cell("serial");
  }

  public Optional<Endpoint> endpoint() {
    String address = cell("mgmt_address");
    String port = cell("mgmt_port");
    return address.isEmpty() || !port.isEmpty() && !NUMBER.matcher(port).matches()
        ? Optional.empty()
        : Optional.of(Endpoint.of(address, port.isEmpty() ? null : Integer.valueOf(port)));
  }

  Plan plan(Resource before) {
    String kind = cell("kind");
    String role = cell("role");
    String lifecycle = cell("lifecycle");
    Lifecycle usual = before == null ? Lifecycle.PLANNED : before.plan().lifecycle();
    String port = cell("mgmt_port");
    if (!port.isEmpty() && !NUMBER.matcher(port).matches()) {
      throw new WrongRow("validation", "mgmt_port", "must be between 1 and 65535");
    }
    if (cell("mgmt_address").isEmpty() && !port.isEmpty()) {
      throw new WrongRow("validation", "mgmt_address", "must be given when there is a port");
    }
    return new Plan(
        one(Kind.values(), kind, "kind"),
        role.isEmpty() ? null : one(Role.values(), role, "role"),
        cell("name"),
        lifecycle.isEmpty() ? usual : Lifecycle.of(lifecycle).orElse(null),
        cell("vendor"),
        cell("model"),
        serial(),
        endpoint().orElse(null),
        before == null ? Map.of() : before.plan().planned());
  }

  private static <E extends Enum<E>> E one(E[] values, String word, String column) {
    return Arrays.stream(values)
        .filter(value -> value.name().equals(word))
        .findFirst()
        .orElseThrow(
            () -> new WrongRow("validation", column, "must be one of " + Arrays.toString(values)));
  }

  private String cell(String column) {
    return cells.getOrDefault(column, "");
  }
}
