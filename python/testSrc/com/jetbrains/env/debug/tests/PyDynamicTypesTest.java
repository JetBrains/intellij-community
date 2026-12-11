// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.debug.tests;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration;
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.common.EditorCaretTestUtil;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.env.PyTaskRunner;
import com.jetbrains.env.debug.tasks.PyDebuggerTask;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.codeInsight.PyCodeInsightSettings;
import com.jetbrains.python.debugger.PyDebuggerOptionsProvider;
import com.jetbrains.python.debugger.PySignatureCacheManagerImpl;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VANILLA_2_7;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_10;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_11;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_12_DJANGO;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_13;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_14;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_8_FULL;
import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_9;
import static com.jetbrains.env.PyTaskRunnerFixtureKt.pyTaskRunnerFixture;

@RequiresPyEnvConfiguration
@RunOnEnvironments(envs = {VANILLA_2_7, VENV_3_8_FULL, VENV_3_9, VENV_3_10, VENV_3_11, VENV_3_12_DJANGO, VENV_3_13, VENV_3_14})
public class PyDynamicTypesTest {
  private final TestFixture<PyTaskRunner> runner = pyTaskRunnerFixture();

  @Test
  public void test1() {
    doTest(runner.get().getTestName() + ".py");
  }

  private void doTest(final String scriptName) {
    runner.get().run(new PyDebuggerTask("/" + "dynamicTypes", scriptName) {

      @Override
      public void before() {
        PyDebuggerOptionsProvider.getInstance(myFixture.getProject()).setSaveCallSignatures(true);
      }

      @Override
      public void doFinally() {
        try {
          PySignatureCacheManagerImpl.CALL_SIGNATURES_ATTRIBUTE.writeAttributeBytes(getVirtualFile(), "".getBytes(StandardCharsets.UTF_8));
        }
        catch (IOException e) {
          //pass
        }
        PyDebuggerOptionsProvider.getInstance(myFixture.getProject()).setSaveCallSignatures(false);
      }

      private VirtualFile getVirtualFile() {
        return StandardFileSystems.local()
          .refreshAndFindFileByPath(
            getTestDataPath() +
            "/dynamicTypes/" +
            scriptName);
      }

      @Override
      public void testing() throws Exception {
        waitForTerminate();

        EdtTestUtil.runInEdtAndWait(() -> {
          myFixture.configureByFile(scriptName);

          EditorTestUtil.setCaretsAndSelection(myFixture.getEditor(), new EditorCaretTestUtil.CaretAndSelectionState(
            List.of(new EditorCaretTestUtil.CaretInfo(new LogicalPosition(0, 6), null)), null));
        });
        IntentionAction action = myFixture.findSingleIntention(PyPsiBundle.message("INTN.insert.docstring.stub"));
        EdtTestUtil.runInEdtAndWait(() -> {
          boolean saved = PyCodeInsightSettings.getInstance().INSERT_TYPE_DOCSTUB;
          try {
            PyCodeInsightSettings.getInstance().INSERT_TYPE_DOCSTUB = true;
            myFixture.launchAction(action);
            myFixture.checkResultByFile("dynamicTypes/" + runner.get().getTestName() + "_after.py");
          } finally {
            PyCodeInsightSettings.getInstance().INSERT_TYPE_DOCSTUB = saved;
          }
        });
      }
    });
  }
}

