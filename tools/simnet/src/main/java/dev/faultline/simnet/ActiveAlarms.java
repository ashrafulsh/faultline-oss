package dev.faultline.simnet;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.snmp4j.mp.SnmpConstants;
import org.snmp4j.smi.Integer32;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.SMIConstants;
import org.snmp4j.smi.TimeTicks;
import org.snmp4j.smi.UnsignedInteger32;
import org.snmp4j.smi.Variable;
import org.snmp4j.smi.VariableBinding;

final class ActiveAlarms {

  record Alarm(OID notification, List<VariableBinding> fields, OctetString raised, String text) {}

  private static final String ALARMS = "1.3.6.1.2.1.118.1.2.2.1.";
  private static final String VARIABLES = "1.3.6.1.2.1.118.1.2.3.1.";
  private static final OID NOTHING = new OID("0.0");
  private static final OctetString EMPTY = new OctetString();

  private final Map<OID, Supplier<Variable>> values;
  private final OctetString engine;
  private final Map<String, List<OID>> rows = new HashMap<>();
  private int last;

  ActiveAlarms(Map<OID, Supplier<Variable>> values, OctetString engine) {
    this.values = values;
    this.engine = engine;
  }

  synchronized void raise(String key, Alarm alarm, TimeTicks ticks) {
    clear(key);
    last++;
    StringBuilder place = new StringBuilder(".0.8");
    for (byte octet : alarm.raised().getValue()) {
      place.append('.').append(octet & 0xff);
    }
    place.append('.').append(last);
    List<VariableBinding> fields = new ArrayList<>();
    fields.add(new VariableBinding(SnmpConstants.sysUpTime, ticks));
    fields.addAll(alarm.fields());
    List<OID> names = new ArrayList<>();
    for (int number = 1; number <= fields.size(); number++) {
      field(names, ".0." + last + "." + number, fields.get(number - 1));
    }
    Variable[] columns = {
      engine,
      new Integer32(0),
      EMPTY,
      EMPTY,
      new UnsignedInteger32(fields.size()),
      alarm.notification(),
      NOTHING,
      new OctetString(alarm.text()),
      NOTHING,
      NOTHING,
      NOTHING
    };
    for (int column = 0; column < columns.length; column++) {
      add(names, ALARMS + (column + 4) + place, columns[column]);
    }
    rows.put(key, names);
  }

  synchronized void clear(String key) {
    rows.getOrDefault(key, List.of()).forEach(values::remove);
    rows.remove(key);
  }

  private void field(List<OID> names, String place, VariableBinding field) {
    int[] typeAndColumn =
        switch (field.getVariable().getSyntax()) {
          case SMIConstants.SYNTAX_TIMETICKS -> new int[] {3, 6};
          case SMIConstants.SYNTAX_INTEGER -> new int[] {4, 7};
          case SMIConstants.SYNTAX_OCTET_STRING -> new int[] {6, 8};
          default -> throw new IllegalArgumentException("no column for " + field);
        };
    add(names, VARIABLES + 2 + place, field.getOid());
    add(names, VARIABLES + 3 + place, new Integer32(typeAndColumn[0]));
    add(names, VARIABLES + typeAndColumn[1] + place, field.getVariable());
  }

  private void add(List<OID> names, String name, Variable value) {
    OID place = new OID(name);
    values.put(place, () -> value);
    names.add(place);
  }
}
