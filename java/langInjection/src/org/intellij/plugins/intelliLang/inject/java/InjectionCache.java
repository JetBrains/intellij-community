// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.intelliLang.inject.java;

import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.util.CachedValue;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.psi.util.PsiModificationTracker;
import org.intellij.plugins.intelliLang.Configuration;
import org.intellij.plugins.intelliLang.ConfigurationCache;
import org.intellij.plugins.intelliLang.inject.InjectorUtils;
import org.intellij.plugins.intelliLang.inject.LanguageInjectionSupport;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

@Service(Service.Level.PROJECT)
public final class InjectionCache {
  private final CachedValue<Set<String>> myAnnoIndex;
  private final ConfigurationCache<Set<String>> myXmlIndex;
  private final Project myProject;

  public InjectionCache(@NotNull Project project) {
    Configuration configuration = Configuration.getProjectInstance(project);
    myProject = project;
    myXmlIndex = new ConfigurationCache<>(configuration, () -> InjectorUtils.buildPlaceStringIndex(configuration, JavaLanguageInjectionSupport.JAVA_SUPPORT_ID));
    myAnnoIndex = CachedValuesManager.getManager(project).createCachedValue(() -> {
      Set<String> result = collectMethodNamesWithLanguage(
        configuration.getAdvancedConfiguration().getLanguageAnnotationClass());
      return new CachedValueProvider.Result<>(result, PsiModificationTracker.MODIFICATION_COUNT, configuration);
    }, false);
  }

  private @NotNull Set<String> collectMethodNamesWithLanguage(String annotationClassName) {
    GlobalSearchScope allScope = GlobalSearchScope.allScope(myProject);
    Set<String> result = new HashSet<>();
    Set<String> processed = new HashSet<>();
    ArrayDeque<String> pending = new ArrayDeque<>();
    pending.add(annotationClassName);
    while (!pending.isEmpty()) {
      String annotationName = pending.removeFirst();
      if (!processed.add(annotationName)) continue;

      Set<String> annotationNames = new HashSet<>();
      for (LanguageInjectionSupport support : LanguageInjectionSupport.EP_NAME.getExtensionList()) {
        support.collectTargetMethodNamesAndMetaAnnotations(myProject, annotationName, allScope, result, annotationNames);
      }
      pending.addAll(annotationNames);
    }
    return result;
  }

  public static InjectionCache getInstance(Project project) {
    return project.getService(InjectionCache.class);
  }

  public Set<String> getAnnoIndex() {
    return myAnnoIndex.getValue();
  }

  public Collection<String> getXmlIndex() {
    return myXmlIndex.getValue();
  }
}
