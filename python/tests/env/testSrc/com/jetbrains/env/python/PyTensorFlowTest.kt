// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.projectRoots.SdkModificator
import com.intellij.openapi.roots.OrderRootType
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.buildInterpreterForTestsBlocking
import com.intellij.python.test.env.common.PredefinedPyEnvironments
import com.intellij.util.ThrowableRunnable
import com.jetbrains.env.PyExecutionFixtureTestTask
import com.jetbrains.env.pyTaskRunnerFixture
import com.jetbrains.env.reloadInstalledPackages
import com.jetbrains.python.codeInsight.typing.PyTypeShed.getStubRootForPackage
import com.jetbrains.python.getOrThrow
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection
import com.jetbrains.python.tools.sdkTools.SdkCreationType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@RequiresPyEnvConfiguration
@RunOnEnvironments(PredefinedPyEnvironments.VENV_3_11)
class PyTensorFlowTest {
  private val runner by pyTaskRunnerFixture()

  @Test
  fun submoduleResolveAndCompletion() {
    runner.run(TensorFlowModulesTask())
  }

  private class TensorFlowModulesTask : PyExecutionFixtureTestTask("packages/tensorflow") {
    override fun runTestOn(sdkHome: String, interpreter: PythonInterpreter?) {
      val sdk = createTempSdk(sdkHome, SdkCreationType.SDK_PACKAGES_AND_SKELETONS)
      val packages = reloadInstalledPackages(myFixture.project, sdk.buildInterpreterForTestsBlocking(myFixture.project).getOrThrow())
      assertNotNull(packages.find { it.name.equals("tensorflow", ignoreCase = true) })

      ApplicationManager.getApplication().invokeAndWait(Runnable {
        WriteAction.run<java.lang.RuntimeException?>(ThrowableRunnable {
          val modificator: SdkModificator = sdk.getSdkModificator()
          modificator.addRoot(getStubRootForPackage("tensorflow")!!, OrderRootType.CLASSES)
          modificator.commitChanges()
        })
      })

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
