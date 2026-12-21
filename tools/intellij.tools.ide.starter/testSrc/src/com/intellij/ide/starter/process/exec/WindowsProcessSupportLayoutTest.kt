package com.intellij.ide.starter.process.exec

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.foreign.MemoryLayout.PathElement.groupElement
import java.lang.foreign.ValueLayout.ADDRESS

/**
 * Pins the 64-bit Windows ABI layouts and constants of [WindowsProcessSupport] on every operating system.
 *
 * The layouts load no native library, so this test runs on Linux and macOS as well as Windows.
 */
internal class WindowsProcessSupportLayoutTest {
  @Test
  fun `pointer size is 64-bit`() {
    assertEquals(8L, ADDRESS.byteSize())
  }

  @Test
  fun `JOBOBJECT_BASIC_LIMIT_INFORMATION layout matches 64-bit winnt`() {
    val layout = WindowsProcessSupport.JOBOBJECT_BASIC_LIMIT_INFORMATION
    assertEquals(64L, layout.byteSize())
    assertEquals(0L, layout.byteOffset(groupElement("PerProcessUserTimeLimit")))
    assertEquals(8L, layout.byteOffset(groupElement("PerJobUserTimeLimit")))
    assertEquals(16L, layout.byteOffset(groupElement("LimitFlags")))
    assertEquals(24L, layout.byteOffset(groupElement("MinimumWorkingSetSize")))
    assertEquals(32L, layout.byteOffset(groupElement("MaximumWorkingSetSize")))
    assertEquals(40L, layout.byteOffset(groupElement("ActiveProcessLimit")))
    assertEquals(48L, layout.byteOffset(groupElement("Affinity")))
    assertEquals(56L, layout.byteOffset(groupElement("PriorityClass")))
    assertEquals(60L, layout.byteOffset(groupElement("SchedulingClass")))
  }

  @Test
  fun `IO_COUNTERS layout matches winnt`() {
    val layout = WindowsProcessSupport.IO_COUNTERS
    assertEquals(48L, layout.byteSize())
    assertEquals(0L, layout.byteOffset(groupElement("ReadOperationCount")))
    assertEquals(8L, layout.byteOffset(groupElement("WriteOperationCount")))
    assertEquals(16L, layout.byteOffset(groupElement("OtherOperationCount")))
    assertEquals(24L, layout.byteOffset(groupElement("ReadTransferCount")))
    assertEquals(32L, layout.byteOffset(groupElement("WriteTransferCount")))
    assertEquals(40L, layout.byteOffset(groupElement("OtherTransferCount")))
  }

  @Test
  fun `JOBOBJECT_EXTENDED_LIMIT_INFORMATION layout matches 64-bit winnt`() {
    val layout = WindowsProcessSupport.JOBOBJECT_EXTENDED_LIMIT_INFORMATION
    assertEquals(144L, layout.byteSize())
    assertEquals(0L, layout.byteOffset(groupElement("BasicLimitInformation")))
    assertEquals(64L, layout.byteOffset(groupElement("IoInfo")))
    assertEquals(112L, layout.byteOffset(groupElement("ProcessMemoryLimit")))
    assertEquals(120L, layout.byteOffset(groupElement("JobMemoryLimit")))
    assertEquals(128L, layout.byteOffset(groupElement("PeakProcessMemoryUsed")))
    assertEquals(136L, layout.byteOffset(groupElement("PeakJobMemoryUsed")))
    assertEquals(16L, WindowsProcessSupport.LIMIT_FLAGS_OFFSET)
  }

  @Test
  fun `JOBOBJECT_BASIC_PROCESS_ID_LIST grows by 8 bytes per entry`() {
    val single = WindowsProcessSupport.jobObjectBasicProcessIdListLayout(1)
    assertEquals(16L, single.byteSize())
    assertEquals(0L, single.byteOffset(groupElement("NumberOfAssignedProcesses")))
    assertEquals(4L, single.byteOffset(groupElement("NumberOfProcessIdsInList")))
    assertEquals(8L, single.byteOffset(groupElement("ProcessIdList")))

    val batch = WindowsProcessSupport.jobObjectBasicProcessIdListLayout(64)
    assertEquals(520L, batch.byteSize())
    assertEquals(0L, WindowsProcessSupport.NUMBER_OF_ASSIGNED_PROCESSES_OFFSET)
    assertEquals(4L, WindowsProcessSupport.NUMBER_OF_PROCESS_IDS_IN_LIST_OFFSET)
    assertEquals(8L, WindowsProcessSupport.PROCESS_ID_LIST_OFFSET)
  }

  @Test
  fun `Win32 constants match winnt and winerror`() {
    assertEquals(0x0001, WindowsProcessSupport.PROCESS_TERMINATE)
    assertEquals(0x0100, WindowsProcessSupport.PROCESS_SET_QUOTA)
    assertEquals(0x0001, WindowsProcessSupport.THREAD_TERMINATE)
    assertEquals(3, WindowsProcessSupport.JOB_OBJECT_BASIC_PROCESS_ID_LIST_CLASS)
    assertEquals(9, WindowsProcessSupport.JOB_OBJECT_EXTENDED_LIMIT_INFORMATION_CLASS)
    assertEquals(0x00000800, WindowsProcessSupport.JOB_OBJECT_LIMIT_BREAKAWAY_OK)
    assertEquals(0x00002000, WindowsProcessSupport.JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE)
    assertEquals(0x00002800, WindowsProcessSupport.ATTACHED_JOB_LIMIT_FLAGS)
    assertEquals(0x00000800, WindowsProcessSupport.DETACHED_JOB_LIMIT_FLAGS)
    assertEquals(234, WindowsProcessSupport.ERROR_MORE_DATA)
    assertEquals(1168, WindowsProcessSupport.ERROR_NOT_FOUND)
  }
}
