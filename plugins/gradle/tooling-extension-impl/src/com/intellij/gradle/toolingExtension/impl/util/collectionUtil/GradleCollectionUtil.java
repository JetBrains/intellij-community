// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.toolingExtension.impl.util.collectionUtil;

import org.gradle.api.Action;
import org.gradle.api.DomainObjectCollection;
import org.gradle.api.PolymorphicDomainObjectContainer;

public final class GradleCollectionUtil {

  public static <T> void configureEach(DomainObjectCollection<? extends T> collection, Action<? super T> action) {
    collection.configureEach(action);
  }

  public static <T, U extends T> void register(
    PolymorphicDomainObjectContainer<T> collection,
    String name,
    Class<U> type,
    Action<? super U> action
  ) {
    collection.register(name, type, action);
  }
}
