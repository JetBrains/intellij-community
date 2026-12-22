package com.intellij.ide.starter.process.exec

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.tools.ide.util.common.logOutput
import com.intellij.util.system.OS
import com.intellij.util.system.WindowsKernel32
import com.intellij.util.system.WindowsSystemLibraries
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemoryLayout.PathElement.groupElement
import java.lang.foreign.MemorySegment
import java.lang.foreign.StructLayout
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle
import java.nio.file.Path
import kotlin.jvm.optionals.getOrNull

/**
 * Windows `kernel32.dll` layouts, constants, and FFM helpers for Job Objects and synchronous I/O cancellation.
 *
 * The layouts and constants load no native library, so cross-OS tests can verify the 64-bit Windows ABI on any host.
 */
internal object WindowsProcessSupport {
  const val PROCESS_TERMINATE: Int = 0x0001
  const val PROCESS_SET_QUOTA: Int = 0x0100
  const val THREAD_TERMINATE: Int = 0x0001

  /** `JOBOBJECTINFOCLASS::JobObjectBasicProcessIdList` */
  const val JOB_OBJECT_BASIC_PROCESS_ID_LIST_CLASS: Int = 3

  /** `JOBOBJECTINFOCLASS::JobObjectExtendedLimitInformation` */
  const val JOB_OBJECT_EXTENDED_LIMIT_INFORMATION_CLASS: Int = 9

  /** `JOB_OBJECT_LIMIT_BREAKAWAY_OK` */
  const val JOB_OBJECT_LIMIT_BREAKAWAY_OK: Int = 0x00000800

  /** `JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE` */
  const val JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE: Int = 0x00002000

  /** Limit flags for an attached job: kill remaining members on close, and allow explicit breakaway. */
  const val ATTACHED_JOB_LIMIT_FLAGS: Int = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE or JOB_OBJECT_LIMIT_BREAKAWAY_OK

  /** Limit flags for a detached job: stop killing on close, and keep explicit breakaway allowed. */
  const val DETACHED_JOB_LIMIT_FLAGS: Int = JOB_OBJECT_LIMIT_BREAKAWAY_OK

  /** `ERROR_MORE_DATA` */
  const val ERROR_MORE_DATA: Int = 234

  /** `ERROR_NOT_FOUND` */
  const val ERROR_NOT_FOUND: Int = 1168

  /** `JOBOBJECT_BASIC_LIMIT_INFORMATION` on 64-bit Windows (64 bytes). */
  val JOBOBJECT_BASIC_LIMIT_INFORMATION: StructLayout = MemoryLayout.structLayout(
    JAVA_LONG.withName("PerProcessUserTimeLimit"),
    JAVA_LONG.withName("PerJobUserTimeLimit"),
    JAVA_INT.withName("LimitFlags"),
    MemoryLayout.paddingLayout(4),
    JAVA_LONG.withName("MinimumWorkingSetSize"),
    JAVA_LONG.withName("MaximumWorkingSetSize"),
    JAVA_INT.withName("ActiveProcessLimit"),
    MemoryLayout.paddingLayout(4),
    JAVA_LONG.withName("Affinity"),
    JAVA_INT.withName("PriorityClass"),
    JAVA_INT.withName("SchedulingClass"),
  )

  /** `IO_COUNTERS` (48 bytes). */
  val IO_COUNTERS: StructLayout = MemoryLayout.structLayout(
    JAVA_LONG.withName("ReadOperationCount"),
    JAVA_LONG.withName("WriteOperationCount"),
    JAVA_LONG.withName("OtherOperationCount"),
    JAVA_LONG.withName("ReadTransferCount"),
    JAVA_LONG.withName("WriteTransferCount"),
    JAVA_LONG.withName("OtherTransferCount"),
  )

  /** `JOBOBJECT_EXTENDED_LIMIT_INFORMATION` on 64-bit Windows (144 bytes). */
  val JOBOBJECT_EXTENDED_LIMIT_INFORMATION: StructLayout = MemoryLayout.structLayout(
    JOBOBJECT_BASIC_LIMIT_INFORMATION.withName("BasicLimitInformation"),
    IO_COUNTERS.withName("IoInfo"),
    JAVA_LONG.withName("ProcessMemoryLimit"),
    JAVA_LONG.withName("JobMemoryLimit"),
    JAVA_LONG.withName("PeakProcessMemoryUsed"),
    JAVA_LONG.withName("PeakJobMemoryUsed"),
  )

  val LIMIT_FLAGS_OFFSET: Long = JOBOBJECT_EXTENDED_LIMIT_INFORMATION.byteOffset(
    groupElement("BasicLimitInformation"),
    groupElement("LimitFlags"),
  )

  val NUMBER_OF_ASSIGNED_PROCESSES_OFFSET: Long = 0L
  val NUMBER_OF_PROCESS_IDS_IN_LIST_OFFSET: Long = 4L
  val PROCESS_ID_LIST_OFFSET: Long = 8L

  /** `JOBOBJECT_BASIC_PROCESS_ID_LIST` with room for [capacity] 64-bit `ULONG_PTR` process IDs. */
  fun jobObjectBasicProcessIdListLayout(capacity: Int): StructLayout {
    require(capacity > 0) { "Capacity must be positive: $capacity" }
    return MemoryLayout.structLayout(
      JAVA_INT.withName("NumberOfAssignedProcesses"),
      JAVA_INT.withName("NumberOfProcessIdsInList"),
      MemoryLayout.sequenceLayout(capacity.toLong(), JAVA_LONG).withName("ProcessIdList"),
    )
  }

  /** Returns the Win32 thread ID of the calling thread, or `0` outside Windows or on failure. */
  fun currentThreadId(): Int {
    if (OS.CURRENT != OS.Windows) return 0
    return try {
      Handles.GET_CURRENT_THREAD_ID.invokeExact() as Int
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      logOutput("[WindowsProcessSupport] GetCurrentThreadId failed: ${e.message}")
      0
    }
  }

  /**
   * Cancels pending synchronous I/O on the Win32 thread [threadId].
   *
   * Returns `true` when `CancelSynchronousIo` marks an operation for cancellation.
   */
  fun cancelSynchronousIo(threadId: Int): Boolean {
    if (OS.CURRENT != OS.Windows || threadId == 0) return false
    return try {
      Arena.ofConfined().use { arena ->
        val callState = arena.allocate(WindowsKernel32.CALL_STATE)
        val threadHandle = Handles.OPEN_THREAD.invokeExact(callState, THREAD_TERMINATE, 0, threadId) as MemorySegment
        if (threadHandle.address() == 0L) {
          return false
        }
        try {
          val cancelled = Handles.CANCEL_SYNCHRONOUS_IO.invokeExact(callState, threadHandle) as Int
          cancelled != 0
        }
        finally {
          WindowsKernel32.closeHandle(threadHandle)
        }
      }
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      logOutput("[WindowsProcessSupport] CancelSynchronousIo failed for thread $threadId: ${e.message}")
      false
    }
  }

  /** Downcall handles load lazily on Windows only. */
  internal object Handles {
    private val LINKER: Linker = Linker.nativeLinker()
    private val KERNEL32: SymbolLookup = WindowsSystemLibraries.kernel32()
    private val CAPTURE_LAST_ERROR: Linker.Option = WindowsKernel32.captureLastError()

    /** `HANDLE CreateJobObjectW(LPSECURITY_ATTRIBUTES, LPCWSTR)` */
    val CREATE_JOB_OBJECT: MethodHandle = LINKER.downcallHandle(
      KERNEL32.findOrThrow("CreateJobObjectW"),
      FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS),
      CAPTURE_LAST_ERROR,
    )

    /** `BOOL SetInformationJobObject(HANDLE, JOBOBJECTINFOCLASS, LPVOID, DWORD)` */
    val SET_INFORMATION_JOB_OBJECT: MethodHandle = LINKER.downcallHandle(
      KERNEL32.findOrThrow("SetInformationJobObject"),
      FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT),
      CAPTURE_LAST_ERROR,
    )

    /** `BOOL QueryInformationJobObject(HANDLE, JOBOBJECTINFOCLASS, LPVOID, DWORD, LPDWORD)` */
    val QUERY_INFORMATION_JOB_OBJECT: MethodHandle = LINKER.downcallHandle(
      KERNEL32.findOrThrow("QueryInformationJobObject"),
      FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS),
      CAPTURE_LAST_ERROR,
    )

    /** `BOOL AssignProcessToJobObject(HANDLE, HANDLE)` */
    val ASSIGN_PROCESS_TO_JOB_OBJECT: MethodHandle = LINKER.downcallHandle(
      KERNEL32.findOrThrow("AssignProcessToJobObject"),
      FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS),
      CAPTURE_LAST_ERROR,
    )

    /** `BOOL TerminateJobObject(HANDLE, UINT)` */
    val TERMINATE_JOB_OBJECT: MethodHandle = LINKER.downcallHandle(
      KERNEL32.findOrThrow("TerminateJobObject"),
      FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT),
      CAPTURE_LAST_ERROR,
    )

    /** `DWORD GetCurrentThreadId()` */
    val GET_CURRENT_THREAD_ID: MethodHandle = LINKER.downcallHandle(
      KERNEL32.findOrThrow("GetCurrentThreadId"),
      FunctionDescriptor.of(JAVA_INT),
    )

    /** `HANDLE OpenThread(DWORD access, BOOL inheritHandle, DWORD threadId)` */
    val OPEN_THREAD: MethodHandle = LINKER.downcallHandle(
      KERNEL32.findOrThrow("OpenThread"),
      FunctionDescriptor.of(ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT),
      CAPTURE_LAST_ERROR,
    )

    /** `BOOL CancelSynchronousIo(HANDLE thread)` */
    val CANCEL_SYNCHRONOUS_IO: MethodHandle = LINKER.downcallHandle(
      KERNEL32.findOrThrow("CancelSynchronousIo"),
      FunctionDescriptor.of(JAVA_INT, ADDRESS),
      CAPTURE_LAST_ERROR,
    )
  }
}

/**
 * Owns a Windows Job Object that tracks a spawned process and all of its descendants in the kernel.
 *
 * The kernel tracks process objects rather than PIDs, so PID rotation cannot cause the job to target an unrelated process.
 */
internal class WindowsProcessJob private constructor(private val handle: MemorySegment) {
  private val lock = Any()
  private var closed = false

  /** Returns the live PIDs currently assigned to this Job Object. */
  fun activeProcessIds(): List<Long> = synchronized(lock) {
    if (closed) return emptyList()
    activeProcessIdsLocked()
  }

  /**
   * Terminates remaining descendants and closes the Job Object, or detaches without killing when preserved.
   *
   * Returns `true` when remaining processes were terminated.
   */
  fun cleanUpRemainingAndClose(
    presentableName: String,
    preserveProcessNames: Set<String> = emptySet(),
    shouldPreserve: () -> Boolean = { false },
  ): Boolean {
    synchronized(lock) {
      if (closed) return false
      val pids = activeProcessIdsLocked()
      val preserve = shouldPreserve() ||
                     (pids.isNotEmpty() && hasProcessNamed(pids, preserveProcessNames))
      if (preserve) {
        if (pids.isNotEmpty()) {
          logOutput(
            "   ... preserving ${pids.size} remaining descendant process(es) of `$presentableName` " +
            "in Windows Job Object: ${describeProcesses(pids)}"
          )
        }
        detachAndCloseLocked()
        return false
      }
      else {
        if (pids.isNotEmpty()) {
          logOutput(
            "   ... terminating ${pids.size} remaining descendant process(es) of `$presentableName` " +
            "in Windows Job Object: ${describeProcesses(pids)}"
          )
        }
        terminateAndCloseLocked()
        return pids.isNotEmpty()
      }
    }
  }

  /** Terminates all processes in this Job Object and closes its handle. Safe to call more than once. */
  fun terminateAndClose(exitCode: Int = 1) {
    synchronized(lock) {
      if (closed) return
      terminateAndCloseLocked(exitCode)
    }
  }

  /** Clears `JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`, keeps `JOB_OBJECT_LIMIT_BREAKAWAY_OK`, and closes the handle without terminating members. */
  fun detachAndClose() {
    synchronized(lock) {
      if (closed) return
      detachAndCloseLocked()
    }
  }

  private fun activeProcessIdsLocked(): List<Long> {
    var capacity = INITIAL_PID_LIST_CAPACITY
    while (capacity <= MAX_PID_LIST_CAPACITY) {
      try {
        Arena.ofConfined().use { arena ->
          val callState = arena.allocate(WindowsKernel32.CALL_STATE)
          val layout = WindowsProcessSupport.jobObjectBasicProcessIdListLayout(capacity)
          val buffer = arena.allocate(layout)
          val ok = WindowsProcessSupport.Handles.QUERY_INFORMATION_JOB_OBJECT.invokeExact(
            callState,
            handle,
            WindowsProcessSupport.JOB_OBJECT_BASIC_PROCESS_ID_LIST_CLASS,
            buffer,
            layout.byteSize().toInt(),
            MemorySegment.NULL,
          ) as Int
          if (ok != 0) {
            val count = buffer.get(JAVA_INT, WindowsProcessSupport.NUMBER_OF_PROCESS_IDS_IN_LIST_OFFSET)
              .coerceIn(0, capacity)
            return List(count) { index ->
              buffer.get(JAVA_LONG, WindowsProcessSupport.PROCESS_ID_LIST_OFFSET + index * JAVA_LONG.byteSize())
            }
          }
          val error = WindowsKernel32.lastError(callState)
          if (error == WindowsProcessSupport.ERROR_MORE_DATA && capacity < MAX_PID_LIST_CAPACITY) {
            capacity *= 2
          }
          else {
            logOutput("[WindowsProcessJob] QueryInformationJobObject failed with error $error")
            return emptyList()
          }
        }
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        logOutput("[WindowsProcessJob] QueryInformationJobObject threw: ${e.message}")
        return emptyList()
      }
    }
    return emptyList()
  }

  private fun terminateAndCloseLocked(exitCode: Int = 1) {
    closed = true
    try {
      Arena.ofConfined().use { arena ->
        val callState = arena.allocate(WindowsKernel32.CALL_STATE)
        val terminated = WindowsProcessSupport.Handles.TERMINATE_JOB_OBJECT.invokeExact(callState, handle, exitCode) as Int
        if (terminated == 0) {
          logOutput("[WindowsProcessJob] TerminateJobObject failed: error ${WindowsKernel32.lastError(callState)}")
        }
      }
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      logOutput("[WindowsProcessJob] TerminateJobObject failed: ${e.message}")
    }
    finally {
      WindowsKernel32.closeHandle(handle)
    }
  }

  private fun detachAndCloseLocked() {
    closed = true
    try {
      Arena.ofConfined().use { arena ->
        val callState = arena.allocate(WindowsKernel32.CALL_STATE)
        val limits = arena.allocate(WindowsProcessSupport.JOBOBJECT_EXTENDED_LIMIT_INFORMATION)
        limits.set(JAVA_INT, WindowsProcessSupport.LIMIT_FLAGS_OFFSET, WindowsProcessSupport.DETACHED_JOB_LIMIT_FLAGS)
        val updated = WindowsProcessSupport.Handles.SET_INFORMATION_JOB_OBJECT.invokeExact(
          callState,
          handle,
          WindowsProcessSupport.JOB_OBJECT_EXTENDED_LIMIT_INFORMATION_CLASS,
          limits,
          WindowsProcessSupport.JOBOBJECT_EXTENDED_LIMIT_INFORMATION.byteSize().toInt(),
        ) as Int
        if (updated == 0) {
          logOutput(
            "[WindowsProcessJob] SetInformationJobObject failed to clear KILL_ON_JOB_CLOSE: " +
            "error ${WindowsKernel32.lastError(callState)}"
          )
        }
      }
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      logOutput("[WindowsProcessJob] Detaching job object failed: ${e.message}")
    }
    finally {
      WindowsKernel32.closeHandle(handle)
    }
  }

  companion object {
    private const val INITIAL_PID_LIST_CAPACITY: Int = 64
    private const val MAX_PID_LIST_CAPACITY: Int = 16384
    private const val MAX_DESCRIBED_PROCESSES: Int = 20

    /** Returns `true` when any PID in [pids] matches one of [processNames] (case-insensitive). */
    fun hasProcessNamed(pids: Iterable<Long>, processNames: Set<String>): Boolean {
      if (processNames.isEmpty()) return false
      val normalizedNames = processNames.mapTo(HashSet()) { it.lowercase() }
      return pids.any { pid -> processExecutableName(pid)?.lowercase() in normalizedNames }
    }

    /**
     * Creates a Job Object with `JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE` and `JOB_OBJECT_LIMIT_BREAKAWAY_OK`,
     * then assigns [process] to it.
     *
     * Because Java's `ProcessBuilder` starts [process] before this call attaches the Job Object, a child spawned in
     * that startup window is outside the job. [ProcessExecutor] still avoids hanging on such a child via
     * `CancelSynchronousIo` and bounded stream closing.
     *
     * Returns `null` outside 64-bit Windows, if [process] already exited, or if attachment fails.
     */
    fun tryAttach(process: Process): WindowsProcessJob? {
      if (OS.CURRENT != OS.Windows || ADDRESS.byteSize() != 8L) return null
      return try {
        Arena.ofConfined().use { arena ->
          val callState = arena.allocate(WindowsKernel32.CALL_STATE)
          val jobHandle = WindowsProcessSupport.Handles.CREATE_JOB_OBJECT.invokeExact(
            callState,
            MemorySegment.NULL,
            MemorySegment.NULL,
          ) as MemorySegment
          if (jobHandle.address() == 0L) {
            logOutput("[WindowsProcessJob] CreateJobObjectW failed: error ${WindowsKernel32.lastError(callState)}")
            return null
          }

          var assigned = false
          try {
            val limits = arena.allocate(WindowsProcessSupport.JOBOBJECT_EXTENDED_LIMIT_INFORMATION)
            limits.set(JAVA_INT, WindowsProcessSupport.LIMIT_FLAGS_OFFSET, WindowsProcessSupport.ATTACHED_JOB_LIMIT_FLAGS)
            val configured = WindowsProcessSupport.Handles.SET_INFORMATION_JOB_OBJECT.invokeExact(
              callState,
              jobHandle,
              WindowsProcessSupport.JOB_OBJECT_EXTENDED_LIMIT_INFORMATION_CLASS,
              limits,
              WindowsProcessSupport.JOBOBJECT_EXTENDED_LIMIT_INFORMATION.byteSize().toInt(),
            ) as Int
            if (configured == 0) {
              logOutput("[WindowsProcessJob] SetInformationJobObject failed: error ${WindowsKernel32.lastError(callState)}")
              return null
            }

            val access = WindowsProcessSupport.PROCESS_SET_QUOTA or
              WindowsProcessSupport.PROCESS_TERMINATE or
              WindowsKernel32.PROCESS_QUERY_LIMITED_INFORMATION
            val processHandle = WindowsKernel32.openProcess(callState, access, process.pid())
            if (processHandle.address() == 0L) {
              if (process.isAlive) {
                logOutput(
                  "[WindowsProcessJob] OpenProcess failed for pid=${process.pid()}: " +
                  "error ${WindowsKernel32.lastError(callState)}"
                )
              }
              return null
            }

            try {
              val ok = WindowsProcessSupport.Handles.ASSIGN_PROCESS_TO_JOB_OBJECT.invokeExact(
                callState,
                jobHandle,
                processHandle,
              ) as Int
              if (ok == 0) {
                val error = WindowsKernel32.lastError(callState)
                val exitCode = WindowsKernel32.exitCode(processHandle)
                val alreadyExited = !process.isAlive || (exitCode != null && exitCode != WindowsKernel32.STILL_ACTIVE)
                if (!alreadyExited) {
                  logOutput("[WindowsProcessJob] AssignProcessToJobObject failed for pid=${process.pid()}: error $error")
                }
                return null
              }
              assigned = true
              WindowsProcessJob(jobHandle)
            }
            finally {
              WindowsKernel32.closeHandle(processHandle)
            }
          }
          finally {
            if (!assigned) {
              WindowsKernel32.closeHandle(jobHandle)
            }
          }
        }
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        logOutput("[WindowsProcessJob] Failed to attach Job Object to pid=${process.pid()}: ${e.message}")
        null
      }
    }

    private fun processExecutableName(pid: Long): String? {
      val command = ProcessHandle.of(pid).getOrNull()?.info()?.command()?.getOrNull() ?: return null
      return runCatching { Path.of(command).fileName?.toString() }.getOrNull()
    }

    private fun describeProcesses(pids: List<Long>): String {
      val described = pids.take(MAX_DESCRIBED_PROCESSES).joinToString(", ") { pid ->
        val name = processExecutableName(pid) ?: "unknown"
        "$pid ($name)"
      }
      val omittedCount = pids.size - MAX_DESCRIBED_PROCESSES
      return if (omittedCount > 0) "$described, and $omittedCount more" else described
    }
  }
}
