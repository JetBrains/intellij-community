// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.impl.stubs;

import com.intellij.lang.LanguageParserDefinitions;
import com.intellij.lang.ParserDefinition;
import com.intellij.psi.stubs.PsiFileStubImpl;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.tree.IFileElementType;
import com.intellij.util.io.StringRef;
import com.jetbrains.python.psi.FutureFeature;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.impl.PyFileImpl;
import com.jetbrains.python.psi.stubs.PyDunderAll;
import com.jetbrains.python.psi.stubs.PyFileStub;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.BitSet;
import java.util.List;


@ApiStatus.Internal
public class PyFileStubImpl extends PsiFileStubImpl<PyFile> implements PyFileStub {
  private final @Nullable PyDunderAll myDunderAll;
  private final BitSet myFutureFeatures; // stores IDs of features
  private final StringRef myDeprecationMessage;
  private final @NotNull IFileElementType myFileElementType;

  private static final int FUTURE_FEATURE_SET_SIZE = 32; // 32 features is ought to be enough for everybody! all bits fit into an int.

  public PyFileStubImpl(final PyFile file) {
    super(file);
    final PyFileImpl fileImpl = (PyFileImpl)file;
    myFutureFeatures = new BitSet(FUTURE_FEATURE_SET_SIZE);
    myDunderAll = fileImpl.calculateDunderAll();
    for (FutureFeature fuf : FutureFeature.values()) {
      myFutureFeatures.set(fuf.ordinal(), fileImpl.calculateImportFromFuture(fuf));
    }
    String message = fileImpl.extractDeprecationMessage();
    myDeprecationMessage = message == null ? null : StringRef.fromString(message);
    myFileElementType = fileElementTypeOf(file);
  }

  public PyFileStubImpl(@Nullable PyDunderAll dunderAll,
                        final BitSet future_features,
                        final StringRef deprecationMessage,
                        @NotNull IFileElementType fileElementType) {
    super(null);
    myDunderAll = dunderAll;
    myFutureFeatures = future_features;
    myDeprecationMessage = deprecationMessage;
    myFileElementType = fileElementType;
  }

  @Override
  public List<String> getDunderAll() {
    return myDunderAll == null ? null : myDunderAll.getNames();
  }

  @Override
  public @Nullable PyDunderAll getVersionedDunderAll() {
    return myDunderAll;
  }

  @Override
  public BitSet getFutureFeatures() {
    return myFutureFeatures;
  }

  @Override
  public String getDeprecationMessage() {
    return myDeprecationMessage == null ? null : myDeprecationMessage.getString();
  }

  /** The file node type of the language of the file. The stub serializer of the file is registered for it. */
  @Override
  public @NotNull IElementType getFileElementType() {
    return myFileElementType;
  }

  private static @NotNull IFileElementType fileElementTypeOf(@NotNull PyFile file) {
    ParserDefinition parserDefinition = LanguageParserDefinitions.INSTANCE.forLanguage(file.getLanguage());
    if (parserDefinition == null) {
      throw new IllegalStateException("No parser definition for " + file.getLanguage());
    }
    return parserDefinition.getFileNodeType();
  }
}
