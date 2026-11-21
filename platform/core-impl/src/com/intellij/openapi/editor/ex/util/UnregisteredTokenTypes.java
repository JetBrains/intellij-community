// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.ex.util;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.psi.tree.IElementType;
import org.jetbrains.annotations.NotNull;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Logs one error for each token type without an index that a lexer gives to {@link PlainTokenStorage} or {@link StatefulTokenStorage}.
 * The set keeps the names of the types, not the types, so that an unloaded plugin does not stay in memory.
 * The set keeps at most {@link #MAX_REPORTED} names, so a lexer that makes new names does not grow it without a limit.
 */
final class UnregisteredTokenTypes {
  private static final Logger LOG = Logger.getInstance(UnregisteredTokenTypes.class);
  private static final int MAX_REPORTED = 100;
  private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();

  private UnregisteredTokenTypes() {
  }

  static void reportOnce(@NotNull IElementType tokenType) {
    if (REPORTED.size() < MAX_REPORTED && REPORTED.add(tokenType.getClass().getName() + ':' + tokenType)) {
      LOG.error(new IllegalArgumentException(
        "Token type " + tokenType + " is not registered and cannot be used in a lexer editor highlighter."));
    }
  }
}
