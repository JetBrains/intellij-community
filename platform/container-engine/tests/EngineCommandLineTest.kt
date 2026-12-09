// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EngineCommandLineTest {
  @Test
  fun `the value of an environment variable of -e is masked`() {
    val line = engineCommandLine("docker", listOf("exec", "-e", "TOKEN=secret", "-e", "NAME", "abc", "env"))
    assertEquals("docker exec -e TOKEN=*** -e NAME abc env", line)
  }

  @Test
  fun `a value with an equals sign is masked after the first name`() {
    assertEquals("podman exec -e A=*** abc", engineCommandLine("podman", listOf("exec", "-e", "A=b=c", "abc")))
  }

  @Test
  fun `an argument with a space or a quote gets double quotes`() {
    assertEquals("docker run \"a b\" \"x\\\"y\"", engineCommandLine("docker", listOf("run", "a b", "x\"y")))
  }

  @Test
  fun `an argument that follows another option is not masked`() {
    assertEquals("docker run --name a=b", engineCommandLine("docker", listOf("run", "--name", "a=b")))
  }
}
