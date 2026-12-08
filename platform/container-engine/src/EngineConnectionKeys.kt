// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelPathBoundDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import org.jetbrains.annotations.ApiStatus
import java.security.MessageDigest

/**
 * The functions of the key of an engine connection.
 *
 * The key names an engine by its access environment and its context, see [EngineProvider.contextOf].
 * The root path of a container holds the engine type. The key does not.
 * The key does not depend on a saved connection.
 *
 * The forms of a key:
 * - `local-<context>` for the local environment, for example `local-desktop-linux`.
 * - `local` for the local environment without a context.
 * - `env-<hash>-<context>` or `env-<hash>` for another environment.
 *
 * The hash is the first [HASH_LENGTH] lowercase hex characters of the SHA-256 of the root path of the environment.
 * The functions do no I/O.
 */
@ApiStatus.Internal
object EngineConnectionKeys {
  /** The number of hex characters of the environment hash in a key. */
  const val HASH_LENGTH: Int = 12

  private const val LOCAL: String = "local"
  private const val ENV_PREFIX: String = "env-"

  /**
   * Returns the key of the engine with [context] in [environment]. A null or blank [context] gives the key without a context.
   *
   * @return null when [environment] is neither [LocalEelDescriptor] nor an [EelPathBoundDescriptor].
   */
  fun of(environment: EelDescriptor, context: String?): EngineConnectionKey? {
    val name = context?.takeIf { it.isNotBlank() }
    val prefix = environmentPrefix(environment) ?: return null
    return EngineConnectionKey(if (name == null) prefix else "$prefix-$name")
  }

  /** Returns the key without a context of [environment]. It is the prefix of each key of that environment. Null as for [of]. */
  fun environmentKey(environment: EelDescriptor): EngineConnectionKey? = of(environment, null)

  /**
   * Returns the context of [key] when [key] is a key of the environment with [environmentKey], else null.
   *
   * The key [environmentKey] itself has the null context.
   * The text after `<environmentKey>-` is the context, also when it has `-`. An empty text is not a context.
   */
  fun contextOfKey(key: EngineConnectionKey, environmentKey: EngineConnectionKey): KeyContext? {
    val prefix = environmentKey.value
    return when {
      key.value == prefix -> KeyContext(null)
      key.value.startsWith("$prefix-") && key.value.length > prefix.length + 1 -> KeyContext(key.value.substring(prefix.length + 1))
      else -> null
    }
  }

  /**
   * Returns true when [key] has a form that this version of the IDE writes:
   * `local`, `local-<context>`, `env-<hash>` or `env-<hash>-<context>`.
   * The hash has [HASH_LENGTH] lowercase hex characters. The context is not empty.
   *
   * An earlier version of the IDE wrote the ID of a saved connection as the key. That form gives false.
   * The function does not check that an environment or an engine exists for [key].
   */
  fun hasCurrentFormat(key: EngineConnectionKey): Boolean {
    val value = key.value
    val rest = when {
      value.startsWith(LOCAL) -> value.substring(LOCAL.length)
      value.startsWith(ENV_PREFIX) -> {
        val afterPrefix = value.substring(ENV_PREFIX.length)
        if (afterPrefix.length < HASH_LENGTH || !afterPrefix.take(HASH_LENGTH).all { it in '0'..'9' || it in 'a'..'f' }) return false
        afterPrefix.substring(HASH_LENGTH)
      }
      else -> return false
    }
    return rest.isEmpty() || (rest.startsWith("-") && rest.length > 1)
  }

  /** Returns the root path string of [environment]. A saved connection and the hash of a key use this string. */
  fun rootPathOf(environment: EelPathBoundDescriptor): String = environment.rootPath.toString()

  private fun environmentPrefix(environment: EelDescriptor): String? =
    when (environment) {
      LocalEelDescriptor -> LOCAL
      is EelPathBoundDescriptor -> ENV_PREFIX + hash(rootPathOf(environment))
      else -> null
    }

  private fun hash(rootPath: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(rootPath.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }.take(HASH_LENGTH)
  }
}

/** The context in a key, see [EngineConnectionKeys.contextOfKey]. [context] is null for a key without a context. */
@ApiStatus.Internal
data class KeyContext(val context: String?)
