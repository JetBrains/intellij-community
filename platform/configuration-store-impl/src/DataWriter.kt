// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.io.BufferExposingByteArrayOutputStream
import com.intellij.openapi.vfs.SafeWriteRequestor
import com.intellij.util.LineSeparator
import com.intellij.util.io.outputStream
import com.intellij.util.io.safeOutputStream
import org.jdom.Element
import org.jetbrains.annotations.ApiStatus.Internal
import java.io.OutputStream
import java.io.Writer
import java.nio.file.Path

@Internal
interface DataWriter {
  fun writeTo(output: OutputStream, lineSeparator: LineSeparator, filter: DataWriterFilter? = null)

  fun hasData(filter: DataWriterFilter): Boolean

  fun writeTo(file: Path, requestor: Any?, lineSeparator: LineSeparator, useXmlProlog: Boolean) {
    file.writeStorageFile(requestor) { writeXml(it, lineSeparator, useXmlProlog) }
  }

  fun toBufferExposingByteArray(lineSeparator: LineSeparator): BufferExposingByteArrayOutputStream {
    val out = BufferExposingByteArrayOutputStream(1024)
    out.use { writeTo(it, lineSeparator) }
    return out
  }
}

internal fun Path.writeStorageFile(requestor: Any?, write: (OutputStream) -> Unit) {
  val output = if (SafeWriteRequestor.shouldUseSafeWrite(requestor)) safeOutputStream() else outputStream()
  output.use(write)
}

internal fun DataWriter.writeXml(output: OutputStream, lineSeparator: LineSeparator, useXmlProlog: Boolean) {
  if (useXmlProlog) {
    output.write(XML_PROLOG)
    output.write(lineSeparator.separatorBytes)
  }
  writeTo(output, lineSeparator)
}

@Internal
interface DataWriterFilter {
  enum class ElementLevel { ZERO, FIRST }

  fun toElementFilter(): JDOMUtil.ElementOutputFilter

  fun hasData(element: Element): Boolean
}

internal abstract class StringDataWriter : DataWriter {
  final override fun writeTo(output: OutputStream, lineSeparator: LineSeparator, filter: DataWriterFilter?) {
    output.bufferedWriter().use { writer ->
      writeTo(writer = writer, lineSeparator = lineSeparator.separatorString, filter = filter)
    }
  }

  internal abstract fun writeTo(writer: Writer, lineSeparator: String, filter: DataWriterFilter?)
}
