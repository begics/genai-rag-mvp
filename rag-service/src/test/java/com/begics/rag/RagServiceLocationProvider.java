package com.begics.rag;

import com.tngtech.archunit.core.importer.Location;
import com.tngtech.archunit.junit.LocationProvider;
import java.util.Set;

final class RagServiceLocationProvider implements LocationProvider {
  @Override
  public Set<Location> get(Class<?> testClass) {
    return Set.of(Location.of(
        GenaiRagApplication.class.getProtectionDomain().getCodeSource().getLocation()));
  }
}
