// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.sh.shellcheck;

import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInspection.ex.InspectionProfileImpl;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.CaretModel;
import com.intellij.openapi.project.Project;
import com.intellij.sh.ShTestData;
import com.intellij.sh.backend.shellcheck.ShQuickFixIntention;
import com.intellij.sh.backend.shellcheck.ShShellcheckInspection;
import com.intellij.sh.backend.shellcheck.intention.ShDisableInspectionIntention;
import com.intellij.sh.backend.shellcheck.intention.ShSuppressInspectionIntention;
import com.intellij.sh.settings.ShSettings;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ShShellcheckInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String myTestName;

  @BeforeEach
  void setUp(TestInfo testInfo) throws Exception {
    myTestName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.setTestDataPath(ShTestData.getTestDataPath() + "/shellcheck/");
    InspectionProfileImpl.INIT_INSPECTIONS = true;
    ShShellcheckTestUtil.downloadShellcheck(myFixture.getProject());
    assertTrue(ShShellcheckUtil.isExecutionValidPath(ShSettings.getShellcheckPath(myFixture.getProject())),
               "Failed to download proper shellcheck executable");
  }

  @AfterEach
  void tearDown() {
    InspectionProfileImpl.INIT_INSPECTIONS = false;
  }

  @Test
  public void testSuppressInspection() {
    doTest(ShSuppressInspectionIntention.class);
  }

  @Test
  public void testSuppressSameInspection() {
    doTest(ShSuppressInspectionIntention.class);
  }

  @Test
  public void testQuickFix() {
    doTest(ShQuickFixIntention.class);
  }

  @Test
  public void testDisableInspection() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    configFile();
    ShShellcheckInspection inspectionBefore =
      ReadAction.computeBlocking(() -> ShShellcheckInspection.findShShellcheckInspection(myFixture.getFile()));
    assertThat(inspectionBefore.getDisabledInspections()).isEmpty();
    applyIntentions(ShDisableInspectionIntention.class);
    checkResult();

    ShShellcheckInspection inspectionAfter =
      ReadAction.computeBlocking(() -> ShShellcheckInspection.findShShellcheckInspection(myFixture.getFile()));
    assertThat(inspectionAfter.getDisabledInspections()).isNotEmpty();
    assertThat(inspectionAfter.getDisabledInspections()).containsExactlyInAnyOrder("SC2034", "SC2046");
  }

  private void doTest(Class<? extends IntentionAction> intentionType) {
    configFile();
    applyIntentions(intentionType);
    checkResult();
  }

  private void configFile() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new ShShellcheckInspection());
    myFixture.configureByFile(myTestName + ".sh");
  }

  private void checkResult() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.checkHighlighting(true, false, true);
    myFixture.checkResultByFile(myTestName + ".after.sh");
  }

  private void applyIntentions(Class<? extends IntentionAction> intentionType) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    CaretModel caretModel = myFixture.getEditor().getCaretModel();
    List<HighlightInfo> inspections = myFixture.doHighlighting(HighlightSeverity.WEAK_WARNING);
    while (!inspections.isEmpty()) {
      HighlightInfo inspection = inspections.getFirst();
      EdtTestUtil.runInEdtAndWait(() -> {
        inspection.findRegisteredQuickFix((descriptor, range) -> {
          IntentionAction action = descriptor.getAction();
          if (intentionType.isInstance(action)) {
            caretModel.moveToOffset(range.getStartOffset());
            myFixture.launchAction(action);
          }
          return null;
        });
      });
      inspections = myFixture.doHighlighting(HighlightSeverity.WARNING);
    }
  }
}
