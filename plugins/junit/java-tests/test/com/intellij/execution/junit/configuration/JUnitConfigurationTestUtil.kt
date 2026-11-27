// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.junit.configuration

import com.intellij.execution.actions.RunConfigurationProducer
import com.intellij.execution.junit.JUnitConfiguration
import com.intellij.execution.testframework.AbstractJavaTestConfigurationProducer
import com.intellij.java.execution.ConfigurationTestFixture
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.ReadAction
import com.intellij.psi.PsiElement
import com.intellij.testFramework.MapDataContext
import com.intellij.testFramework.common.BazelTestUtil
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull

/**
 * The JUnit configuration helpers of the tests on [ConfigurationTestFixture].
 */
@TestOnly
object JUnitConfigurationTestUtil {
  /**
   * The test data directory of this module, from the Bazel runfiles in a Bazel test.
   */
  @JvmStatic
  fun testDataPath(): String {
    if (BazelTestUtil.isUnderBazelTest) {
      return BazelTestUtil.getFileFromBazelRuntime("@community//plugins/junit/java-tests:testData").toString()
    }
    return PathManager.getCommunityHomePath() + "/plugins/junit/java-tests/testData"
  }

  /**
   * Creates a JUnit configuration for [psiElement] with the producer [producerClass], and fails when the producer gives none.
   */
  @JvmStatic
  fun createJUnitConfiguration(
    fixture: ConfigurationTestFixture,
    psiElement: PsiElement,
    producerClass: Class<out AbstractJavaTestConfigurationProducer<*>>,
    dataContext: MapDataContext,
  ): JUnitConfiguration {
    val context = fixture.createContext(psiElement, dataContext)
    val producer: RunConfigurationProducer<*> = RunConfigurationProducer.getInstance(producerClass)
    val fromContext = ReadAction.computeBlocking<_, RuntimeException> { producer.createConfigurationFromContext(context) }
    assertNotNull(fromContext)
    return fromContext!!.configuration as JUnitConfiguration
  }

  @JvmStatic
  fun checkPackage(packageName: String?, configuration: JUnitConfiguration) {
    assertEquals(packageName, configuration.persistentData.packageName)
  }

  @JvmStatic
  fun checkClassName(className: String?, configuration: JUnitConfiguration) {
    assertEquals(className, configuration.persistentData.mainClassName)
  }

  @JvmStatic
  fun checkMethodName(methodName: String?, configuration: JUnitConfiguration) {
    assertEquals(methodName, configuration.persistentData.getMethodName())
  }

  @JvmStatic
  fun checkTestObject(testObjectKey: String?, configuration: JUnitConfiguration) {
    assertEquals(testObjectKey, configuration.persistentData.TEST_OBJECT)
  }
}
