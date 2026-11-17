// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.vcs.test

import com.intellij.platform.testFramework.junit5.eel.params.api.DockerTest
import com.intellij.platform.testFramework.junit5.eel.params.api.DockerTestImageProvider
import com.intellij.platform.testFramework.junit5.eel.params.api.EelSource
import com.intellij.platform.testFramework.junit5.eel.params.api.WslTest
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Tag

@TestOnly
const val EELS_FOR_VCS_TAG: String = "eel-vcs"

/**
 * Provides an Ubuntu 24.04 Docker image with `git`, `gnupg`, `bash`, `ca-certificates`, and `openssh-client` for VCS Eel tests.
 */
@TestOnly
class VcsDockerTestImageProvider : DockerTestImageProvider {
  override val image: String = "ubuntu:24.04"
  override val furtherLines: List<String> = listOf(
    "RUN apt-get update -q && apt-get install -q --yes --no-install-recommends git gnupg ca-certificates bash openssh-client && rm -rf /var/lib/apt/lists/*",
  )
}

/**
 * Configures VCS and Git JUnit 5 tests to run on Local, Docker, and WSL Eel environments.
 */
@TestOnly
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.VALUE_PARAMETER)
@Tag(EELS_FOR_VCS_TAG)
@EelSource
@DockerTest(imageProvider = VcsDockerTestImageProvider::class, mandatory = false)
@WslTest("ubuntu", mandatory = false)
annotation class EelsForVcs
