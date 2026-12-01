package com.jetbrains.python.psi.impl.stubs

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.psi.stubs.IndexSink
import com.jetbrains.python.psi.PyDecorator
import com.jetbrains.python.psi.stubs.PyDecoratorStub
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
interface PyCustomDecoratorStubType<T : PyCustomDecoratorStub> : PyCustomStubType<PyDecorator, T> {
  /** Adds the custom stub of [stub] to the stub indexes, when [stub] has a custom stub of this type. */
  fun indexStub(stub: PyDecoratorStub, sink: IndexSink) {}

  companion object {
    @JvmField
    val EP_NAME = ExtensionPointName.create<PyCustomDecoratorStubType<out PyCustomDecoratorStub>>("Pythonid.customDecoratorStubType")
  }
}