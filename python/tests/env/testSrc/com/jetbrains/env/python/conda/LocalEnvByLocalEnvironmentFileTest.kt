// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python.conda

import com.intellij.python.community.junit5Tests.framework.conda.PyEnvTestCaseWithConda
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration
import com.intellij.python.junit5Tests.framework.env.pyEnvironmentFixture
import com.jetbrains.python.sdk.flavors.conda.NewCondaEnvRequest
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

@RequiresPyEnvConfiguration
@PyEnvTestCaseWithConda
internal class LocalEnvByLocalEnvironmentFileTest {

  private val yamlFile by pyEnvironmentFixture().localCondaFixture().condaYamlFileFixture()

  @Test
  fun parseYaml() {
    val file = yamlFile.yamlFilePath
    Assertions.assertEquals(yamlFile.envName,
                            NewCondaEnvRequest.LocalEnvByLocalEnvironmentFile(file, emptyList()).envName,
                            "Wrong name parsed out of yaml file")
  }
}