// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.codeInsight.mlcompletion

import com.intellij.codeInsight.lookup.impl.LookupImpl
import com.intellij.openapi.application.readAction
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.mlcompletion.prev2calls.AssignmentVisitor
import com.jetbrains.python.codeInsight.mlcompletion.prev2calls.ImportsVisitor
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/codeInsight/mlcompletion/prev2calls")
@Subsystems.CodeInsight
@Layers.Functional
class AssignmentVisitorTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/codeInsight/mlcompletion/prev2calls")

  @Test
  fun testAssignmentVisitorOnePrevCall(): Unit = testAssignmentVisitor(arrayListOf(Pair("numpy", "arange")))
  @Test
  fun testAssignmentVisitorTwoPrevCalls(): Unit = testAssignmentVisitor(arrayListOf(
    Pair("numpy", "arange"),
    Pair("numpy.arange", "reshape")))

  @Test
  fun testAssignmentVisitorTwoDifferentPackages(): Unit = testAssignmentVisitor(arrayListOf(
    Pair("matplotlib", "pyplot"),
    Pair("numpy", "random"),
    Pair("numpy.random", "normal"),
    Pair("matplotlib.pyplot", "hist"),
    Pair("matplotlib.pyplot", "show")))

  @Test
  fun testAssignmentVisitorTwoDifferentImportTypes(): Unit = testAssignmentVisitor(arrayListOf(
    Pair("tensorflow", "contrib"),
    Pair("tensorflow.contrib", "factorization"),
    Pair("tensorflow.contrib.factorization", "KMeans"),
    Pair("tensorflow", "placeholder"),
    Pair("tensorflow", "float32"),
    Pair("tensorflow.contrib.factorization.KMeans", "training_graph"),
    Pair("", "print")))

  @Test
  fun testAssignmentVisitorTwoDifferentKindOfImportsAndPackages(): Unit = testAssignmentVisitor(arrayListOf(
    Pair("tensorflow", "examples"),
    Pair("tensorflow.examples", "tutorials"),
    Pair("tensorflow.examples.tutorials", "mnist"),
    Pair("tensorflow.examples.tutorials.mnist.input_data", "read_data_sets"),
    Pair("numpy", "zeros"),
    Pair("", "range"),
    Pair("tensorflow.examples.tutorials.mnist.input_data.read_data_sets", "train"),
    Pair("tensorflow.examples.tutorials.mnist.input_data.read_data_sets.train", "labels")))

  @Test
  fun testAssignmentVisitorCheckInArguments(): Unit = testAssignmentVisitor(arrayListOf(
    Pair("numpy", "argmax"),
    Pair("tensorflow", "convert_to_tensor"),
    Pair("tensorflow", "nn"),
    Pair("tensorflow.nn", "embedding_lookup"),
    Pair("tensorflow", "equal"),
    Pair("tensorflow", "cast"),
    Pair("tensorflow", "argmax"),
    Pair("tensorflow", "int32"),
    Pair("tensorflow", "reduce_mean"),
    Pair("tensorflow", "cast"),
    Pair("tensorflow", "float32")))

  @Test
  fun testAssignmentVisitorCheckAnotherPackage(): Unit = testAssignmentVisitor(arrayListOf(
    Pair("pandas", "read_csv"),
    Pair("pandas", "compat"),
    Pair("pandas.compat", "StringIO"),
    Pair("pandas.read_csv", "apply")))

  @Test
  fun testAssignmentVisitorCallArgumentsOrder(): Unit = testAssignmentVisitor(arrayListOf(
    Pair("numpy", "arange"),
    Pair("numpy", "maximum"),
    Pair("numpy.arange", "reshape"),
    Pair("numpy", "minimum"),
    Pair("numpy", "absolute"),
    Pair("numpy.arange.reshape", "reshape")))

  @Test
  fun testAssignmentVisitorClassSelfFields(): Unit = testAssignmentVisitor(arrayListOf(
    Pair("numpy", "arange"),
    Pair("numpy.arange", "reshape")))

  @Test
  fun testAssignmentVisitorCallAndReferenceArgumentsOrder(): Unit = testAssignmentVisitor(arrayListOf(
    Pair("elem", "call1"),
    Pair("elem", "field1"),
    Pair("elem.call1", "ref1"),
    Pair("elem.call1.ref1", "call2"),
    Pair("elem", "field2"),
    Pair("elem.call1.ref1.call2", "ref2"),
    Pair("elem.call1.ref1.call2.ref2", "ref3"),
    Pair("elem.call1.ref1.call2.ref2.ref3", "call3")))

  private fun testAssignmentVisitor(expectedPrevCalls: ArrayList<Pair<String, String>>) {
    val lookup = invokeCompletionAndGetLookup()
    timeoutRunBlocking {
      readAction {
        val scope =
          PsiTreeUtil.getParentOfType(lookup.psiElement!!, PyFunction::class.java, PyClass::class.java, PyFile::class.java)!!
        val importsVisitor = ImportsVisitor()
        lookup.psiFile!!.accept(importsVisitor)
        val assignmentsVisitor = AssignmentVisitor(lookup.lookupStart, scope, importsVisitor.fullNames)
        scope.accept(assignmentsVisitor)
        val actualPrevCalls = ArrayList<Pair<String, String>>()
        assignmentsVisitor.arrPrevCalls.forEachIndexed { i, it ->
          actualPrevCalls.add(Pair(it.qualifier, it.reference))
        }
        assertEquals(expectedPrevCalls, actualPrevCalls)
      }
    }
  }

  private fun invokeCompletionAndGetLookup(): LookupImpl {
    py.fixture.configureByFile(py.getTestName(true) + ".py")
    py.fixture.completeBasic()
    return py.fixture.lookup as LookupImpl
  }
}