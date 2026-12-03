// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.vcs

import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.ThrowableConsumer
import org.jetbrains.annotations.TestOnly
import java.util.function.Function

/**
 * Creates the [VcsTestFixture] of a test. The fixture knows the name of the test method.
 * It does not create the project, and its teardown does nothing.
 */
@TestOnly
fun vcsTestFixture(): TestFixture<VcsTestFixture> = testFixture("vcs") { context ->
  initialized(VcsTestFixture(context.extensionContext.requiredTestMethod.name)) {}
}

/**
 * Creates the fixture of a VCS client test on a [vcsTestFixture].
 * The fixture gets its value from [create], and then runs [setUp]. Its teardown runs [tearDown].
 *
 * When [setUp] fails, the fixture runs [tearDown] and then rethrows the failure.
 * Thus, the teardown also cleans up a part of a failed setup.
 */
@TestOnly
fun <T : Any> vcsClientTestFixture(
  debugString: String,
  create: Function<VcsTestFixture, T>,
  setUp: ThrowableConsumer<T, Exception>,
  tearDown: ThrowableConsumer<T, Exception>,
): TestFixture<T> {
  val vcsFixture = vcsTestFixture()
  return testFixture(debugString) {
    val fixture = create.apply(vcsFixture.init())
    try {
      setUp.consume(fixture)
    }
    catch (e: Throwable) {
      try {
        tearDown.consume(fixture)
      }
      catch (t: Throwable) {
        e.addSuppressed(t)
      }
      throw e
    }
    initialized(fixture) {
      tearDown.consume(fixture)
    }
  }
}
