// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.artifacts

import com.intellij.util.io.DigestUtil
import org.jetbrains.kotlin.idea.base.plugin.artifacts.AbstractLazyFileOutputProducer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.security.MessageDigest

private const val TEST_ID = "test-id"

class LazyFileOutputProducerTest {
    @TempDir
    lateinit var tempDir: File
    private val producer by lazy { TestFileOutputProducer(tempDir.resolve("output")) }

    @BeforeEach
    fun setUp() {
        AbstractLazyFileOutputProducer.invalidateCaches()
    }

    @AfterEach
    fun tearDown() {
        AbstractLazyFileOutputProducer.invalidateCaches()
    }

    @Test
    fun `test simple upToDate`() {
        assertFalse(producer.isUpToDate("foo"), "Not yet expected to be up-to-date")
        val output = producer.lazyTestOutput("foo")
        checkOutput(output)
        assertTrue(producer.isUpToDate("foo"), "Expected to be up-to-date")
    }

    @Test
    fun `test recalculate when input changes`() {
        assertFalse(producer.isUpToDate("foo"), "Not yet expected to be up-to-date")
        val output = producer.lazyTestOutput("foo")
        checkOutput(output)
        assertTrue(producer.isUpToDate("foo"), "Expected to be up-to-date")
        // Not up-to-date with changed input
        assertFalse(producer.isUpToDate("bar"), "Input changed so not expected to be up-to-date")
    }

    @Test
    fun `test recalculate when output changes`() {
        assertFalse(producer.isUpToDate("foo"), "Not yet expected to be up-to-date")
        val output = producer.lazyTestOutput("foo")
        checkOutput(output)
        assertTrue(producer.isUpToDate("foo"), "Expected to be up-to-date")
        // Manually change output
        output.writeText("bar")
        assertFalse(producer.isUpToDate("foo"), "Output changed so not expected to be up-to-date")
    }

    private fun checkOutput(output: File) {
        assertTrue(output.exists(), "$output should exist")
        assertEquals("foo", output.readText())
    }
}

private class TestFileOutputProducer(private val output: File) : AbstractLazyFileOutputProducer<String, Unit>(TEST_ID) {
    override fun produceOutput(input: String, computationContext: Unit): List<File> {
        output.writeText(input)
        return listOf(output)
    }

    fun lazyTestOutput(input: String) = lazyProduceOutput(input, Unit).singleOrNull()
        ?: error("${TestFileOutputProducer::produceOutput.name} returns single file")

    override fun updateMessageDigestWithInput(messageDigest: MessageDigest, input: String, buffer: ByteArray) {
        input.byteInputStream().use { DigestUtil.updateContentHash(messageDigest, it, buffer) }
    }
}
