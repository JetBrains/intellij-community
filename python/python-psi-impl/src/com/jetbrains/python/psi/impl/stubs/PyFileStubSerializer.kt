// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.impl.stubs

import com.google.common.collect.RangeSet
import com.intellij.openapi.util.Version
import com.intellij.psi.stubs.IndexSink
import com.intellij.psi.stubs.StubElement
import com.intellij.psi.stubs.StubInputStream
import com.intellij.psi.stubs.StubOutputStream
import com.intellij.psi.stubs.StubSerializer
import com.intellij.psi.tree.IFileElementType
import com.jetbrains.python.psi.PyFileElementType
import com.jetbrains.python.psi.stubs.PyDunderAll
import com.jetbrains.python.psi.stubs.PyFileStub
import org.jetbrains.annotations.ApiStatus
import java.util.BitSet

/**
 * Serializes the file stub of a Python file whose file node type is a plain [IFileElementType].
 * [externalId] stays the id of the former `IStubFileElementType` of the language, so the stored stubs keep their ids.
 * A dialect with its own [PyFileElementType] delegates to [write] and [read], so the format has one home.
 */
@ApiStatus.Internal
class PyFileStubSerializer(private val fileElementType: IFileElementType, private val externalId: String) :
  StubSerializer<PyFileStub> {
  override fun getExternalId(): String = externalId

  override fun serialize(stub: PyFileStub, dataStream: StubOutputStream): Unit = write(stub, dataStream)

  override fun deserialize(dataStream: StubInputStream, parentStub: StubElement<*>?): PyFileStub = read(dataStream, fileElementType)

  override fun indexStub(stub: PyFileStub, sink: IndexSink) {
  }

  companion object {
    /** The [FutureFeature][com.jetbrains.python.psi.FutureFeature] ids fit into an `int`, see [PyFileStubImpl]. */
    private const val FUTURE_FEATURE_BITS = 32

    @JvmStatic
    fun write(stub: PyFileStub, dataStream: StubOutputStream) {
      writeDunderAll(dataStream, stub.versionedDunderAll)
      writeBitSet(dataStream, stub.futureFeatures)
      dataStream.writeName(stub.deprecationMessage)
    }

    /** Reads a file stub whose file node type is [fileElementType]. */
    @JvmStatic
    fun read(dataStream: StubInputStream, fileElementType: IFileElementType): PyFileStub {
      val all = readDunderAll(dataStream)
      val futureFeatures = readBitSet(dataStream)
      val deprecationMessage = dataStream.readName()
      return PyFileStubImpl(all, futureFeatures, deprecationMessage, fileElementType)
    }

    private fun writeDunderAll(dataStream: StubOutputStream, dunderAll: PyDunderAll?) {
      PyFileElementType.writeNullableList(dataStream, dunderAll?.names)
      if (dunderAll == null) return
      dataStream.writeVarInt(dunderAll.gatedVersions.size)
      for ((index, versions) in dunderAll.gatedVersions) {
        dataStream.writeVarInt(index)
        serializeVersions(versions, dataStream)
      }
    }

    private fun readDunderAll(dataStream: StubInputStream): PyDunderAll? {
      val names = PyFileElementType.readNullableList(dataStream) ?: return null
      val gatedVersions = LinkedHashMap<Int, RangeSet<Version>>()
      repeat(dataStream.readVarInt()) {
        val index = dataStream.readVarInt()
        gatedVersions[index] = deserializeVersions(dataStream)
      }
      return PyDunderAll(names, gatedVersions)
    }

    private fun readBitSet(dataStream: StubInputStream): BitSet {
      val result = BitSet(FUTURE_FEATURE_BITS)
      val bits = dataStream.readInt()
      for (i in 0 until FUTURE_FEATURE_BITS) {
        result.set(i, bits and (1 shl i) != 0)
      }
      return result
    }

    private fun writeBitSet(dataStream: StubOutputStream, bitSet: BitSet) {
      var result = 0
      for (i in 0 until FUTURE_FEATURE_BITS) {
        if (bitSet.get(i)) {
          result = result or (1 shl i)
        }
      }
      dataStream.writeInt(result)
    }
  }
}
