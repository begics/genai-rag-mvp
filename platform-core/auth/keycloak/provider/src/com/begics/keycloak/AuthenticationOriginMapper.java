package com.begics.keycloak;

import java.util.List;
import org.keycloak.events.Details;
import org.keycloak.models.UserSessionModel;
import org.keycloak.models.ProtocolMapperModel;
import org.keycloak.protocol.oidc.mappers.AbstractOIDCProtocolMapper;
import org.keycloak.protocol.oidc.mappers.OIDCAccessTokenMapper;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.representations.IDToken;

public final class AuthenticationOriginMapper extends AbstractOIDCProtocolMapper
    implements OIDCAccessTokenMapper {
  public static final String PROVIDER_ID = "rag-authentication-origin";

  @Override
  public String getId() {
    return PROVIDER_ID;
  }

  @Override
  public String getDisplayType() {
    return "RAG authentication origin";
  }

  @Override
  public String getDisplayCategory() {
    return TOKEN_MAPPER_CATEGORY;
  }

  @Override
  public String getHelpText() {
    return "Identify local and brokered user sessions for RAG authorization.";
  }

  @Override
  public List<ProviderConfigProperty> getConfigProperties() {
    return List.of();
  }

  @Override
  protected void setClaim(IDToken token, ProtocolMapperModel mapping, UserSessionModel session) {
    boolean brokered = session.getNote(Details.IDENTITY_PROVIDER) != null
        || session.getBrokerUserId() != null || session.getBrokerSessionId() != null;
    token.setOtherClaims("rag_authentication_origin", brokered ? "broker" : "local");
  }
}
