// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.platform.ijent.spi

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.diagnostic.Attachment
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.eel.ReadResult
import com.intellij.platform.eel.channels.EelDelicateApi
import com.intellij.platform.eel.channels.EelReceiveChannel
import com.intellij.platform.eel.channels.EelReceiveChannelException
import com.intellij.platform.eel.channels.PeekableEelReceiveChannel
import com.intellij.platform.eel.channels.readLine
import com.intellij.platform.eel.channels.readUntil
import com.intellij.platform.eel.channels.useLines
import com.intellij.platform.eel.fs.EelFileSystemApi
import com.intellij.platform.eel.fs.openForReading
import com.intellij.platform.eel.getOrThrow
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.ijent.IjentLog
import com.intellij.platform.ijent.IjentLogger
import com.intellij.platform.ijent.IjentProcessExited
import com.intellij.platform.ijent.IjentScope
import com.intellij.platform.util.annotations.VisibleToClasses
import com.intellij.util.causeChain
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.jetbrains.annotations.ApiStatus
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets.US_ASCII
import java.time.ZonedDateTime
import java.time.format.DateTimeParseException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toKotlinDuration

@ApiStatus.Internal
object IjentSessionMediatorUtils {
  @VisibleToClasses(
    "com.intellij.platform.ijent.ssh.impl.SshTransportSupervisor",
  )
  suspend fun ijentProcessStderrLogger(
    errorStream: EelReceiveChannel,
    ijentLabel: String,
    lastStderrMessages: MutableSharedFlow<String?>,
    foreignStderrLog: IjentForeignStderrLog = IjentForeignStderrLog.Default,
  ) {
    val lineConsumer = createIjentStderrLineConsumer(ijentLabel, lastStderrMessages, foreignStderrLog)
    try {
      // `useLines` reads the stderr stream with a blocking call that parks its thread for the whole IJent
      // session. Keep that thread on `IjentThreadPool` instead of the default `Dispatchers.IO`, otherwise a
      // `DefaultDispatcher-worker-*` thread (not whitelisted by `ThreadLeakTracker`) is reported as a leak.
      errorStream.useLines(IjentThreadPool.coroutineContext) { lines ->
        for (line in lines) {
          yield()
          lineConsumer.consume(line)
        }
      }
    }
    catch (err: IOException) {
      IjentLogger.LIFETIME_LOG.debug { "$ijentLabel bootstrap got an error: $err" }
    }
    finally {
      foreignStderrLog.stderrEnded()
      lineConsumer.complete()
    }
  }

  /**
   * Follows the log file of an IJent started with `--log-file` (see [com.intellij.platform.ijent.IJENT_LOG_FILE_NAME]) and sends
   * its lines to the same parser as [ijentProcessStderrLogger]. IJent writes its log to stderr until it answers the first RPC, and
   * only to the file after that, so the two streams never overlap.
   *
   * Start it right after the session is created; it runs until cancelled. A read during an outage parks like any other call.
   * The file is opened once, and the handle is held: IJent recognizes it and does not log the reads of its own log.
   * Any failure logs one warning and ends the follower.
   */
  @OptIn(EelDelicateApi::class)
  suspend fun followIjentLogFile(
    fs: EelFileSystemApi,
    path: EelPath,
    ijentLabel: String,
    foreignStderrLog: IjentForeignStderrLog = IjentForeignStderrLog.Default,
  ) {
    val logLine = LogIjentStderr(foreignStderrLog)
    try {
      val reader = fs.openForReading(path).autoCloseAfterEof(false).eelIt().getOrThrow { IOException("Cannot open $path: $it") }
      try {
        val follower = IjentLogFileFollower(
          read = { buf, offset -> reader.read(buf, offset).getOrThrow { IOException("Cannot read $path: $it") } },
          onLine = { line -> logLine(ijentLabel, line) },
        )
        var pause = IJENT_LOG_POLL_MIN_DELAY
        while (true) {
          pause = nextIjentLogPollDelay(pause, grew = follower.poll())
          delay(pause)
        }
      }
      finally {
        withContext(NonCancellable) {
          try {
            // A dead or disconnected session may never answer, and nothing should wait for it here.
            withTimeoutOrNull(IJENT_LOG_CLOSE_TIMEOUT) { reader.close() }
          }
          catch (err: Throwable) {
            rethrowControlFlowException(err)
            IjentLogger.OTHER_LOG.debug { "$ijentLabel: failed to close the IJent log file $path: $err" }
          }
        }
      }
    }
    catch (err: Throwable) {
      rethrowControlFlowException(err)
      if (err is EelUnavailableException) {
        IjentLogger.LIFETIME_LOG.debug { "$ijentLabel: the IJent log file follower ended with the session: $err" }
      }
      else {
        IjentLogger.OTHER_LOG.warn("$ijentLabel: stopped following the IJent log file $path: $err")
      }
    }
  }

  private fun createIjentStderrLineConsumer(
    ijentLabel: String,
    lastStderrMessages: MutableSharedFlow<String?>,
    foreignStderrLog: IjentForeignStderrLog = IjentForeignStderrLog.Default,
  ): IjentStderrLineConsumer {
    val logIjentStderr = LogIjentStderr(foreignStderrLog)
    return IjentStderrLineConsumer(lastStderrMessages) { line ->
      logIjentStderr(ijentLabel, line)
    }
  }

  private class IjentStderrLineConsumer(
    private val lastStderrMessages: MutableSharedFlow<String?>,
    private val lineLogger: (String) -> Unit,
  ) {
    suspend fun consume(line: String) {
      if (line.isNotEmpty()) {
        lineLogger(line)
        lastStderrMessages.emit(line)
      }
    }

    suspend fun complete() {
      lastStderrMessages.emit(null)
    }
  }

  private val ijentLogMessageRegex = Regex(
    """
^
(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d+\S*)
\s+
(\w+)
\s+
(.*)
""",
    RegexOption.COMMENTS,
  )

  private val logTargets: Map<String, IjentLog> by lazy {
    IjentLogger.ALL_LOGGERS.mapKeys { (loggerName, _) ->
      loggerName.removePrefix("#com.intellij.platform.ijent.")
    }
  }

  private class LogIjentStderr(private val foreignStderrLog: IjentForeignStderrLog) {
    private var lastLoggingHandler: ((String) -> Unit)? = null

    operator fun invoke(ijentLabel: String, line: String) {
      val hostDateTime = ZonedDateTime.now()

      val (rawRemoteDateTime, level, message) =
        ijentLogMessageRegex.matchEntire(line)?.destructured
        ?: run {
          val message = "$ijentLabel log: $line"
          // Not IJent's own log format — typically raw OpenSSH client output. Map a recognizable OpenSSH
          // level prefix (debug1/2/3, error/fatal, warning) onto the matching IJent level, so that e.g.
          // `debug1: ...` chatter is no longer logged at INFO. Remember the resolved handler so that a
          // following continuation line (which carries no prefix of its own) keeps the same level.
          // It's important to always log such messages; unrecognized lines honor an earlier debug-only
          // routing when present, otherwise default to INFO so they always stay visible.
          val opensshHandler = opensshLevelHandler(line)
          if (opensshHandler != null) {
            lastLoggingHandler = opensshHandler
          }
          val logger = opensshHandler ?: lastLoggingHandler ?: foreignStderrLog::info
          logger(message)
          return
        }

      val dateTimeDiff = try {
        java.time.Duration.between(hostDateTime, ZonedDateTime.parse(rawRemoteDateTime)).toKotlinDuration()
      }
      catch (_: DateTimeParseException) {
        val logger = lastLoggingHandler ?: IjentLogger.OTHER_LOG::info
        logger(message)
        return
      }

      val logger: ((String) -> Unit)? = run {
        val logTargetPrefix = message
          .take(256)  // I hope that there will never be a span/target name longer than 256 characters.
          .split("ijent::-", limit = 2)
          .getOrNull(1)
          ?.substringBefore("::")
          ?.takeWhile { it.isLetter() || it == '_' }

        val logger = logTargets[logTargetPrefix] ?: IjentLogger.OTHER_LOG

        when (level) {
          "TRACE" -> if (logger.isTraceEnabled) logger::trace else null
          "INFO" -> logger::info
          "WARN" -> logger::warn
          "ERROR" -> logger::error
          "DEBUG" -> if (logger.isDebugEnabled) logger::debug else null
          else -> lastLoggingHandler
        }
      }

      lastLoggingHandler = logger

      if (logger == null) {
        return
      }


      logger(buildString {
        append(ijentLabel)
        append(" log: ")
        if (dateTimeDiff.absoluteValue > 50.milliseconds) {  // The timeout is taken at random.
          append(rawRemoteDateTime)
          append(" (time diff ")
          append(dateTimeDiff)
          append(") ")
        }
        append(message)
      })
    }

    /**
     * Maps a raw OpenSSH stderr line onto the matching [logger] handler, or `null` when the line carries no
     * recognizable OpenSSH level tag (so the caller keeps its default handling). The level classification
     * itself lives in the pure, unit-testable [classifyOpensshStderrLine].
     */
    private fun opensshLevelHandler(line: String): ((String) -> Unit)? =
      when (classifyOpensshStderrLine(line)) {
        OpensshStderrLevel.TRACE -> foreignStderrLog::trace
        OpensshStderrLevel.DEBUG -> foreignStderrLog::debug
        OpensshStderrLevel.WARN -> foreignStderrLog::warn
        OpensshStderrLevel.ERROR -> foreignStderrLog::error
        null -> null
      }
  }

  @VisibleToClasses(
    "com.intellij.platform.ijent.IjentProcessUtilTest",
  )
  suspend fun ijentProcessExitCodeHandler(
    ijentLabel: String,
    lastStderrMessages: MutableSharedFlow<String?>,
    exitCode: Int,
    isExitExpected: Boolean,
    exitFollowsSessionFailure: Boolean,
  ): Nothing {
    if (isExitExpected) {
      // TODO Maybe, `isExitExpected` should be a String to let SPI providers define the error message.
      //  For example, instead of "Ijent exited with code 123" it could be "The Docker container was destroyed by the user".
      val error = EelUnavailableException.IntendedExit("IJent process exited expectedly with the code $exitCode", null)
      if (exitFollowsSessionFailure) {
        // The failing session closed its transport, and IJent exited normally because of it.
        // So this exit must not hide the symptom as a root cause.
        IjentLogger.LIFETIME_LOG.debug { "IJent process exited successfully after the session started to end because of a symptom" }
      }
      else {
        currentCoroutineContext()[IjentScope.Key]?.destroy(error)
        IjentLogger.LIFETIME_LOG.debug { error.message }
      }
      // Carrying the domain exception as the cancellation cause makes expected shutdown look like a test failure.
      throw error
    }
    else {
      val error = withContext(NonCancellable) {
        val stderr = StringBuilder()
        val timeoutResult: Unit? = withTimeoutOrNull(1.seconds) {
          collectLines(lastStderrMessages, stderr)
        }
        if (timeoutResult == null) stderr.append("\n<didn't collect the whole stderr>")

        IjentProcessExited(
          "The process $ijentLabel suddenly exited with the code $exitCode",
          null,
          Attachment("stderr", stderr.toString()),
        ).also {
          currentCoroutineContext()[IjentScope.Key]?.destroy(it)
        }
      }
      // TODO IJPL-198706 When IJent unexpectedly terminates, users should be asked for further actions.
      IjentLogger.OTHER_LOG.warn(error)
      throw error
    }
  }

  private suspend fun collectLines(lastStderrMessages: SharedFlow<String?>, stderr: StringBuilder) {
    lastStderrMessages
      .takeWhile { it != null }
      .filterNotNull()
      .collect { msg ->
        stderr.append(msg)
        stderr.append("\n")
      }
  }

  @OptIn(DelicateCoroutinesApi::class)
  @VisibleToClasses(
    "com.intellij.platform.ijent.spi.IjentSessionProcessMediator",
  )
  internal suspend fun ijentProcessFinalizer(
    ijentLabel: String,
    mediatorFinalizer: suspend () -> Unit,
  ): Nothing {
    try {
      awaitCancellation()
    }
    catch (err: Exception) {
      val actualErrors = err.causeChain().filterTo(mutableListOf()) { it !is CancellationException }

      val existingIjentUnavailableException = actualErrors.filterIsInstance<EelUnavailableException>().firstOrNull()
      if (existingIjentUnavailableException != null) {
        currentCoroutineContext()[IjentScope.Key]?.destroy(existingIjentUnavailableException)
        throw existingIjentUnavailableException
      }

      if (actualErrors.isEmpty()) {
        // A plain cancellation is an application-initiated close; publish the canonical reason but keep the control flow.
        val closed = EelUnavailableException.IntendedExit("The coroutine scope of $ijentLabel was cancelled", err)
        currentCoroutineContext()[IjentScope.Key]?.destroy(closed)
      }
      // A real failure is not an application close; the exit-code handler publishes the authoritative reason.
      throw err
    }
    finally {
      withContext(NonCancellable) {
        // After a symptom, IJent can still report the root cause, for example its exit code. A kill now would replace it.
        currentCoroutineContext()[IjentScope.Key]?.awaitExitReasonResolution()
        mediatorFinalizer()
      }
    }
  }

  @VisibleToClasses(
    "com.intellij.platform.ijent.spi.IjentShellBootstrapKt",
    "com.intellij.platform.ijent.spi.ShellProcessWrapper",
  )
  internal suspend fun PeekableEelReceiveChannel.readLineOrThrow(
    charset: Charset,
    msg: String = "Communication terminated unexpectedly",
  ): String {
    var cause: Throwable? = null
    var result: String? = null
    try {
      result = this.readLine(charset)
    }
    catch (err: EelReceiveChannelException) {
      cause = err
    }
    if (result != null) {
      return result
    }
    val error = EelUnavailableException.CommunicationFailure(msg, cause)
    throw error
  }

  @VisibleToClasses(
    "com.intellij.platform.ijent.impl.base.GrpcIjentSessionProviderKt",
  )
  suspend fun PeekableEelReceiveChannel.readLineUntilPipeOrThrow(msg: String = "Communication terminated unexpectedly"): String {
    val line = StringBuilder()
    try {
      val pipeReached = readUntil('|'.code.toByte()) { buffer, _ ->
        line.append(US_ASCII.decode(buffer))
      }
      if (!pipeReached) {
        throw EelUnavailableException.CommunicationFailure(msg, null)
      }
    }
    catch (err: EelReceiveChannelException) {
      throw EelUnavailableException.CommunicationFailure(msg, err)
    }
    return line.toString()
  }
}

private val IJENT_LOG_POLL_MIN_DELAY: Duration = 1.seconds
private val IJENT_LOG_POLL_MAX_DELAY: Duration = 5.seconds
private val IJENT_LOG_CLOSE_TIMEOUT: Duration = 5.seconds

/** The pause before the next poll of the IJent log file: short while it grows, doubled up to a cap while it is idle. */
internal fun nextIjentLogPollDelay(current: Duration, grew: Boolean): Duration =
  if (grew) IJENT_LOG_POLL_MIN_DELAY else (current * 2).coerceIn(IJENT_LOG_POLL_MIN_DELAY, IJENT_LOG_POLL_MAX_DELAY)

/**
 * Reads the log file of IJent by offset, one [poll] at a time, and gives its complete lines to [onLine].
 * A partial last line is held until its newline arrives.
 *
 * IJent truncates the file to 0 at its size cap. A stat by path would make IJent log, so instead each chunk read starts
 * with the last [OVERLAP_SIZE] bytes that the follower has already seen. Fewer bytes or other bytes mean that the file
 * was truncated, and the follower starts again from 0. This also catches a truncation followed by growth past the old
 * offset, between two polls or between two chunks of one poll.
 *
 * [read] is a positional read like [com.intellij.platform.eel.fs.EelOpenedFile.Reader.read]; it throws on failure.
 */
internal class IjentLogFileFollower(
  private val read: suspend (buf: ByteBuffer, offset: Long) -> ReadResult,
  private val onLine: (String) -> Unit,
) {
  private val buffer = ByteBuffer.allocate(READ_BUFFER_SIZE)

  /** The number of bytes consumed from the start of the file. */
  private var offset = 0L

  /** The last bytes before [offset], at most [OVERLAP_SIZE]. */
  private var overlap = ByteArray(0)

  private val partialLine = ByteArrayOutputStream()

  /** Reads to the end of the file. Returns true if the file had new bytes. */
  suspend fun poll(): Boolean {
    var grew = false
    while (true) {
      when (readChunk()) {
        Chunk.TRUNCATED -> {
          // The rest of a partial line was cut away with the old content. Its start is better than nothing.
          emitPartialLine()
          offset = 0
          overlap = ByteArray(0)
        }
        Chunk.MORE -> grew = true
        Chunk.LAST -> return true
        Chunk.NONE -> return grew
      }
    }
  }

  /** Reads [overlap] again before [offset], checks it, then consumes the new bytes of one read after it. */
  private suspend fun readChunk(): Chunk {
    val expected = overlap
    var position = offset - expected.size
    var matched = 0
    while (true) {
      buffer.clear()
      val result = read(buffer, position)
      buffer.flip()
      val empty = !buffer.hasRemaining()
      position += buffer.remaining()
      while (matched < expected.size && buffer.hasRemaining()) {
        if (buffer.get() != expected[matched]) return Chunk.TRUNCATED
        matched++
      }
      if (buffer.hasRemaining()) {
        consume(buffer)
        return if (result == ReadResult.EOF) Chunk.LAST else Chunk.MORE
      }
      if (empty || result == ReadResult.EOF) {
        return if (matched < expected.size) Chunk.TRUNCATED else Chunk.NONE
      }
    }
  }

  private fun consume(chunk: ByteBuffer) {
    val start = chunk.position()
    val end = chunk.limit()
    offset += end - start
    rememberOverlap(chunk, start, end)
    for (i in start until end) {
      val byte = chunk.get(i)
      if (byte == NEWLINE) {
        emitPartialLine()
      }
      else {
        partialLine.write(byte.toInt())
      }
    }
    chunk.position(end)
  }

  private fun rememberOverlap(chunk: ByteBuffer, start: Int, end: Int) {
    val size = end - start
    val old = overlap
    val kept = minOf(old.size, OVERLAP_SIZE - minOf(size, OVERLAP_SIZE))
    val fromChunk = minOf(size, OVERLAP_SIZE)
    overlap = ByteArray(kept + fromChunk) { i ->
      if (i < kept) old[old.size - kept + i] else chunk.get(end - fromChunk + i - kept)
    }
  }

  private fun emitPartialLine() {
    val line = partialLine.toString(Charsets.UTF_8).removeSuffix("\r")
    partialLine.reset()
    if (line.isNotEmpty()) {
      onLine(line)
    }
  }

  private enum class Chunk {
    /** The file does not have [overlap] before [offset] any more. */
    TRUNCATED,

    /** New bytes, and the file may have more. */
    MORE,

    /** New bytes up to the end of the file. */
    LAST,

    /** No new bytes. */
    NONE,
  }

  private companion object {
    const val READ_BUFFER_SIZE = 64 * 1024
    const val OVERLAP_SIZE = 64
    const val NEWLINE = '\n'.code.toByte()
  }
}

/**
 * OpenSSH stderr log levels that [IjentSessionMediatorUtils]'s stderr handler recognizes and re-maps onto
 * IJent log levels.
 */
internal enum class OpensshStderrLevel { TRACE, DEBUG, WARN, ERROR }

/**
 * Best-effort classification of a raw OpenSSH client stderr line into an [OpensshStderrLevel].
 *
 * OpenSSH's `do_log` (log.c) prefixes stderr output with a lowercase level tag: `debug1:`, `debug2:` and
 * `debug3:` are always present, while `error:`/`fatal:` are added when OpenSSH logs through a handler rather
 * than bare stderr. The client additionally emits human-facing `Warning:` notices. Recognizing these tags
 * lets the mediator log OpenSSH's own chatter at DEBUG/TRACE and its problems at WARN/ERROR instead of dumping
 * everything at INFO.
 *
 * The tag must be a single whitespace-free token ending at the first `": "`, so ordinary sentences that
 * merely contain a colon (e.g. `Connection to host closed: bye`) and progname-prefixed lines without a level
 * tag (e.g. `ssh: Could not resolve host "fakebox"`) are deliberately left unclassified: this returns `null`
 * for them and the caller keeps its default handling.
 */
internal fun classifyOpensshStderrLine(line: String): OpensshStderrLevel? {
  val tag = line.substringBefore(": ", missingDelimiterValue = "")
  if (tag.isEmpty() || tag.any(Char::isWhitespace)) return null
  return when (tag.lowercase()) {
    "debug1" -> OpensshStderrLevel.DEBUG
    "debug2", "debug3" -> OpensshStderrLevel.TRACE
    "error", "fatal" -> OpensshStderrLevel.ERROR
    "warning", "warn" -> OpensshStderrLevel.WARN
    else -> null
  }
}
