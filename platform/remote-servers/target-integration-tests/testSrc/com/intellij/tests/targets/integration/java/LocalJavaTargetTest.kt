// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.tests.targets.integration.java

import com.intellij.testFramework.junit5.TestApplication
import com.intellij.tests.targets.java.ExecutionMode
import com.intellij.tests.targets.java.JavaTargetTestBase
import com.intellij.util.io.write
import org.junit.jupiter.api.BeforeEach
import java.util.UUID

@TestApplication
class LocalJavaTargetTest(executionMode: ExecutionMode) : JavaTargetTestBase(executionMode) {
  override val targetName: String? = null

  override lateinit var targetFilePath: String

  override lateinit var targetFileContent: String

  @BeforeEach
  fun setUp() {
    val file = tempDir.resolve("localJavaTargetTest")
    targetFilePath = file.toString()
    targetFileContent = UUID.randomUUID().toString()
    file.write(targetFileContent)
  }
}
