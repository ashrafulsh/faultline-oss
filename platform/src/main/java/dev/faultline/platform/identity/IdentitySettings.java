package dev.faultline.platform.identity;

import java.net.URL;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("faultline.identity")
record IdentitySettings(String issuer, URL keys) {}
