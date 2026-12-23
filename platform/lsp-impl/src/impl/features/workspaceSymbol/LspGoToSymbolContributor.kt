package com.intellij.platform.lsp.impl.features.workspaceSymbol

import org.eclipse.lsp4j.SymbolKind

internal class LspGoToSymbolContributor : LspWorkspaceSymbolContributor() {
  /**
   * `#` joins the owner and the member in a Copy Reference text, e.g. `pkg.Outer.Inner#work(int)`, so Go to Symbol must
   * read it as a separator: `DefaultChooseByNameItemProvider` splits the name part off the pattern by the separators of the
   * model and matches the qualified name of an item with the same split.
   *
   * The platform takes one separator per contributor, so `$` of a stack trace, e.g. `pkg.Outer$Inner#work`, is not one:
   * `ChooseByNamePopup.patternToDetectAnonymousClasses` already drops the `$1` of an anonymous class, and a `$` separator
   * would split the JVM names that have `$` of their own. Such a query matches the name part alone, not the qualifier.
   */
  override fun getQualifiedNameSeparator(): String = "#"

  override fun shouldAcceptSymbolKind(symbolKind: SymbolKind): Boolean = true
}