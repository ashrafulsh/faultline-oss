package dev.faultline.inventory.domain;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public record Need(String name, int minUp, List<Node.Ref> providers) {

  private static final int MOST_GROUPS = 20;
  private static final int MOST_PROVIDERS = 100;
  private static final int LONGEST_NAME = 80;

  public Need {
    name = name == null ? "" : name.strip();
    providers = List.copyOf(providers);
  }

  public static Map<String, String> faults(Node.Ref dependent, List<Need> needs) {
    Map<String, String> faults = new LinkedHashMap<>();
    if (needs.size() > MOST_GROUPS) {
      faults.put("groups", "may have 20 groups");
      return faults;
    }
    Set<String> names = new HashSet<>();
    Set<Node.Ref> seen = new HashSet<>();
    for (int number = 0; number < needs.size(); number++) {
      Need need = needs.get(number);
      String place = "groups/" + number + "/";
      if (need.name.isBlank() || !ServicePlan.isLine(need.name, LONGEST_NAME)) {
        faults.put(place + "name", "must have 1 to 80 characters in one line");
      } else if (!names.add(need.name)) {
        faults.put(place + "name", "is the name of another group too");
      }
      need.sizeFaults(place, faults);
      need.providerFaults(place + "providers/", dependent, seen, faults);
    }
    return faults;
  }

  private void sizeFaults(String place, Map<String, String> faults) {
    if (providers.isEmpty() || providers.size() > MOST_PROVIDERS) {
      faults.put(place + "providers", "must have 1 to 100 providers");
    } else if (minUp < 1 || minUp > providers.size()) {
      faults.put(place + "minUp", "must be between 1 and " + providers.size());
    }
  }

  private void providerFaults(
      String place, Node.Ref dependent, Set<Node.Ref> seen, Map<String, String> faults) {
    for (int number = 0; number < providers.size(); number++) {
      Node.Ref provider = providers.get(number);
      if (provider.equals(dependent)) {
        faults.put(place + number, "nothing depends on itself");
      } else if (dependent.type() == Node.Type.RESOURCE && provider.type() == Node.Type.SERVICE) {
        faults.put(place + number, "a resource cannot depend on a service");
      } else if (!seen.add(provider)) {
        faults.put(place + number, "stands in these groups twice");
      }
    }
  }
}
