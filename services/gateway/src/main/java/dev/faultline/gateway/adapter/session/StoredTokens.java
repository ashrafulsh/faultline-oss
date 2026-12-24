package dev.faultline.gateway.adapter.session;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;

final class StoredTokens implements OAuth2AuthorizedClientRepository {

  static @Nullable OAuth2AuthorizedClient of(HttpServletRequest request) {
    HttpSession session = request.getSession(false);
    return session == null
        ? null
        : (OAuth2AuthorizedClient) session.getAttribute(AccessTokens.TOKENS);
  }

  @Override
  @SuppressWarnings("unchecked")
  public <T extends OAuth2AuthorizedClient> @Nullable T loadAuthorizedClient(
      String client, Authentication person, HttpServletRequest request) {
    return (T) of(request);
  }

  @Override
  public void saveAuthorizedClient(
      OAuth2AuthorizedClient tokens,
      Authentication person,
      HttpServletRequest request,
      HttpServletResponse response) {
    request.getSession().setAttribute(AccessTokens.TOKENS, tokens);
  }

  @Override
  public void removeAuthorizedClient(
      String client,
      Authentication person,
      HttpServletRequest request,
      HttpServletResponse response) {
    request.getSession().removeAttribute(AccessTokens.TOKENS);
  }
}
