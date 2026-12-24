// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi

import com.intellij.openapi.project.Project
import com.intellij.testFramework.ChildrenReparseTestSupport
import com.intellij.testFramework.ChildrenReparseTestSupport.Companion.createFileWithDocument

/**
 * The samples and the chars of the random reparse checks of Java, for `JavaLeafReparseTest` and the exploratory test of Java.
 * The samples have each leaf type of the leaf reparse, lazy code blocks and an error.
 */
object JavaReparseSamples {
  val SAMPLES: List<String> = listOf(
    "class A {\n  int f = 12;\n  void m(String s) {\n    s = \"ab\" + 'c';\n  }\n  // one\n  /* two */ void n() { m(\"x\"); }\n}\n",
    "class B extends A {\n  int[] a = {1, 2};\n  void m() { if (a.length > 0) { return; } else { a = null; } }\n}\n",
    "class C {\n  void m() { int x = ; foo(1 2); }\n  int g\n}\n",
  )

  const val CHARS: String = "a1 ;{}()\"'/*\n="

  /** The support of the reparse checks with a new file without an editor for each case. */
  fun support(project: Project): ChildrenReparseTestSupport =
    ChildrenReparseTestSupport(project, open = { text, fileName -> createFileWithDocument(project, fileName, text) },
                               editor = { error("no editor") }, defaultFileName = "A.java")
}
