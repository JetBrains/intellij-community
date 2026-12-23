// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.breadcrumbs;

import com.intellij.lang.Language;
import org.jetbrains.annotations.NotNull;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

public final class BreadcrumbsUtil {
  public static BreadcrumbsProvider getInfoProvider(@NotNull Language language) {
    // Get the list before computeIfAbsent: its creation takes the extension point lock, which must not be taken under the cache lock.
    List<BreadcrumbsProvider> providers = BreadcrumbsProvider.EP_NAME.getExtensionList();
    Map<Language, BreadcrumbsProvider> providerByLanguage =
      BreadcrumbsProvider.EP_NAME.computeIfAbsent(BreadcrumbsUtil.class, () -> mapLanguagesToProviders(providers));
    while (language != null) {
      BreadcrumbsProvider provider = providerByLanguage.get(language);
      if (provider != null) {
        return provider;
      }
      language = language.getBaseLanguage();
    }
    return null;
  }

  private static @NotNull Map<Language, BreadcrumbsProvider> mapLanguagesToProviders(@NotNull List<BreadcrumbsProvider> providers) {
    Map<Language, BreadcrumbsProvider> result = new IdentityHashMap<>();
    for (BreadcrumbsProvider provider : providers) {
      for (Language language : provider.getLanguages()) {
        result.putIfAbsent(language, provider);
      }
    }
    return result;
  }

  private BreadcrumbsUtil() {
  }
}
