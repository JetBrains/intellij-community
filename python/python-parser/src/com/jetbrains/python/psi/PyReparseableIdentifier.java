package com.jetbrains.python.psi;

import com.intellij.lang.ASTFactory;
import com.intellij.lang.ASTNode;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiWhiteSpace;
import com.intellij.psi.impl.source.tree.LeafReparseKt;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.PythonLanguage;
import com.jetbrains.python.lexer.PythonHighlightingLexer;
import com.jetbrains.python.lexer.PythonLexer;
import com.jetbrains.python.parsing.console.PythonConsoleData;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Set;

@ApiStatus.Internal
public class PyReparseableIdentifier extends PyReparseableTokenType {

  @SuppressWarnings("LoggerInitializedWithForeignClass")
  private static final Logger LOG = Logger.getInstance(PyReparseableTokenType.class);

  /** The number of chars of the next token that the check lexes, so that it finds a string prefix before a string. */
  private static final int SUFFIX_LOOKAHEAD = 64;

  /**
   * The identifier texts that the parser reads.
   * `_` is a wildcard pattern. `type`, `match`, `case` and `lazy` start a statement.
   * `async` and `await` are keywords in an async scope before Python 3.7.
   * `print` is a keyword in Python 2, and `print_function` of `__future__` turns this off.
   */
  private static final Set<String> SOFT_KEYWORDS = Set.of(
    "_", PyNames.TYPE, PyNames.MATCH, PyNames.CASE, PyNames.LAZY, PyNames.ASYNC, PyNames.AWAIT, PyNames.PRINT,
    PyNames.FUTURE_MODULE, FutureFeature.PRINT_FUNCTION.toString()
  );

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

    // The lexer and the parser of Cython and of the console read more identifier texts, for example `cpdef` or a magic command.
    PsiFile file = leaf.getPsi().getContainingFile();
    if (file == null || !file.getLanguage().is(PythonLanguage.INSTANCE) || PythonConsoleData.isConsole(file)) {
      LOG.debug("Not a plain Python file");
      return null;
    }

    if (SOFT_KEYWORDS.contains(leaf.getText()) || SOFT_KEYWORDS.contains(newText.toString())) {
      LOG.debug("The parser reads the old or the new text");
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
