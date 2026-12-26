package dev.faultline.simnet;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.snmp4j.CommandResponder;
import org.snmp4j.CommandResponderEvent;
import org.snmp4j.MessageDispatcherImpl;
import org.snmp4j.MessageException;
import org.snmp4j.PDU;
import org.snmp4j.mp.StatusInformation;
import org.snmp4j.security.SecurityLevel;
import org.snmp4j.security.SecurityModel;
import org.snmp4j.smi.Address;
import org.snmp4j.smi.Null;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.UdpAddress;
import org.snmp4j.smi.VariableBinding;
import org.snmp4j.transport.DefaultUdpTransportMapping;

final class Agent implements CommandResponder, AutoCloseable {

  private static final int MOST_REPETITIONS = 100;
  private static final int MOST_VALUES = 2_000;
  private static final int FRAME = 256;

  private final Device device;
  private final Element element;
  private volatile DeviceTables tables;
  private final DefaultUdpTransportMapping transport;

  Agent(Element element, Device device, UdpAddress address) throws IOException {
    this.device = device;
    this.element = element;
    tables = new DeviceTables(element, device);
    MessageDispatcherImpl dispatcher = device.dispatcher();
    dispatcher.addCommandResponder(this);
    transport = new DefaultUdpTransportMapping(address);
    transport.addTransportListener(dispatcher);
    dispatcher.addTransportMapping(transport);
    transport.listen();
  }

  DeviceTables tables() {
    return tables;
  }

  void renew() {
    tables = new DeviceTables(element, device);
  }

  @Override
  public void close() throws IOException {
    transport.close();
  }

  @Override
  public <A extends Address> void processPdu(CommandResponderEvent<A> request) {
    PDU asked = request.getPDU();
    if (device.isMuted()
        || asked == null
        || !asked.isConfirmedPdu()
        || asked.getType() == PDU.INFORM) {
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
      case PDU.GET -> each(names, name -> tables.at(name));
      case PDU.GETNEXT -> each(names, name -> tables.after(name));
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
    List<VariableBinding> found =
        new ArrayList<>(each(names.subList(0, once), name -> tables.after(name)));
    List<VariableBinding> row = new ArrayList<>(names.subList(once, names.size()));
    int repetitions = Math.clamp(asked.getMaxRepetitions(), 0, MOST_REPETITIONS);
    for (int turn = 0; turn < repetitions && !hasEnded(row); turn++) {
      row = each(row, name -> tables.after(name));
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
