// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework;

import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.AnnotationOrderRootType;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.RootProvider;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The descriptor of a light module with a module type and an SDK.
 * <p>
 * Two descriptors are equal when they have the same class, the same module type, the same SDK name,
 * and the same class and annotation roots of the SDK.
 * The descriptor keeps the SDK roots that it saw last, so a change of the SDK roots changes the equality.
 * <p>
 * {@code LightPlatformTestCase.createSimpleLightProjectDescriptor} returns the old nested form of this class.
 * This class has no JUnit 3 or JUnit 4 type, so a Jupiter test can create it without {@code junit4}.
 */
public class SdkLightProjectDescriptor extends LightProjectDescriptor {
  private final @NotNull String myModuleTypeId;
  private @Nullable Sdk mySdk;
  private @NotNull Map<OrderRootType, List<String>> mySdkRoots;

  public SdkLightProjectDescriptor(@NotNull String moduleTypeId, @Nullable Sdk sdk) {
    myModuleTypeId = moduleTypeId;
    mySdk = sdk;
    mySdkRoots = new HashMap<>();
    subscribeToRootsChanges();
  }

  @Override
  public @NotNull String getModuleTypeId() {
    return myModuleTypeId;
  }

  @Override
  public @Nullable Sdk getSdk() {
    return mySdk;
  }

  void setSdk(@Nullable Sdk sdk) {
    mySdk = sdk;
    subscribeToRootsChanges();
  }

  private void subscribeToRootsChanges() {
    if (mySdk != null) {
      dumpSdkRoots();
      mySdk.getRootProvider().addRootSetChangedListener(wrapper -> {
        dumpSdkRoots();
      });
    }
  }

  private void dumpSdkRoots() {
    mySdkRoots = new HashMap<>();
    if (mySdk == null) return;
    RootProvider sdkRootProvider = mySdk.getRootProvider();
    OrderRootType[] rootTypes = {OrderRootType.CLASSES, AnnotationOrderRootType.getInstance()};
    for (OrderRootType rootType : rootTypes) {
      String[] myUrls = sdkRootProvider.getUrls(rootType);
      mySdkRoots.put(rootType, Arrays.asList(myUrls));
    }
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (o == null || getClass() != o.getClass()) return false;

    SdkLightProjectDescriptor that = (SdkLightProjectDescriptor)o;

    if (!myModuleTypeId.equals(that.myModuleTypeId)) return false;
    return areJdksEqual(that.getSdk());
  }

  @Override
  public int hashCode() {
    return myModuleTypeId.hashCode();
  }

  private boolean areJdksEqual(Sdk newSdk) {
    if (mySdk == null || newSdk == null) return mySdk == newSdk;
    if (!mySdk.getName().equals(newSdk.getName())) return false;

    RootProvider newSdkRootProvider = newSdk.getRootProvider();
    OrderRootType[] rootTypes = {OrderRootType.CLASSES, AnnotationOrderRootType.getInstance()};
    for (OrderRootType rootType : rootTypes) {
      Set<String> myUrls = new HashSet<>(mySdkRoots.getOrDefault(rootType, Collections.emptyList()));
      Set<String> newUrls = ContainerUtil.newHashSet(newSdkRootProvider.getUrls(rootType));
      if (!myUrls.equals(newUrls)) return false;
    }
    return true;
  }
}
