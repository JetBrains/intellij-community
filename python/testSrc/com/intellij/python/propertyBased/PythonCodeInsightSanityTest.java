// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.python.propertyBased;

import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration;
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.util.Pair;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.SkipSlowTestLocally;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.propertyBased.CompletionPolicy;
import com.intellij.testFramework.propertyBased.DeleteRange;
import com.intellij.testFramework.propertyBased.IntentionPolicy;
import com.intellij.testFramework.propertyBased.InvokeCompletion;
import com.intellij.testFramework.propertyBased.InvokeIntention;
import com.intellij.testFramework.propertyBased.MadTestingAction;
import com.intellij.testFramework.propertyBased.MadTestingUtil;
import com.intellij.testFramework.propertyBased.StripTestDataMarkup;
import com.jetbrains.env.PyExecutionFixtureTestTask;
import com.jetbrains.env.PyTaskRunner;
import com.jetbrains.python.PythonLanguage;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.jetCheck.Generator;
import org.jetbrains.jetCheck.PropertyChecker;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VANILLA_2_7;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_10;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_11;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_12_DJANGO;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_13;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_14;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_8_FULL;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_9;
import static com.jetbrains.env.PyTaskRunnerFixtureKt.pyTaskRunnerFixture;

/**
 * @author Ilya.Kazakevich
 */
@SkipSlowTestLocally
@RequiresPyEnvConfiguration
@RunOnEnvironments(envs = {VANILLA_2_7, VENV_3_8_FULL, VENV_3_9, VENV_3_10, VENV_3_11, VENV_3_12_DJANGO, VENV_3_13, VENV_3_14})
public class PythonCodeInsightSanityTest {
  private final TestFixture<PyTaskRunner> runner = pyTaskRunnerFixture();

  /**
   * When this test fail please record its rechecking seed and create stable test providing it to {@link #runActivity(Pair)}
   */
  @Test
  public void testRandomActivity() {
    runActivity(null);
  }

  /**
   * To be fixed by {@link com.jetbrains.python.codeInsight.intentions.PyAnnotateTypesIntention} author @traff
   * Caused by: java.lang.StringIndexOutOfBoundsException: String index out of range: 36
   * at java.lang.String.substring(String.java:1963)
   * at com.intellij.codeInsight.template.TemplateBuilderImpl.buildTemplate(TemplateBuilderImpl.java:221)
   * at com.intellij.codeInsight.template.TemplateBuilderImpl.buildInlineTemplate(TemplateBuilderImpl.java:186)
   * at com.jetbrains.python.codeInsight.intentions.PyAnnotateTypesIntention.startTemplate(PyAnnotateTypesIntention.java:159)
   * at com.jetbrains.python.codeInsight.intentions.PyAnnotateTypesIntention.generateTypeCommentAnnotations(PyAnnotateTypesIntention.java:153)
   * at com.jetbrains.python.codeInsight.intentions.PyAnnotateTypesIntention.annotateTypes(PyAnnotateTypesIntention.java:84)
   */
  @Test
  public void testStringIndexOutOfRange() {
    runActivity(Pair.create(3683007015279203452L, 36));
  }

  @Test
  public void testReparse() {
    runSanityTest(pathAndFixture -> {
      final CodeInsightTestFixture fixture = pathAndFixture.second;
      PropertyChecker.checkScenarios(actionsOnPyFiles(MadTestingUtil::randomEditsWithReparseChecks, fixture,
                                              new File(fixture.getTestDataPath(), "sanity").getPath()));
    });
  }

  @NotNull
  private static Supplier<MadTestingAction> actionsOnPyFiles(@NotNull final Function<PsiFile, Generator<? extends MadTestingAction>> fileActions,
                                                              @NotNull final CodeInsightTestFixture fixture,
                                                              @NotNull final String testDataPath) {

    return MadTestingUtil.actionsOnFileContents(fixture, testDataPath, f -> f.getName().endsWith(".py"), fileActions);
  }

  private void runActivity(@Nullable final Pair<Long, Integer> seedToRepeat) {
    runSanityTest(pathAndFixture -> {
      final CodeInsightTestFixture fixture = pathAndFixture.second;
      MadTestingUtil.enableAllInspections(fixture.getProject(), PythonLanguage.getInstance());
      Function<PsiFile, Generator<? extends MadTestingAction>> fileActions =
        file -> Generator.sampledFrom(new InvokeIntention(file, new IntentionPolicy()),
                                      new InvokeCompletion(file, new CompletionPolicy()),
                                      new StripTestDataMarkup(file),
                                      new DeleteRange(file));

      PropertyChecker.Parameters checker = PropertyChecker.customized();
      if (seedToRepeat != null) {
        checker = checker.recheckingIteration(seedToRepeat.first, seedToRepeat.second);
      }
      checker.checkScenarios(actionsOnPyFiles(fileActions, fixture, pathAndFixture.first));
    });
  }

  private void runSanityTest(@NotNull final Consumer<Pair<String, CodeInsightTestFixture>> test) {

    final String subfolder = "sanity";
    runner.get().run(new PyExecutionFixtureTestTask(subfolder) {
      @Override
      public void runTestOn(@NotNull String sdkHome, @Nullable PythonInterpreter interpreter) {
        ApplicationManager.getApplication().invokeAndWait(() -> {
          final Pair<String, CodeInsightTestFixture> pathAndFixture =
            Pair.create(new File(myFixture.getTestDataPath(), subfolder).getPath(), myFixture);
          test.accept(pathAndFixture);
        });
      }
    });
  }
}
