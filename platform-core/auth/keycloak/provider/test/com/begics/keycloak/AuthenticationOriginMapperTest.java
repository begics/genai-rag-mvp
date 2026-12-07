package com.begics.keycloak;

import java.lang.reflect.Proxy;
import java.util.Map;
import org.keycloak.models.UserSessionModel;
import org.keycloak.representations.IDToken;

public final class AuthenticationOriginMapperTest {
  public static void main(String[] args) {
    assertOrigin("local", Map.of());
    assertOrigin("broker", Map.of("note", "github"));
    assertOrigin("broker", Map.of("brokerUserId", "github.user"));
    assertOrigin("broker", Map.of("brokerSessionId", "session"));
    assertOrigin("broker", Map.of("note", "other-provider", "brokerUserId", "linked-admin"));
  }

  private static void assertOrigin(String expected, Map<String, String> values) {
    UserSessionModel session = (UserSessionModel) Proxy.newProxyInstance(
        UserSessionModel.class.getClassLoader(), new Class<?>[] {UserSessionModel.class},
        (proxy, method, args) -> switch (method.getName()) {
          case "getNote" -> values.get("note");
          case "getBrokerUserId" -> values.get("brokerUserId");
          case "getBrokerSessionId" -> values.get("brokerSessionId");
          default -> throw new AssertionError("Unexpected call: " + method.getName());
        });
    IDToken token = new IDToken();
    new AuthenticationOriginMapper().setClaim(token, null, session);
    if (!expected.equals(token.getOtherClaims().get("rag_authentication_origin"))) {
      throw new AssertionError("Incorrect authentication origin: " + token.getOtherClaims());
    }
  }
}
