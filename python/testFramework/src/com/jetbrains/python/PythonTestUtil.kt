// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.python.community.helpersLocator.PythonHelpersLocator.Companion.getPythonCommunityPath
import org.junit.jupiter.api.Assertions
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.contract


val testDataPath: String
  get() = "${getPythonCommunityPath()}/testData"

/** Checks that [obj] is a [Clazz]. The receiver is the test class, a JUnit 3 `PyTestCase` or a JUnit 6 class. */
@OptIn(ExperimentalContracts::class)
inline fun <reified Clazz> Any.assertInstanceOf(obj: Any?) {
  contract {
    returns() implies (obj is Clazz?)
  }
  Assertions.assertInstanceOf(Clazz::class.java, obj)
}
