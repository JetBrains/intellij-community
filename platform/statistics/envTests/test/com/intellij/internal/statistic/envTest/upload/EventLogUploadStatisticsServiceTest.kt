// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistic.envTest.upload

import com.intellij.internal.statistic.config.EventLogOptions
import com.intellij.internal.statistic.envTest.apacheContainerFixture
import com.intellij.internal.statistic.envTest.getTestDataPath
import com.intellij.internal.statistic.eventLog.LogEventRecordRequest
import com.intellij.internal.statistic.eventLog.MachineId
import com.intellij.internal.statistic.eventLog.SerializationHelper
import com.intellij.internal.statistic.eventLog.connection.EventLogResultDecorator
import com.intellij.internal.statistic.eventLog.connection.EventLogStatisticsService
import com.intellij.internal.statistic.eventLog.connection.StatisticsResult
import com.intellij.internal.statistic.eventLog.connection.StatisticsResult.ResultCode
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.ObjectMapper
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.io.path.writeText

@TestApplication
internal class EventLogUploadStatisticsServiceTest {
  private val container by apacheContainerFixture()
  private val tempDir by tempPathFixture()

  @Test
  fun testSend() {
    val logText = Paths.get(getTestDataPath()).resolve("log1.txt").readText()
    val machineId = MachineId("test.machine.id", 0)
    val requests = doTest(listOf(createTempFile("testLogFile.log", logText)), machineId = machineId)

    assertEquals(1, requests.size)
    val logEventRecordRequest = requests.first()
    assertEquals(RECORDER_ID, logEventRecordRequest.recorder)
    assertEquals(PRODUCT_CODE, logEventRecordRequest.product)
    assertEquals(1, logEventRecordRequest.records.size)

    val events = logEventRecordRequest.records.first().events
    assertEquals(1, events.size)
    val expected = SerializationHelper.deserializeLogEvent(logText)
    expected.event.data["system_machine_id"] = machineId.id
    assertEquals(expected, events.first())
  }

  @Test
  fun testSendMultipleLogFiles() {
    val logFiles = listOf(
      newLogFile("testLogFile1.log", "log1.txt"),
      newLogFile("testLogFile2.log", "log2.txt")
    )
    val requests = doTest(logFiles)
    assertEquals(logFiles.size, requests.size)
  }

  @Test
  fun testSendIfSettingsUnreachable() {
    val logFile = newLogFile("testLogFile.log", "log1.txt")
    val service = newSendService(container, listOf(logFile), settingsResponseFile = "non-existent.php")
    doTestFailed(EventLogConfigBuilder(container, container.localPath), service, ResultCode.ERROR_IN_CONFIG)
    assertTrue(logFile.exists())
  }

  @Test
  fun testNoSendUrlSpecified() {
    val config = EventLogConfigBuilder(container, container.localPath).withSendUrlPath(null)
    val logFile = newLogFile("testLogFile.log", "log1.txt")
    doTestFailed(config, listOf(logFile), ResultCode.ERROR_IN_CONFIG)
    assertTrue(logFile.exists())
  }

  @Test
  fun testSendIfServerUnreachable() {
      val config = EventLogConfigBuilder(container, container.localPath).withSendUrlPath("non-existent.php")
    val logFile = newLogFile("testLogFile.log", "log1.txt")
    doTestSendWithError(config, logFile, true)
  }

  @Test
  fun testFailedSendWithFormatRejected() {
    val config = EventLogConfigBuilder(container, container.localPath).withSendUrlPath("bad-request-code.php")
    val logFile = newLogFile("testLogFile.log", "log1.txt")
    doTestSendWithError(config, logFile)
  }

  @Test
  fun testFailedSendWithUnknownHost() {
    val config = EventLogConfigBuilder(container, container.localPath)
      .withSendHost("http://not.existing.host")

    val logFile = newLogFile("testLogFile.log", "log1.txt")
    doTestSendWithError(config, logFile, true)
  }

  @Test
  fun testFailedSendWithErrorInRequest() {
    val logFile = newLogFile("testLogFile.log", "invalidLog.txt")
    doTestSendWithError(EventLogConfigBuilder(container, container.localPath), logFile)
  }

  @Test
  fun testFailedSendWithNoFilesToSend() {
    val config = EventLogConfigBuilder(container, container.localPath)
    doTestFailed(config, emptyList(), ResultCode.NOTHING_TO_SEND)
  }

  @Test
  fun testFailedSendWithEmptyBucketFilter() {
    val config = EventLogConfigBuilder(container, container.localPath).withToBucket(0)
    val logFile = newLogFile("testLogFile.log", "log1.txt")
    doTestFailed(config, listOf(logFile), ResultCode.SENT_WITH_ERRORS)
    assertFalse(logFile.exists())
  }

  @Test
  fun testFailedSendWithNoPermitted() {
    val config = EventLogConfigBuilder(container, container.localPath).withProductVersion("2020.2")
    val logFile = newLogFile("testLogFile.log", "log1.txt")
    doTestFailed(config, listOf(logFile), ResultCode.NOT_PERMITTED_SERVER)
    assertFalse(logFile.exists())
  }

  @Test
  fun testSendIfMetadataUnreachable() {
    val config = EventLogConfigBuilder(container, container.localPath).withMetadataUrlPath("non-existent")
    val logFile = newLogFile("testLogFile.log", "log1.txt")
    doTestSendWithError(config, logFile)
  }

  @Test
  fun testNotSendIfSendDisabled() {
    val logFile = newLogFile("testLogFile.log", "log1.txt")
    val service = newSendService(container, listOf(logFile), sendEnabled = false)
    doTestFailed(EventLogConfigBuilder(container, container.localPath), service, ResultCode.NOTHING_TO_SEND)
    assertFalse(logFile.exists())
  }


  @Test
  fun testNotSendMachineIdIfDisabledInOptions() {
    val logText = Paths.get(getTestDataPath()).resolve("log1.txt").readText()
    val config = EventLogConfigBuilder(container, container.localPath).withOption("id_salt", EventLogOptions.MACHINE_ID_DISABLED)
    val machineId = MachineId("test.machine.id", 42)
    val requests = doTest(listOf(createTempFile("testLogFile.log", logText)), config = config, machineId = machineId)

    assertEquals(1, requests.size)
    val logEventRecordRequest = requests.first()
    assertEquals(1, logEventRecordRequest.records.size)

    val events = logEventRecordRequest.records.first().events
    assertEquals(1, events.size)
    val expected = SerializationHelper.deserializeLogEvent(logText)
    expected.event.data["system_machine_id"] = EventLogOptions.MACHINE_ID_DISABLED
    assertEquals(expected, events.first())
  }

  @Test
  fun testSendUnknownMachineId() {
    val logText = Paths.get(getTestDataPath()).resolve("log1.txt").readText()
    val machineId = MachineId.UNKNOWN
    val requests = doTest(listOf(createTempFile("testLogFile.log", logText)), machineId = machineId)

    assertEquals(1, requests.size)
    val logEventRecordRequest = requests.first()
    assertEquals(1, logEventRecordRequest.records.size)

    val events = logEventRecordRequest.records.first().events
    assertEquals(1, events.size)
    val expected = SerializationHelper.deserializeLogEvent(logText)
    expected.event.data["system_machine_id"] = machineId.id
    assertEquals(expected, events.first())
  }

  @Test
  fun testSendDisabledMachineId() {
    val logText = Paths.get(getTestDataPath()).resolve("log1.txt").readText()
    val machineId = MachineId.DISABLED
    val requests = doTest(listOf(createTempFile("testLogFile.log", logText)), machineId = machineId)

    assertEquals(1, requests.size)
    val logEventRecordRequest = requests.first()
    assertEquals(1, logEventRecordRequest.records.size)

    val events = logEventRecordRequest.records.first().events
    assertEquals(1, events.size)
    val expected = SerializationHelper.deserializeLogEvent(logText)
    expected.event.data["system_machine_id"] = machineId.id
    assertEquals(expected, events.first())
  }

  @Test
  fun testSendMachineIdWithNotDefaultRevision() {
    val logText = Paths.get(getTestDataPath()).resolve("log1.txt").readText()
    val machineId = MachineId("test.machine.id", 42)
    val requests = doTest(listOf(createTempFile("testLogFile.log", logText)), machineId = machineId)

    assertEquals(1, requests.size)
    val logEventRecordRequest = requests.first()
    assertEquals(1, logEventRecordRequest.records.size)

    val events = logEventRecordRequest.records.first().events
    assertEquals(1, events.size)
    val expected = SerializationHelper.deserializeLogEvent(logText)
    expected.event.data["system_machine_id"] = machineId.id
    expected.event.data["system_id_revision"] = machineId.revision.toLong()
    assertEquals(expected, events.first())
  }

  private fun createTempFile(name: String, text: String): File {
    val file = Files.createTempDirectory(tempDir, "").resolve(name)
    file.writeText(text)
    return file.toFile()
  }

  private fun newLogFile(targetName: String, sourceName: String): File {
    return createTempFile(targetName, Paths.get(getTestDataPath()).resolve(sourceName).readText())
  }

  private fun doTestSendWithError(config: EventLogConfigBuilder, logFile: File, fileExists: Boolean = false) {
    doTestFailed(config, listOf(logFile), ResultCode.SENT_WITH_ERRORS)
    assertEquals(fileExists, logFile.exists())
  }

  private fun doTestFailed(config: EventLogConfigBuilder, logFile: List<File>, expected: ResultCode) {
    doTestFailed(config, newSendService(container, logFile), expected)
  }

  private fun doTestFailed(config: EventLogConfigBuilder, service: EventLogStatisticsService, expected: ResultCode) {
    config.create()
    val resultHolder = ResultHolder()
    val result = service.send(resultHolder)
    assertEquals(expected, result.code, result.description)
    assertEquals(0, resultHolder.getSucceed())
  }

  private fun doTest(logFiles: List<File>,
                     config: EventLogConfigBuilder = EventLogConfigBuilder(container, container.localPath),
                     machineId: MachineId? = null): List<LogEventRecordRequest> {
    config.create()
    val service = newSendService(container, logFiles, machineId = machineId)
    val resultHolder = ResultHolder()

    val result = service.send(resultHolder)
    assertEquals(ResultCode.SEND, result.code, result.description)
    for (logFile in logFiles) {
      assertFalse(logFile.exists())
      assertTrue(resultHolder.successfullySentFiles.contains(logFile.absolutePath))
    }

    return resultHolder.successContents.map {
      val jsonObject = ObjectMapper().readTree(it)
      assertEquals(jsonObject["method"].asString(), "POST")
      SerializationHelper.deserializeLogEventRecordRequest(jsonObject["body"].asString())
    }
  }

  private class ResultHolder : EventLogResultDecorator {
    var failed = 0
    val successfullySentFiles= mutableListOf<String>()
    val successContents = mutableListOf<String>()

    override fun onSucceed(request: LogEventRecordRequest, content: String, logPath: String) {
      successfullySentFiles.add(logPath)
      successContents.add(content)
    }

    override fun onFailed(request: LogEventRecordRequest?, error: Int, content: String?) {
      failed++
    }

    override fun onFinished(): StatisticsResult {
      val succeed = getSucceed()
      val total = succeed + failed
      if (total == 0) {
        return StatisticsResult(ResultCode.NOTHING_TO_SEND, "No files to upload.")
      }
      else if (failed > 0) {
        return StatisticsResult(ResultCode.SENT_WITH_ERRORS, "Uploaded $succeed out of $total files.")
      }
      return StatisticsResult(ResultCode.SEND, "Uploaded $succeed files.")
    }

    fun getSucceed(): Int = successfullySentFiles.size
  }
}
