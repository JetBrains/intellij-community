// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistics.uploader

import com.intellij.internal.statistic.eventLog.EventLogFile
import com.intellij.internal.statistic.eventLog.EventLogInternalApplicationInfo
import com.intellij.internal.statistic.eventLog.EventLogSendConfig
import com.intellij.internal.statistic.eventLog.FilesToSendProvider
import com.intellij.internal.statistic.eventLog.MachineId
import com.intellij.internal.statistic.eventLog.uploader.EventLogExternalUploader
import com.intellij.internal.statistic.uploader.EventLogExternalSendConfig
import com.intellij.internal.statistic.uploader.EventLogUploaderCliParser
import com.intellij.internal.statistic.uploader.EventLogUploaderOptions.BUCKET_OPTION
import com.intellij.internal.statistic.uploader.EventLogUploaderOptions.DEVICE_OPTION
import com.intellij.internal.statistic.uploader.EventLogUploaderOptions.ID_REVISION_OPTION
import com.intellij.internal.statistic.uploader.EventLogUploaderOptions.LOGS_OPTION
import com.intellij.internal.statistic.uploader.EventLogUploaderOptions.MACHINE_ID_OPTION
import com.intellij.internal.statistic.uploader.EventLogUploaderOptions.RECORDERS_OPTION
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

@TestApplication
class EventLogExternalCommandTest {

  private fun createCommand(configs: List<EventLogSendConfig>,
                            classPath: String = "/test/path1:/test/path2",
                            tempDir: File = File(PathManager.getTempPath(), "statistics-uploader")): Array<out String> {
    val appInfo = EventLogInternalApplicationInfo(false, false)
    return EventLogExternalUploader.createExternalUploadCommand(appInfo, configs, classPath, tempDir)
  }

  @Test
  fun test_create_command_one_recorder() {
    val command = createCommand(listOf(TestEventLogSendConfig(
      "ABC", "test-device-id", 10,
      MachineId("test-machine-id", 15),
      false, listOf("/path/to/log/file")
    )))

    val options = EventLogUploaderCliParser.parseOptions(command)
    assertEquals("ABC", options[RECORDERS_OPTION])

    assertEquals("test-device-id", options[DEVICE_OPTION + "abc"])
    assertEquals("10", options[BUCKET_OPTION + "abc"])
    assertEquals("test-machine-id", options[MACHINE_ID_OPTION + "abc"])
    assertEquals("15", options[ID_REVISION_OPTION + "abc"])
    assertEquals(
      "/path/to/log/file".replace("/", File.separator),
      options[LOGS_OPTION + "abc"]
    )
  }

  @Test
  fun test_create_command_multiple_recorders() {
    val command = createCommand(
      listOf(
        TestEventLogSendConfig(
          "ABC", "test-device-id", 10, MachineId("test-machine-id", 15),
          false, listOf("/path/to/log/file")
        ),
        TestEventLogSendConfig(
          "DEF", "another-device-id", 65, MachineId("another-machine-id", 98),
          false, listOf("/another/path/to/log")
        )
      )
    )

    val options = EventLogUploaderCliParser.parseOptions(command)
    assertEquals("ABC;DEF", options[RECORDERS_OPTION])

    assertEquals("test-device-id", options[DEVICE_OPTION + "abc"])
    assertEquals("10", options[BUCKET_OPTION + "abc"])
    assertEquals("test-machine-id", options[MACHINE_ID_OPTION + "abc"])
    assertEquals("15", options[ID_REVISION_OPTION + "abc"])
    assertEquals(
      "/path/to/log/file".replace("/", File.separator),
      options[LOGS_OPTION + "abc"]
    )

    assertEquals("another-device-id", options[DEVICE_OPTION + "def"])
    assertEquals("65", options[BUCKET_OPTION + "def"])
    assertEquals("another-machine-id", options[MACHINE_ID_OPTION + "def"])
    assertEquals("98", options[ID_REVISION_OPTION + "def"])
    assertEquals(
      "/another/path/to/log".replace("/", File.separator),
      options[LOGS_OPTION + "def"]
    )
  }

  private fun doTestParse(vararg configs: TestEventLogSendConfig) {
    val logsToDelete = arrayListOf<File>()
    try {
      val logDir = FileUtil.createTempDirectory("event-log-command-test", "", false)
      logsToDelete.add(logDir)
      for (config in configs) {
        config.createLogFiles(logDir)
      }


      val command = createCommand(configs.toList())
      val actualConfigs = EventLogExternalSendConfig.parseSendConfigurations(
        EventLogUploaderCliParser.parseOptions(command)) { error, recorder ->
        assertTrue(false, "Failed parsing '$recorder': $error")
      }

      assertEquals(configs.size, actualConfigs.size)
      for (expected in configs) {
        val actual = actualConfigs.find { it.getRecorderId() == expected.getRecorderId() }
        assertEquals(expected.getDeviceId(), actual!!.getDeviceId())
        assertEquals(expected.getBucket(), actual.getBucket())
        assertEquals(expected.getMachineId(), actual.getMachineId())

        assertEquals(
          expected.getFilesToSendProvider().getFilesToSend(),
          actual.getFilesToSendProvider().getFilesToSend()
        )
      }
    }
    finally {
      for (files in logsToDelete) {
        FileUtil.delete(files.toPath())
      }
    }
  }

  @Test
  fun test_send_command_parse_one_recorder() {
    doTestParse(
      TestEventLogSendConfig(
        "ABC", "test-device-id", 10, MachineId("test-machine-id", 15), true, listOf("abc-log-file")
      )
    )
  }

  @Test
  fun test_send_command_parse_multiple_log_files() {
    doTestParse(
      TestEventLogSendConfig(
        "ABC", "test-device-id", 10, MachineId("test-machine-id", 15),
        true, listOf("abc-log-file", "abc-second-log-file", "abc-third-log-file")
      )
    )
  }

  @Test
  fun test_send_command_parse_without_log_files() {
    doTestParse(
      TestEventLogSendConfig(
        "ABC", "test-device-id", 10, MachineId("test-machine-id", 15), true, listOf()
      )
    )
  }

  @Test
  fun test_send_command_parse_multiple_recorders() {
    doTestParse(
      TestEventLogSendConfig(
        "ABC", "test-device-id", 10, MachineId("test-machine-id", 15), true, listOf("abc-log-file")
      ),
      TestEventLogSendConfig(
        "DEF", "another-device-id", 65, MachineId("another-machine-id", 98), true, listOf("def-log-file")
      )
    )
  }
}

private class TestEventLogSendConfig(recorderId: String,
                                     deviceId: String,
                                     bucket: Int,
                                     machineId: MachineId,
                                     val withPhysicalFiles: Boolean = false,
                                     val fileNames: List<String> = emptyList())
  : EventLogExternalSendConfig(recorderId, deviceId, bucket, machineId, fileNames, true) {
  private val files = arrayListOf<File>()

  private val evenLogFilesProvider = object : FilesToSendProvider {
    override fun getFilesToSend(): List<EventLogFile> {
      return if (withPhysicalFiles) {
        files.map { EventLogFile(it) }
      }
      else {
        fileNames.map { EventLogFile(File(it)) }
      }
    }
  }

  fun createLogFiles(logDir: File) {
    for (logFile in fileNames) {
      files.add(FileUtil.createTempFile(logDir, logFile, ".log", true))
    }
  }

  override fun getFilesToSendProvider(): FilesToSendProvider = evenLogFilesProvider

  override fun isSendEnabled(): Boolean = true
}