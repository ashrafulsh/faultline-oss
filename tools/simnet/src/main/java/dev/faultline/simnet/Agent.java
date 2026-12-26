package dev.faultline.simnet;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.snmp4j.CommandResponder;
import org.snmp4j.CommandResponderEvent;
import org.snmp4j.MessageDispatcherImpl;
import org.snmp4j.MessageException;
import org.snmp4j.PDU;
import org.snmp4j.mp.MPv3;
import org.snmp4j.mp.StatusInformation;
import org.snmp4j.security.AuthHMAC192SHA256;
import org.snmp4j.security.PrivAES128;
import org.snmp4j.security.SecurityLevel;
import org.snmp4j.security.SecurityModel;
import org.snmp4j.security.SecurityProtocols;
import org.snmp4j.security.USM;
import org.snmp4j.security.UsmUser;
import org.snmp4j.smi.Address;
import org.snmp4j.smi.Null;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.UdpAddress;
import org.snmp4j.smi.VariableBinding;
import org.snmp4j.transport.DefaultUdpTransportMapping;

final class Agent implements CommandResponder, AutoCloseable {

  record Poller(String user, String authentication, String privacy) {}

  private static final long START_OF_2020 = 1_577_836_800;
  private static final int MOST_REPETITIONS = 100;
  private static final int MOST_VALUES = 2_000;
  private static final int FRAME = 256;

  private final DeviceTables tables;
  private final DefaultUdpTransportMapping transport;

  Agent(Element element, UdpAddress address, Poller poller, Clock clock) throws IOException {
    tables = new DeviceTables(element, clock);
    OctetString engine = new OctetString(element.engineId());
    int boots = Math.toIntExact(clock.instant().getEpochSecond() - START_OF_2020);
    USM users = new USM(SecurityProtocols.getInstance().addDefaultProtocols(), engine, boots);
    users.addUser(
        new UsmUser(
            new OctetString(poller.user()),
            AuthHMAC192SHA256.ID,
            new OctetString(poller.authentication()),
            PrivAES128.ID,
            new OctetString(poller.privacy())),
        engine);
    MessageDispatcherImpl dispatcher = new MessageDispatcherImpl();
    dispatcher.addMessageProcessingModel(new MPv3(users));
    dispatcher.addCommandResponder(this);
    transport = new DefaultUdpTransportMapping(address);
    transport.addTransportListener(dispatcher);
    dispatcher.addTransportMapping(transport);
    transport.listen();
  }

  @Override
  public void close() throws IOException {
    transport.close();
  }

  @Override
  public <A extends Address> void processPdu(CommandResponderEvent<A> request) {
    PDU asked = request.getPDU();
    if (asked == null || !asked.isConfirmedPdu() || asked.getType() == PDU.INFORM) {
      return;
    }
    request.setProcessed(true);
    PDU answer = (PDU) asked.clone();
    answer.setType(PDU.RESPONSE);
    answer.setErrorStatus(PDU.noError);
    answer.setErrorIndex(0);
    if (request.getSecurityModel() != SecurityModel.SECURITY_MODEL_USM
        || request.getSecurityLevel() != SecurityLevel.AUTH_PRIV) {
      answer.setErrorStatus(PDU.authorizationError);
    } else if (asked.getType() == PDU.SET) {
      answer.setErrorStatus(PDU.notWritable);
      answer.setErrorIndex(1);
    } else {
      answer.setVariableBindings(answers(asked, request.getMaxSizeResponsePDU() - FRAME));
    }
    send(request, answer);
  }

  private List<VariableBinding> answers(PDU asked, int room) {
    List<? extends VariableBinding> names = asked.getVariableBindings();
    return switch (asked.getType()) {
      case PDU.GET -> each(names, tables::at);
      case PDU.GETNEXT -> each(names, tables::after);
      default -> bulk(asked, room);
    };
  }

  private static List<VariableBinding> each(
      List<? extends VariableBinding> names, Function<OID, VariableBinding> answer) {
    return names.stream().map(VariableBinding::getOid).map(answer).toList();
  }

  private List<VariableBinding> bulk(PDU asked, int room) {
    List<? extends VariableBinding> names = asked.getVariableBindings();
    int once = Math.clamp(asked.getNonRepeaters(), 0, names.size());
    List<VariableBinding> found = new ArrayList<>(each(names.subList(0, once), tables::after));
    List<VariableBinding> row = new ArrayList<>(names.subList(once, names.size()));
    int repetitions = Math.clamp(asked.getMaxRepetitions(), 0, MOST_REPETITIONS);
    for (int turn = 0; turn < repetitions && !hasEnded(row); turn++) {
      row = each(row, tables::after);
      found.addAll(row);
    }
    int size = 0;
    int fits = 0;
    while (fits < Math.min(found.size(), MOST_VALUES)
        && (size += found.get(fits).getBERLength()) <= room) {
      fits++;
    }
    return found.subList(0, fits);
  }

  private static boolean hasEnded(List<VariableBinding> row) {
    return row.stream().allMatch(value -> Null.endOfMibView.equals(value.getVariable()));
  }

  private static <A extends Address> void send(CommandResponderEvent<A> request, PDU answer) {
    try {
      request
          .getMessageDispatcher()
          .returnResponsePdu(
              request.getMessageProcessingModel(),
              request.getSecurityModel(),
              request.getSecurityName(),
              request.getSecurityLevel(),
              answer,
              request.getMaxSizeResponsePDU(),
              request.getStateReference(),
              new StatusInformation());
    } catch (MessageException refused) {
      System.err.println("no answer to " + request.getPeerAddress() + ": " + refused.getMessage());
    }
  }
}
