// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python

import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.test.env.common.PredefinedPyEnvironments
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.env.PyExecutionFixtureTestTask
import com.jetbrains.env.pyTaskRunnerFixture
import com.jetbrains.env.reloadInstalledPackages
import com.jetbrains.python.fixtures.addRealPythonInterpreterForTests
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import java.nio.file.Path

@RunOnEnvironments(PredefinedPyEnvironments.VENV_3_11)
class PyTensorFlowTest {
  private val runner by pyTaskRunnerFixture()

  @Test
  fun submoduleResolveAndCompletion() {
    runner.run(TensorFlowModulesTask())
  }

  private class TensorFlowModulesTask : PyExecutionFixtureTestTask("packages/tensorflow") {
    override fun runTestOn(sdkHome: String, interpreter: PythonInterpreter?) {
      // A real interpreter gives the module its installed packages and the bundled stubs, as in the product.
      val projectInterpreter = addRealPythonInterpreterForTests(myFixture.module, Path.of(sdkHome))
      val packages = reloadInstalledPackages(myFixture.project, projectInterpreter)
      assertNotNull(packages.find { it.name.equals("tensorflow", ignoreCase = true) })
      runInEdtAndWait { IndexingTestUtil.waitUntilIndexesAreReady(myFixture.project) }

      myFixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
      myFixture.configureByFile("submodulesExportedAsAttributes.py")
      myFixture.checkHighlighting()
      myFixture.configureByFile("importableSubmoduleExports.py")
      myFixture.checkHighlighting()

      myFixture.configureByText("a.py", "import tensorflow.<caret>")
      assertNotNull(myFixture.completeBasic())
      assertThat(myFixture.lookupElementStrings!!).contains("keras", "summary", "config")
      // TODO enable it back once we fully enable Typeshed stubs for tensorflow
      //assertThat(myFixture.lookupElementStrings!!).doesNotContain("optimizers", "metrics")

      myFixture.configureByText("a.py",
                                """
                                import tensorflow as tf
                                tf.<caret>
                                """.trimIndent())
      myFixture.completeBasic()
      assertThat(myFixture.lookupElementStrings!!).contains("keras", "summary", "config", "optimizers", "metrics")
    }
  }
}
