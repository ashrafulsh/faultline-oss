package dev.faultline.intake;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.faultline.platformtest.HealthContract;
import java.net.ConnectException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;

@ContextConfiguration(initializers = IntakeServices.class)
@TestPropertySource(properties = "faultline.syslog.udp-port=0")
class HealthIT extends HealthContract {

  @Test
  void deviceCannotReachTheHttpPort(@LocalServerPort int port) throws SocketException {
    InetAddress outside =
        NetworkInterface.networkInterfaces()
            .flatMap(NetworkInterface::inetAddresses)
            .filter(address -> address instanceof Inet4Address && !address.isLoopbackAddress())
            .findFirst()
            .orElseThrow();

    assertThatThrownBy(() -> new Socket(outside, port).close())
        .isInstanceOf(ConnectException.class);
  }
}
