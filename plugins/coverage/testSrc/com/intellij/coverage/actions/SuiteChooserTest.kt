// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage.actions

import com.intellij.coverage.CoverageSuite
import com.intellij.coverage.coverageIntegrationFixture
import com.intellij.coverage.coverageProjectFixture
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.CheckboxTree
import com.intellij.ui.CheckedTreeNode
import com.intellij.util.containers.TreeTraversal
import com.intellij.util.ui.tree.TreeUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.TimeUnit

private const val TIMEOUT_MS = 20_000L

@TestApplication
class SuiteChooserTest {
  companion object {
    private val projectFixture = coverageProjectFixture()
  }

  private val coverage by coverageIntegrationFixture(projectFixture)
  private val project get() = projectFixture.get()

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test chooser dialog includes registered suites`(): Unit = runBlocking {
    coverage.assertNoSuites()

    val ijSuite = coverage.loadIJSuite().suites[0]
    val jacocoSuite = coverage.loadJaCoCoSuite().suites[0]
    val xmlSuite = coverage.loadXMLSuite().suites[0]
    registerSuite(ijSuite)
    registerSuite(jacocoSuite)
    registerSuite(xmlSuite)

    val dialog = openChooserDialog()

    val suites = collectSuiteStates(dialog)
    Assertions.assertEquals(3, suites.size)
    Assertions.assertTrue(ijSuite in suites)
    Assertions.assertFalse(suites[ijSuite]!!)
    Assertions.assertTrue(jacocoSuite in suites)
    Assertions.assertFalse(suites[jacocoSuite]!!)
    Assertions.assertTrue(xmlSuite in suites)
    Assertions.assertFalse(suites[xmlSuite]!!)

    closeDialog(dialog)
    unregisterCoverageSuite(ijSuite)
    unregisterCoverageSuite(xmlSuite)
    unregisterCoverageSuite(jacocoSuite)
    coverage.assertNoSuites()
  }

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test chooser dialog includes opened suites selected`(): Unit = runBlocking {
    coverage.assertNoSuites()
    val ijBundle = coverage.loadIJSuite()
    val ijSuite = ijBundle.suites[0]
    registerSuite(ijSuite)
    coverage.openSuiteAndWait(ijBundle)

    val xmlBundle = coverage.loadXMLSuite()
    val xmlSuite = xmlBundle.suites[0]
    registerSuite(xmlSuite)

    val dialog = openChooserDialog()

    val suites = collectSuiteStates(dialog)
    Assertions.assertEquals(2, suites.size)
    Assertions.assertTrue(ijSuite in suites)
    Assertions.assertTrue(suites[ijSuite]!!)
    Assertions.assertTrue(xmlSuite in suites)
    Assertions.assertFalse(suites[xmlSuite]!!)

    coverage.closeSuite(ijBundle)
    closeDialog(dialog)
    unregisterCoverageSuite(ijSuite)
    unregisterCoverageSuite(xmlSuite)
    coverage.assertNoSuites()
  }

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test suite chooser opens checked suite`(): Unit = runBlocking {
    coverage.assertNoSuites()
    val ijSuite = coverage.loadIJSuite().suites[0]
    registerSuite(ijSuite)

    val dialog = openChooserDialog()
    collectSuiteNodes(dialog)[ijSuite]!!.isChecked = true

    withContext(Dispatchers.EDT) {
      coverage.waitSuiteProcessing {
        WriteIntentReadAction.run {
          dialog.doOKAction()
        }
      }
    }

    val currentBundle = coverage.manager.currentSuitesBundle
    Assertions.assertEquals(1, currentBundle.suites.size)
    Assertions.assertTrue(ijSuite in currentBundle.suites)

    closeDialog(dialog)
    unregisterCoverageSuite(ijSuite)
    coverage.assertNoSuites()
  }

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test suite chooser opens all checked suites`(): Unit = runBlocking {
    coverage.assertNoSuites()
    val ijSuite = coverage.loadIJSuite().suites[0]
    registerSuite(ijSuite)

    val xmlSuite = coverage.loadXMLSuite().suites[0]
    registerSuite(xmlSuite)

    val dialog = openChooserDialog()
    val suiteNodes = collectSuiteNodes(dialog)
    suiteNodes[ijSuite]!!.isChecked = true
    suiteNodes[xmlSuite]!!.isChecked = true

    withContext(Dispatchers.EDT) {
      coverage.waitSuiteProcessing {
        WriteIntentReadAction.run {
          dialog.doOKAction()
        }
      }
    }

    val bundles = coverage.manager.activeSuites()
    Assertions.assertEquals(2, bundles.size)
    val allSuites = bundles.flatMap { it.suites.toList() }
    Assertions.assertEquals(2, allSuites.size)
    Assertions.assertTrue(ijSuite in allSuites)
    Assertions.assertTrue(xmlSuite in allSuites)

    for (bundle in bundles) {
      coverage.closeSuite(bundle)
    }

    closeDialog(dialog)
    unregisterCoverageSuite(ijSuite)
    unregisterCoverageSuite(xmlSuite)
    coverage.assertNoSuites()
  }

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test chooser dialog closes suites if not selected`(): Unit = runBlocking {
    coverage.assertNoSuites()
    val ijBundle = coverage.loadIJSuite()
    val ijSuite = ijBundle.suites[0]
    registerSuite(ijSuite)
    coverage.openSuiteAndWait(ijBundle)

    val dialog = openChooserDialog()
    val suiteNodes = collectSuiteNodes(dialog)
    suiteNodes[ijSuite]!!.isChecked = false

    withContext(Dispatchers.EDT) {
      WriteIntentReadAction.run {
        dialog.doOKAction()
      }
    }

    val bundles = coverage.manager.activeSuites()
    Assertions.assertTrue(bundles.isEmpty())

    closeDialog(dialog)
    unregisterCoverageSuite(ijSuite)
    coverage.assertNoSuites()
  }

  @Test
  @Timeout(value = TIMEOUT_MS, unit = TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  fun `test no coverage action closes all opened suites`(): Unit = runBlocking {
    coverage.assertNoSuites()
    val ijBundle = coverage.loadIJSuite()
    val ijSuite = ijBundle.suites[0]
    registerSuite(ijSuite)
    coverage.openSuiteAndWait(ijBundle)

    Assertions.assertFalse(coverage.manager.activeSuites().isEmpty())

    withContext(Dispatchers.EDT) {
      val dialog = CoverageSuiteChooserDialog(project)
      dialog.NoCoverageAction().doAction(null)
      closeDialog(dialog)
    }

    unregisterCoverageSuite(ijSuite)
    coverage.assertNoSuites()
  }

  private suspend fun openChooserDialog(): CoverageSuiteChooserDialog =
    withContext(Dispatchers.EDT) { return@withContext CoverageSuiteChooserDialog(project) }

  private suspend fun closeDialog(dialog: CoverageSuiteChooserDialog) {
    withContext(Dispatchers.EDT) {
      Disposer.dispose(dialog.disposable)
    }
  }

  private fun collectSuiteNodes(dialog: CoverageSuiteChooserDialog): Map<CoverageSuite, CheckedTreeNode> {
    val tree = dialog.preferredFocusedComponent as CheckboxTree
    return TreeUtil.treeTraverser(tree).traverse(TreeTraversal.PRE_ORDER_DFS).toList()
      .filterIsInstance<CheckedTreeNode>()
      .filter { it.userObject is CoverageSuite }
      .associateBy { it.userObject as CoverageSuite }
  }

  private fun collectSuiteStates(dialog: CoverageSuiteChooserDialog): Map<CoverageSuite, Boolean> =
    collectSuiteNodes(dialog).mapValues { it.value.isChecked }

  private fun registerSuite(suite: CoverageSuite) {
    // Use 'presentableName' parameter to avoid report file deletion
    coverage.manager.addCoverageSuite(suite, suite.presentableName)
  }

  private fun unregisterCoverageSuite(suite: CoverageSuite) = coverage.manager.unregisterCoverageSuite(suite)
}
