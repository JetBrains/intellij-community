// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.DefaultLogger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.testFramework.TestLoggerFactory;
import com.intellij.testFramework.TestLoggerKt;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.RegistryKey;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

@TestApplication
@RegistryKey(key = "ast.loading.filter", value = "true")
public class AstLoadingFilterTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private PsiFileImpl addFile() {
    return (PsiFileImpl)codeInsightFixture.get().addFileToProject(
      "classes.java",
      """
        class A {
          void foo() {}
        }
        class B {}
        """
    );
  }

  private PsiFileImpl addAnotherFile() {
    return (PsiFileImpl)codeInsightFixture.get().addFileToProject(
      "classes2.java",
      """
        class C {
          void foo() {}
        }
        class D {}
        """
    );
  }

  @Test
  public void testDisallowedLoading(@TestDisposable Disposable disposable) throws Exception {
    DefaultLogger.disableStderrDumping(disposable);
    TestLoggerKt.rethrowLoggedErrorsIn(() -> {
      PsiFileImpl file = addFile();
      assertFalse(file.isContentsLoaded());
      assertAstLoadingException(
        () -> ReadAction.computeBlocking(() -> AstLoadingFilter.disallowTreeLoading(
          () -> file.getNode()
        ))
      );
    });
  }

  @Test
  public void testForceAllowLoading(@TestDisposable Disposable disposable) throws Exception {
    DefaultLogger.disableStderrDumping(disposable);
    TestLoggerKt.rethrowLoggedErrorsIn(() -> {
      PsiFileImpl file = addFile();
      assertFalse(file.isContentsLoaded());
      PsiFileImpl anotherFile = addAnotherFile();
      assertFalse(anotherFile.isContentsLoaded());
      assertDoesNotThrow(
        () -> ReadAction.computeBlocking(() -> AstLoadingFilter.disallowTreeLoading(
          () -> AstLoadingFilter.forceAllowTreeLoading(
            file,                                                                 // allow for file
            (ThrowableComputable<?, RuntimeException>)() -> file.getNode()        // access its node -> no exception
          )
        ))
      );
      assertAstLoadingException(
        () -> ReadAction.computeBlocking(() -> AstLoadingFilter.disallowTreeLoading(
          () -> AstLoadingFilter.forceAllowTreeLoading(
            file,                                                                 // allow for file
            (ThrowableComputable<?, RuntimeException>)() -> anotherFile.getNode() // access another file node -> exception
          )
        ))
      );
    });
  }

  private static void assertAstLoadingException(Executable executable) {
    Throwable thrown = assertThrows(Throwable.class, executable);
    while (thrown instanceof TestLoggerFactory.TestLoggerAssertionError && thrown.getCause() != null) {
      thrown = thrown.getCause();
    }
    assertInstanceOf(AstLoadingException.class, thrown);
  }
}
