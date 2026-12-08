// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineConnectionKeys
import com.intellij.platform.containerEngine.KeyContext
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelPathBoundDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class EngineConnectionKeysTest {
  private class PathBound(override val rootPath: Path) : EelPathBoundDescriptor {
    override val name: String = "path bound"
    override val osFamily: EelOsFamily = EelOsFamily.Posix
  }

  private object Unsupported : EelDescriptor {
    override val name: String = "unsupported"
    override val osFamily: EelOsFamily = EelOsFamily.Posix
  }

  private val localKey = EngineConnectionKeys.environmentKey(LocalEelDescriptor)!!

  private fun key(environment: EelDescriptor, context: String?): String? = EngineConnectionKeys.of(environment, context)?.value

  private fun contextOf(value: String, environmentKey: EngineConnectionKey = localKey): KeyContext? =
    EngineConnectionKeys.contextOfKey(EngineConnectionKey(value), environmentKey)

  @Test
  fun `the local key holds the context`() {
    assertEquals("local-desktop-linux", key(LocalEelDescriptor, "desktop-linux"))
    assertEquals("local", key(LocalEelDescriptor, null))
  }

  @Test
  fun `a blank context gives the key without a context`() {
    assertEquals("local", key(LocalEelDescriptor, ""))
    assertEquals("local", key(LocalEelDescriptor, "  "))
  }

  @Test
  fun `the context keeps its case and its dashes`() {
    assertEquals("local-Podman-Machine-default-root", key(LocalEelDescriptor, "Podman-Machine-default-root"))
    assertEquals(KeyContext("Podman-Machine-default-root"), contextOf("local-Podman-Machine-default-root"))
  }

  @Test
  fun `a local key gives its context`() {
    for (context in listOf("desktop-linux", "default", "a-b-c", "local-x", "UPPER", "with space", "x/y")) {
      val key = EngineConnectionKeys.of(LocalEelDescriptor, context)!!
      assertEquals(KeyContext(context), EngineConnectionKeys.contextOfKey(key, localKey), context)
    }
    assertEquals(KeyContext(null), contextOf("local"))
  }

  @Test
  fun `a key of another environment does not give a context`() {
    for (value in listOf("", "locale", "local-", "localx", "Local", "env-ba7816bf8f01", "env-ba7816bf8f01-x", "3f2a9c1e-0b7d-4e8a")) {
      assertNull(contextOf(value), value)
    }
  }

  @Test
  fun `the key of another environment holds the first 12 hex characters of the SHA-256 of its root path`() {
    // The SHA-256 of "abc" is ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad.
    val environment = PathBound(Path.of("abc"))
    assertEquals("env-ba7816bf8f01", key(environment, null))
    assertEquals("env-ba7816bf8f01-desktop-linux", key(environment, "desktop-linux"))
    assertEquals("env-ba7816bf8f01", EngineConnectionKeys.environmentKey(environment)?.value)
  }

  @Test
  fun `the context of a key of another environment follows its environment key`() {
    val environmentKey = EngineConnectionKey("env-ba7816bf8f01")
    assertEquals(KeyContext(null), contextOf("env-ba7816bf8f01", environmentKey))
    assertEquals(KeyContext("x-y"), contextOf("env-ba7816bf8f01-x-y", environmentKey))
    assertNull(contextOf("env-ba7816bf8f01-", environmentKey))
    assertNull(contextOf("env-ba7816bf8f012", environmentKey))
    assertNull(contextOf("local-x", environmentKey))
  }

  @Test
  fun `the hash is stable and depends on the root path`() {
    assertEquals(key(PathBound(Path.of("abc")), "x"), key(PathBound(Path.of("abc")), "x"))
    assertNotEquals(key(PathBound(Path.of("abc")), "x"), key(PathBound(Path.of("abd")), "x"))
    assertNotEquals(key(PathBound(Path.of("abc")), null), key(LocalEelDescriptor, null))
  }

  @Test
  fun `an unsupported environment has no key`() {
    assertNull(EngineConnectionKeys.of(Unsupported, "x"))
    assertNull(EngineConnectionKeys.of(Unsupported, null))
    assertNull(EngineConnectionKeys.environmentKey(Unsupported))
  }

  @Test
  fun `a key of the current form is recognized`() {
    val values = listOf(
      "local", "local-desktop-linux", "local-a-b-c", "local-local",
      "env-ba7816bf8f01", "env-ba7816bf8f01-x", "env-0123456789ab-x-y",
    )
    for (value in values) {
      assertTrue(EngineConnectionKeys.hasCurrentFormat(EngineConnectionKey(value)), value)
    }
    for (environment in listOf(LocalEelDescriptor, PathBound(Path.of("abc")))) {
      for (context in listOf(null, "desktop-linux")) {
        assertTrue(EngineConnectionKeys.hasCurrentFormat(EngineConnectionKeys.of(environment, context)!!), "$environment $context")
      }
    }
  }

  @Test
  fun `a key of another form is not recognized`() {
    val values = listOf(
      "", "-", "locale", "local-", "localx", "Local", "LOCAL-x",
      "env", "env-", "env-ba7816bf8f0", "env-ba7816bf8f01-", "env-ba7816bf8f012",
      "env-BA7816BF8F01", "env-ba7816bf8f0g", "env-ba7816bf8f01x",
      "3f2a9c1e-0b7d-4e8a-9c6f-1d2e3f4a5b6c", "other",
    )
    for (value in values) {
      assertFalse(EngineConnectionKeys.hasCurrentFormat(EngineConnectionKey(value)), value)
    }
  }
}
