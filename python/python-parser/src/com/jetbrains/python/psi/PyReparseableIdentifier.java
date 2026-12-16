package com.jetbrains.python.psi;

import com.intellij.lang.ASTFactory;
import com.intellij.lang.ASTNode;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.psi.PsiWhiteSpace;
import com.intellij.psi.impl.source.tree.LeafReparseKt;
import com.jetbrains.python.lexer.PythonHighlightingLexer;
import com.jetbrains.python.lexer.PythonLexer;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

@ApiStatus.Internal
public class PyReparseableIdentifier extends PyReparseableTokenType {

  @SuppressWarnings("LoggerInitializedWithForeignClass")
  private static final Logger LOG = Logger.getInstance(PyReparseableTokenType.class);

  /** The number of chars of the next token that the check lexes, so that it finds a string prefix before a string. */
  private static final int SUFFIX_LOOKAHEAD = 64;

  public PyReparseableIdentifier(@NotNull String debugName) {
    super(debugName);
  }

  @Override
  public @Nullable ASTNode reparseLeaf(@NotNull ASTNode leaf, @NotNull CharSequence newText) {
    if (!Registry.is("python.ast.leaves.incremental.reparse")) {
      return null;
    }
    if (LOG.isDebugEnabled()) {
      LOG.debug("Attempting to reparse leaf element of type" + this
                + "\nold text: \n" + leaf.getText()
                + "\n\nnew text: \n" + newText);
    }

    if (newText.isEmpty()) {
      LOG.debug("New text is empty");
      return null;
    }

    var lexingContainer = leaf.getTreeParent();
    if (lexingContainer == null) {
      LOG.debug("No re-lexing container for a leaf");
      return null;
    }

    PythonLexer lexer = new PythonHighlightingLexer(LanguageLevel.forElement(leaf.getPsi()));
    // A whitespace leaf can differ from the token of this lexer, so the check does not compare it.
    if (!LeafReparseKt.canReplaceLeafInNode(lexer, lexingContainer, leaf, newText, SUFFIX_LOOKAHEAD,
                                            node -> node instanceof PsiWhiteSpace)) {
      LOG.debug("Reparse is declined");
      return null;
    }

    LOG.debug("Reparse is successful");
    return ASTFactory.leaf(this, newText);
  }
}
