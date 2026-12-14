// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("GradleJdkTestUtil")

package com.intellij.gradle.testFramework.importing

import com.intellij.concurrency.IdeaForkJoinWorkerThreadFactory
import com.intellij.gradle.testFramework.jvm.GradleJvmResolver
import com.intellij.gradle.testFramework.jvm.JavaVersionRestriction
import com.intellij.openapi.Disposable
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.testFramework.eelJava.EelTestJdkProvider
import com.intellij.util.lang.JavaVersion
import org.gradle.util.GradleVersion
import org.jetbrains.plugins.gradle.jvmcompat.GradleJvmSupportMatrix.Companion.isSupported
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Returns the home path of a JDK that can run the Gradle daemon of [gradleVersion].
 *
 * An Eel environment gives its own test JDK. Then the function checks that this JDK fits [gradleVersion] and [javaVersionRestriction].
 * Otherwise, [GradleJvmResolver] finds a local JDK.
 * The JUnit 4 `GradleImportingTestCase.requireJdkHome` delegates to this function.
 */
fun requireJdkHome(
  testDisposable: Disposable,
  eelDescriptor: EelDescriptor,
  gradleVersion: GradleVersion,
  javaVersionRestriction: JavaVersionRestriction,
): String {
  val eelJdkPath = EelTestJdkProvider.getJdkPath(eelDescriptor)
  VfsRootAccess.allowRootAccess(testDisposable, eelJdkPath.toString())
  if (eelJdkPath != null) {
    val eelJdkPathString = eelJdkPath.toString()
    val eelJdk = JavaSdk.getInstance().createJdk("Gradle Test JDK", eelJdkPathString)
    val eelJdkVersion = JavaVersion.parse(eelJdk.versionString!!)
    assertTrue(
      isSupported(gradleVersion, eelJdkVersion) && !javaVersionRestriction.isRestricted(gradleVersion, eelJdkVersion),
      """
        Unable to run the test on Java $eelJdkVersion installed at $eelJdk.
        Please fix the JDK version of the test environment or adjust the Gradle version according to the Gradle compatibility matrix!
      """.trimIndent(),
    )
    return eelJdkPathString
  }
  // fix exception of FJP at JavaHomeFinder.suggestHomePaths => ... => EnvironmentUtil.getEnvironmentMap => CompletableFuture.<clinit>
  IdeaForkJoinWorkerThreadFactory.setupForkJoinCommonPool(true)
  return GradleJvmResolver.resolveGradleJvmHomePath(gradleVersion, javaVersionRestriction)
}
