package com.begics.rag.security;

import java.util.Map;
import java.util.Set;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

public final class AccessAuthorityMapper {
  private AccessAuthorityMapper() {}

  public static void addFullAccess(Set<GrantedAuthority> authorities, Map<String, Object> claims) {
    authorities.removeIf(authority -> authority.getAuthority().equals("ROLE_FULL_ACCESS"));
    boolean administrator = authorities.stream()
        .anyMatch(authority -> authority.getAuthority().equals("ROLE_ADMIN"));
    if (administrator && "local".equals(claims.get("rag_authentication_origin"))) {
      authorities.add(new SimpleGrantedAuthority("ROLE_FULL_ACCESS"));
    }
  }

  public static void addRealmRoles(Set<GrantedAuthority> authorities, Object realmAccess) {
    if (realmAccess instanceof Map<?, ?> claims && claims.get("roles") instanceof Iterable<?> roles) {
      for (Object role : roles) {
        if (role instanceof String name && name.matches("[A-Za-z0-9_-]{1,64}")) {
          authorities.add(new SimpleGrantedAuthority("ROLE_" + name.toUpperCase(java.util.Locale.ROOT)));
        }
      }
    }
  }
}
