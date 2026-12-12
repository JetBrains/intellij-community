// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.action.intellij;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.refactoring.modplan.rename.impl.ModPlanRenameFlow;
import com.intellij.refactoring.rename.inplace.MemberInplaceRenameHandler;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import de.plushnikov.intellij.plugin.LombokTestUtil;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static de.plushnikov.intellij.plugin.LombokFixturesKt.lombokCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class RenameFieldActionTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(LombokTestUtil.LOMBOK_JAVA21_DESCRIPTOR);
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lombokCodeInsightFixture(projectFixture);

  @Test
  public void testFieldRename() {
    renameField();
  }

  @Test
  public void testFieldRenameOnModPlan() {
    Disposable disposable = Disposer.newDisposable();
    try {
      Registry.get("refactoring.rename.modPlan").setValue(true, disposable);
      ModPlanRenameFlow.INSTANCE.failOnLegacyInTests(disposable);
      renameField();
    }
    finally {
      Disposer.dispose(disposable);
    }
  }

  private void renameField() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("Main.java", """
      @lombok.Data
      public class Main {
          private String someString<caret>;

          public static void main(String[] args) {
              final Main main = new Main();
              main.setSomeString("Hello World");
              System.out.println(main.getSomeString());
          }
      }
      """);

    EdtTestUtil.runInEdtAndWait(() -> {
      CodeInsightTestUtil.doInlineRename(new MemberInplaceRenameHandler(), "someString2", myFixture);
    });
    myFixture.checkHighlighting();
    EdtTestUtil.runInEdtAndWait(() -> {
      String text = myFixture.getFile().getText();
      assertTrue(text.contains("main.setSomeString2(\"Hello World\")") && text.contains("main.getSomeString2()"), text);
    });
  }
}
