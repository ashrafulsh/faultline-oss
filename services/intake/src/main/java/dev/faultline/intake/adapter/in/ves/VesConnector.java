package dev.faultline.intake.adapter.in.ves;

import java.time.Duration;
import java.util.Objects;
import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.Http11NioProtocol;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.apache.tomcat.util.threads.VirtualThreadExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.ssl.SslStoreBundle;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.stereotype.Component;

@Component
public class VesConnector implements WebServerFactoryCustomizer<TomcatServletWebServerFactory> {

  private static final int MOST_CONNECTIONS = 200;
  private static final int WAITING = 50;
  private static final Duration LONGEST_SILENCE = Duration.ofSeconds(10);

  private final Connector connector = new Connector(new Http11NioProtocol());
  private final int fixedPort;

  VesConnector(SslBundles bundles, @Value("${faultline.ves.port}") int port) {
    fixedPort = port;
    connector.setPort(port);
    connector.setScheme("https");
    connector.setSecure(true);
    Http11NioProtocol protocol = (Http11NioProtocol) connector.getProtocolHandler();
    protocol.setSSLEnabled(true);
    protocol.addSslHostConfig(host(bundles.getBundle("syslog").getStores()));
    protocol.setExecutor(new VirtualThreadExecutor("ves-"));
    protocol.setMaxConnections(MOST_CONNECTIONS);
    protocol.setAcceptCount(WAITING);
    protocol.setMaxSwallowSize(0);
    protocol.setConnectionTimeout((int) LONGEST_SILENCE.toMillis());
  }

  private static SSLHostConfig host(SslStoreBundle own) {
    SSLHostConfig host = new SSLHostConfig();
    host.setProtocols("TLSv1.2+TLSv1.3");
    SSLHostConfigCertificate certificate =
        new SSLHostConfigCertificate(host, SSLHostConfigCertificate.Type.UNDEFINED);
    certificate.setCertificateKeystore(Objects.requireNonNull(own.getKeyStore()));
    certificate.setCertificateKeystorePassword("");
    host.addCertificate(certificate);
    return host;
  }

  @Override
  public void customize(TomcatServletWebServerFactory server) {
    server.addAdditionalConnectors(connector);
  }

  public int port() {
    return fixedPort > 0 ? fixedPort : connector.getLocalPort();
  }
}
