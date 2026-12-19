// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.service.execution

import org.jetbrains.annotations.ApiStatus

/**
 * The repeat mode of the tests in a Gradle run.
 *
 * The IDE passes the constant name to the test JVM in a system property, which `GradleTestRepeatInterceptor` reads.
 * A renamed constant needs the same change there.
 */
@ApiStatus.Internal
enum class GradleTestRepeatMode {
  ONCE,
  N_TIMES,
  UNTIL_FAILURE,
  UNTIL_SUCCESS,
  UNTIL_STOPPED,
}
