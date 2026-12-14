// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diagnostic.hprof.action

import com.intellij.diagnostic.LowMemoryNotifier
import com.intellij.diagnostic.hprof.parser.RecordType
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.sun.management.HotSpotDiagnosticMXBean
import java.io.IOException
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * The heap dump that the JVM writes on the first `OutOfMemoryError` of this process because of `-XX:+HeapDumpOnOutOfMemoryError`.
 */
internal object JvmHeapDump {
  private val LOG = logger<JvmHeapDump>()

  /** The tokens that the JVM expands in `-XX:HeapDumpPath`: `%p` for the process ID and `%%` for the percent sign. */
  private val PATH_TOKEN = Regex("%[p%]")

  /** The size of the `HEAP_DUMP_END` record: a 1-byte tag, a 4-byte time and a 4-byte body length of 0. */
  private const val HEAP_DUMP_END_SIZE = 9

  /** The longest time from the dump of an `OutOfMemoryError` to the report of the same error. */
  private const val MAX_REPORT_DELAY_MILLIS = 5 * 60_000L

  private val found = AtomicBoolean()

  /**
   * Returns the complete heap dump that the JVM wrote for this process, or `null`.
   * The JVM writes at most one such dump per process, so the function returns it at most once.
   * Each call logs the result.
   */
  fun find(): Path? {
    try {
      val path = findForCurrentProcess() ?: return null
      if (!found.compareAndSet(false, true)) {
        LOG.info("Ignored the heap dump '$path' because an earlier report of this process used it")
        return null
      }
      LOG.info("Using the heap dump that the JVM wrote on OutOfMemoryError: ${describe(path)}")
      return path
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      LOG.warn("Cannot find the heap dump that the JVM wrote on OutOfMemoryError", e)
      return null
    }
  }

  private fun findForCurrentProcess(): Path? {
    val diagnostic = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean::class.java)
    if (diagnostic.getVMOption("HeapDumpOnOutOfMemoryError").value != "true") {
      LOG.info("Found no heap dump that the JVM wrote on OutOfMemoryError because -XX:+HeapDumpOnOutOfMemoryError is off")
      return null
    }
    val path = resolve(diagnostic.getVMOption("HeapDumpPath").value, ProcessHandle.current().pid())
    // A file older than the process belongs to an earlier process with the same process ID.
    // A dump much older than the first reported error belongs to an earlier error that some code caught without a report.
    val sinceMillis = maxOf(ManagementFactory.getRuntimeMXBean().startTime,
                            LowMemoryNotifier.getFirstOutOfMemoryErrorTime() - MAX_REPORT_DELAY_MILLIS)
    return path.takeIf { isCompleteDumpSince(it, sinceMillis) }
  }

  /**
   * Returns the file that the JVM of the process [pid] writes for [heapDumpPathOption], the value of `-XX:HeapDumpPath`.
   * For a directory or an empty value, the JVM names the file `java_pid<pid>.hprof`.
   */
  fun resolve(heapDumpPathOption: String, pid: Long): Path {
    val expanded = PATH_TOKEN.replace(heapDumpPathOption) { if (it.value == "%p") pid.toString() else "%" }
    val path = Path.of(expanded).toAbsolutePath()
    return if (path.isDirectory()) path.resolve("java_pid$pid.hprof") else path
  }

  /**
   * Returns `true` if [path] is a complete heap dump that was written at [sinceMillis] or later.
   * The JVM writes the `HEAP_DUMP_END` record last, so a dump in progress does not end with it.
   */
  fun isCompleteDumpSince(path: Path, sinceMillis: Long): Boolean {
    if (!path.isRegularFile()) {
      LOG.info("Found no heap dump at '$path'")
      return false
    }
    val modified = path.getLastModifiedTime()
    if (modified.toMillis() < sinceMillis) {
      LOG.info("Ignored the heap dump '$path' because it was written at $modified, before ${FileTime.fromMillis(sinceMillis)}")
      return false
    }
    if (!endsWithHeapDumpEnd(path)) {
      LOG.info("Ignored the heap dump '$path' because it does not end with the HEAP_DUMP_END record")
      return false
    }
    return true
  }

  private fun endsWithHeapDumpEnd(path: Path): Boolean {
    FileChannel.open(path, StandardOpenOption.READ).use { channel ->
      val size = channel.size()
      if (size < HEAP_DUMP_END_SIZE) return false
      val record = ByteBuffer.allocate(HEAP_DUMP_END_SIZE)
      while (record.hasRemaining()) {
        if (channel.read(record, size - record.remaining()) < 0) return false
      }
      return record.get(0) == RecordType.HeapDumpEnd.value.toByte() && record.getInt(5) == 0
    }
  }

  private fun describe(path: Path): String {
    return try {
      "'$path', ${Files.size(path)} bytes, file store type ${Files.getFileStore(path).type()}"
    }
    catch (_: IOException) {
      "'$path'"
    }
  }
}
