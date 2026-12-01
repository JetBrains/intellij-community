// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.impl.stubs;

import com.intellij.psi.tree.IElementType;
import com.jetbrains.python.PyElementTypes;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import com.intellij.psi.stubs.IndexSink;
import com.intellij.psi.stubs.StubElement;
import com.intellij.psi.stubs.StubInputStream;
import com.intellij.psi.stubs.StubOutputStream;
import com.intellij.psi.util.QualifiedName;
import com.jetbrains.python.psi.PyDecorator;
import com.jetbrains.python.psi.impl.PyDecoratorImpl;
import com.jetbrains.python.psi.stubs.PyDecoratorStub;
import com.jetbrains.python.psi.stubs.PyDecoratorStubIndex;

import java.io.IOException;
import java.util.List;

/**
 * Actual serialized data of a decorator call.
 */
@ApiStatus.Internal
public class PyDecoratorCallElementType extends PyStubElementFactory<PyDecoratorStub, PyDecorator>
  implements PyCustomizableStubElementType<PyDecorator, PyCustomDecoratorStub, PyCustomDecoratorStubType<? extends PyCustomDecoratorStub>> {
  @Override
  public PyDecorator createPsi(@NotNull PyDecoratorStub stub) {
    return new PyDecoratorImpl(stub);
  }

  @Override
  public @NotNull PyDecoratorStub createStub(@NotNull PyDecorator psi, StubElement parentStub) {
    return new PyDecoratorStubImpl(psi.getQualifiedName(), psi.hasArgumentList(), parentStub, createCustomStub(psi));
  }

  @Override
  public @NotNull List<PyCustomDecoratorStubType<? extends PyCustomDecoratorStub>> getExtensions() {
    return PyCustomDecoratorStubType.EP_NAME.getExtensionList();
  }

  @Override
  public void serialize(@NotNull PyDecoratorStub stub, @NotNull StubOutputStream dataStream) throws IOException {
    QualifiedName.serialize(stub.getQualifiedName(), dataStream);
    dataStream.writeBoolean(stub.hasArgumentList());
    PyCustomDecoratorStub customStub = stub.getCustomStub(PyCustomDecoratorStub.class);
    serializeCustomStub(customStub, dataStream);
  }

  @Override
  public void indexStub(final @NotNull PyDecoratorStub stub, final @NotNull IndexSink sink) {
    // Index decorators stub by name (todo: index by FQDN as well!)
    final QualifiedName qualifiedName = stub.getQualifiedName();
    if (qualifiedName != null) {
      sink.occurrence(PyDecoratorStubIndex.KEY, qualifiedName.toString());
    }
    for (PyCustomDecoratorStubType<? extends PyCustomDecoratorStub> stubType : getExtensions()) {
      stubType.indexStub(stub, sink);
    }
  }

  @Override
  public @NotNull PyDecoratorStub deserialize(@NotNull StubInputStream dataStream, StubElement parentStub) throws IOException {
    QualifiedName q_name = QualifiedName.deserialize(dataStream);
    boolean hasArgumentList = dataStream.readBoolean();
    PyCustomDecoratorStub customStub = deserializeCustomStub(dataStream);
    return new PyDecoratorStubImpl(q_name, hasArgumentList, parentStub, customStub);
  }

  @Override
  protected @NotNull IElementType getStubElementType() {
    return PyElementTypes.DECORATOR_CALL;
  }
}
