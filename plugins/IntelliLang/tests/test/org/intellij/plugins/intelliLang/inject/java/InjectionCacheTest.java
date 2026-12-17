// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.intelliLang.inject.java;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.ExtensionTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.plugins.intelliLang.inject.AbstractLanguageInjectionSupport;
import org.intellij.plugins.intelliLang.inject.LanguageInjectionSupport;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class InjectionCacheTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @Test
  public void testAnnotationTypeWithoutQualifiedName() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("X.java", """
      import org.intellij.lang.annotations.Language;

      class X {
        Object o = new Object() {
          @Language("JAVA") @interface Inner {}
        };

        native void foo(@Language("JAVA") String str);
      }""");
    Set<String> index = ReadAction.compute(() -> InjectionCache.getInstance(myFixture.getProject()).getAnnoIndex());
    assertTrue(index.contains("foo"), index.toString());
  }

  @Test
  public void testSearchesDuplicateAnnotationClassesOnce(@TestDisposable Disposable disposable) {
    var fixture = codeInsightFixture.get();
    var annotation = "package org.intellij.lang.annotations; public @interface Language { String value(); }";
    fixture.addFileToProject("one/Language.java", annotation);
    fixture.addFileToProject("two/Language.java", annotation);
    fixture.addClass("class Target { void consume(@org.intellij.lang.annotations.Language(\"JAVA\") String text) {} }");
    ReadAction.run(() -> assertTrue(
      JavaPsiFacade.getInstance(fixture.getProject())
        .findClasses("org.intellij.lang.annotations.Language", GlobalSearchScope.allScope(fixture.getProject())).length >= 2
    ));

    Map<String, Integer> searches = new HashMap<>();
    var names = collectNamesAndCountSearches(fixture, disposable, searches);

    assertTrue(names.contains("consume"), names.toString());
    assertEquals(1, searches.get("org.intellij.lang.annotations.Language"));
  }

  @Test
  public void testSearchesDuplicateMetaAnnotationsOnce(@TestDisposable Disposable disposable) {
    var fixture = codeInsightFixture.get();
    var annotation = """
      package test;
      @org.intellij.lang.annotations.Language("JAVA")
      @Loop
      public @interface SourceCode {}
      """;
    fixture.addFileToProject("one/SourceCode.java", annotation);
    fixture.addFileToProject("two/SourceCode.java", annotation);
    fixture.addClass("package test; @SourceCode public @interface Loop {}");
    fixture.addClass("""
      package test;
      class Target {
        void direct(@SourceCode String text) {}
        void indirect(@Loop String text) {}
      }
      """);
    ReadAction.run(() -> assertEquals(
      2, JavaPsiFacade.getInstance(fixture.getProject()).findClasses("test.SourceCode", GlobalSearchScope.allScope(fixture.getProject())).length
    ));

    Map<String, Integer> searches = new HashMap<>();
    var names = collectNamesAndCountSearches(fixture, disposable, searches);

    assertTrue(names.containsAll(Set.of("direct", "indirect")), names.toString());
    assertEquals(1, searches.get("test.SourceCode"));
    assertEquals(1, searches.get("test.Loop"));
  }

  private static Set<String> collectNamesAndCountSearches(LightJavaCodeInsightTestFixture fixture,
                                                         Disposable disposable,
                                                         Map<String, Integer> searches) {
    var supports = new ArrayList<>(LanguageInjectionSupport.EP_NAME.getExtensionList());
    supports.add(new AbstractLanguageInjectionSupport() {
      @Override
      public @NotNull String getId() {
        return "annotation-search-counter";
      }

      @Override
      public Class<?> @NotNull [] getPatternClasses() {
        return new Class<?>[0];
      }

      @Override
      public void collectTargetMethodNamesAndMetaAnnotations(@NotNull Project project,
                                                             @NotNull String annotationFqn,
                                                             @NotNull GlobalSearchScope scope,
                                                             @NotNull Set<String> methodNames,
                                                             @NotNull Set<String> annotationNames) {
        searches.merge(annotationFqn, 1, Integer::sum);
      }
    });
    ExtensionTestUtil.maskExtensions(LanguageInjectionSupport.EP_NAME, supports, disposable);
    return ReadAction.compute(() -> new InjectionCache(fixture.getProject()).getAnnoIndex());
  }
}
