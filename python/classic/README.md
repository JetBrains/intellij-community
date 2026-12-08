The `intellij.python.community.impl.classic` module contains the Python features built on the IDE's own code insight that originally lived in `intellij.python.community.impl`.
In the LSP mode, a language server replaces that code insight, so the IDE does not load the module.

If a feature must also work in the LSP mode, put it in `intellij.python.community.impl` instead.
