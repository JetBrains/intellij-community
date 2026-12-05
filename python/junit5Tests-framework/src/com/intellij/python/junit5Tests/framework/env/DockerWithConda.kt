// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.framework.env

import com.intellij.platform.testFramework.junit5.eel.params.api.DockerTest
import com.intellij.platform.testFramework.junit5.eel.params.api.EelSource
import org.jetbrains.annotations.TestOnly

/**
 * The docker image that is expected to have conda: `/opt/conda` is its base env, and `/opt/conda/bin/conda` is conda.
 *
 * Put it on a test that needs conda on an eel, instead of a [DockerTest] with an image of its own. To change the
 * image, change this annotation, not the test.
 */
@TestOnly
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@EelSource
@DockerTest("continuumio/miniconda3", mandatory = false)
annotation class DockerWithConda
