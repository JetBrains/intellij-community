// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.scalarConversion;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.ElementManipulator;
import com.intellij.psi.ElementManipulators;
import com.intellij.psi.PsiFile;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.yaml.psi.YAMLScalar;
import org.jetbrains.yaml.psi.impl.YAMLPlainTextImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.File;
import java.io.IOException;
import java.util.Collection;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class YAMLScalarConversionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  
  private String getTestDataPath() {
    return PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/scalarConversion/data/";
  }

  @Test
  public void testSimple() {
    doTest(YAMLPlainTextImpl.class);
  }

  @Test
  public void testSimpleTwoLines() {
    doTest(YAMLPlainTextImpl.class);
  }
  
  @Test
  public void testRubyCode() {
    doTest(YAMLPlainTextImpl.class);
  }

  private void doTest(Class<? extends YAMLScalar>... notPreserveEols) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile file = myFixture.configureByFile("sampleDocument.yml");

    Collection<YAMLScalar> scalars = ReadAction.computeBlocking(() -> PsiTreeUtil.collectElementsOfType(file, YAMLScalar.class));
    assertEquals(5, scalars.size());

    final String text;
    try {
      text = FileUtil.loadFile(new File(getTestDataPath() + PlatformTestUtil.getTestName(testMethodName, true) + ".txt"), true);
    }
    catch (IOException e) {
      fail(e.toString());
      return;
    }

    for (YAMLScalar scalar : scalars) {
      boolean matchTrimmed = ContainerUtil.exists(notPreserveEols, aClass -> aClass == scalar.getClass());
      
      final ElementManipulator<YAMLScalar> manipulator = ElementManipulators.getManipulator(scalar);
      assertNotNull(manipulator);

      WriteCommandAction.runWriteCommandAction(myFixture.getProject(), ()-> {
        final YAMLScalar newElement = manipulator.handleContentChange(scalar, text);
        assertEquals(newElement.getClass(), scalar.getClass(), newElement.getClass() + ";" + scalar.getClass());
        StringBuilder stringBuilder = new StringBuilder();
        assertTrue(newElement.createLiteralTextEscaper().decode(ElementManipulators.getValueTextRange(newElement), stringBuilder));
        assertEquals(matchTrimmed ? StringUtil.trim(text) : text,
                     stringBuilder.toString(),
                     "Failed at " + scalar.getClass() + " (became " + newElement.getClass() + "): ");
      });
    }
  }
}
