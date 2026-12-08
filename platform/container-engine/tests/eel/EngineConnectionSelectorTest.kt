// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel

import com.intellij.platform.containerEngine.EngineConnectionKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class EngineConnectionSelectorTest {
  @ParameterizedTest
  @ValueSource(strings = ["3f2a9c1e-0b7d-4e8a-9c6f-1d2e3f4a5b6c", "test", "My Engine", "a~b/c", "a:b\\c", "x@y", "C:", "~", "~~", "ä€😀", ".", "a.b"])
  fun `an id survives the round trip`(value: String) {
    val id = EngineConnectionKey(value)
    val selector = EngineConnectionSelector.encode(id)

    assertTrue(selector.startsWith("c~"), selector)
    assertEquals(id, EngineConnectionSelector.decode(selector))
  }

  @Test
  fun `a UUID needs no escape`() {
    assertEquals("c~3f2a9c1e-0b7d-4e8a-9c6f-1d2e3f4a5b6c", EngineConnectionSelector.encode(EngineConnectionKey("3f2a9c1e-0b7d-4e8a-9c6f-1d2e3f4a5b6c")))
  }

  @Test
  fun `characters that need an escape get the escape character and hex digits`() {
    assertEquals("c~~4dy~20~45ngine", EngineConnectionSelector.encode(EngineConnectionKey("My Engine")))
    assertEquals("c~a~~b~2fc", EngineConnectionSelector.encode(EngineConnectionKey("a~b/c")))
    assertEquals("c~a~3ab~5cc", EngineConnectionSelector.encode(EngineConnectionKey("a:b\\c")))
    assertEquals("c~x~40y", EngineConnectionSelector.encode(EngineConnectionKey("x@y")))
    assertEquals("c~~c3~a4", EngineConnectionSelector.encode(EngineConnectionKey("ä")))
  }

  @ParameterizedTest
  @ValueSource(strings = ["3f2a9c1e-0b7d-4e8a-9c6f-1d2e3f4a5b6c", "My Engine", "a~b/c", "a:b\\c*?\"<>|", "x@y", "ä€😀", ". "])
  fun `the selector is one safe path segment on Unix and Windows`(value: String) {
    val selector = EngineConnectionSelector.encode(EngineConnectionKey(value))

    assertTrue(selector.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' || it == '~' }, selector)
  }

  @Test
  fun `an empty id has no selector`() {
    assertThrows<IllegalArgumentException> { EngineConnectionSelector.encode(EngineConnectionKey("")) }
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "u~var~run~docker.sock", "np~.~pipe~docker_engine", "tcp~192.168.1.10~2375", "ssh~user@host~22",
    "wsl~Ubuntu-22.04", "sshcfg~my-docker-host", "c", "c~"])
  fun `a legacy or an empty selector is not a connection`(selector: String) {
    assertNull(EngineConnectionSelector.decode(selector))
  }

  @ParameterizedTest
  @ValueSource(strings = ["c~~61", "c~~4D", "c~A", "c~a/b", "c~a@b", "c~a.b", "c~a~", "c~a~4", "c~~zz", "c~~ff", "c~~c3"])
  fun `a selector that is not canonical is rejected`(selector: String) {
    assertTrue(EngineConnectionSelector.hasPrefix(selector))
    assertNull(EngineConnectionSelector.decode(selector))
  }

  @Test
  fun `no legacy prefix starts with the connection prefix`() {
    for (legacy in listOf("u~", "np~", "tcp~", "ssh~", "wsl~", "sshcfg~")) {
      assertFalse(EngineConnectionSelector.hasPrefix(legacy), legacy)
      assertFalse(legacy.startsWith(EngineConnectionSelector.PREFIX), legacy)
    }
  }
}
