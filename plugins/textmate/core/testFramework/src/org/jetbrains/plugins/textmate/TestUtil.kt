package org.jetbrains.plugins.textmate

import org.jetbrains.annotations.NonNls
import org.jetbrains.plugins.textmate.bundles.BundleType
import org.jetbrains.plugins.textmate.bundles.TextMateBundleReader
import org.jetbrains.plugins.textmate.bundles.TextMateFileNameMatcher
import org.jetbrains.plugins.textmate.bundles.readSublimeBundle
import org.jetbrains.plugins.textmate.bundles.readTextMateBundle
import org.jetbrains.plugins.textmate.bundles.readVSCBundle
import org.jetbrains.plugins.textmate.language.syntax.TextMateSyntaxTableBuilder
import org.jetbrains.plugins.textmate.language.syntax.lexer.TextMateScope
import org.jetbrains.plugins.textmate.plist.JsonOrXmlOrYamlPlistReader
import org.jetbrains.plugins.textmate.plist.PlistReaderCore
import org.jetbrains.plugins.textmate.plist.XmlPlistReaderForTests

object TestUtil {
  const val BAT: @NonNls String = "bat"
  const val BLOOD: @NonNls String = "blood"
  const val GO: @NonNls String = "go"
  const val TERRAFORM: @NonNls String = "terraform"
  const val MAKE: @NonNls String = "make"
  const val JAVA: @NonNls String = "java"
  const val KOTLIN: @NonNls String = "kotlin"
  const val LOG: @NonNls String = "log"
  const val JAVASCRIPT: @NonNls String = "javascript"
  const val CSS: @NonNls String = "css"
  const val CHEF: @NonNls String = "chef"
  const val HTML: @NonNls String = "html"
  const val HTML_VSC: @NonNls String = "html_vsc"
  const val CSS_VSC: @NonNls String = "css_vsc"
  const val DOCKER: @NonNls String = "docker"
  const val MARKDOWN_SUBLIME: @NonNls String = "markdown_sublime"
  const val MARKDOWN_TEXTMATE: @NonNls String = "markdown_textmate"
  const val MARKDOWN_VSC: @NonNls String = "markdown-basics"
  const val FSHARP: @NonNls String = "fsharp"
  const val LARAVEL_BLADE: @NonNls String = "laravel-blade"
  const val INVALID_BUNDLE: @NonNls String = "invalid_bundle"
  const val LATEX: @NonNls String = "latex"
  const val PERL: @NonNls String = "perl"
  const val POWERSHELL: @NonNls String = "powershell"
  const val SHELLSCRIPT: @NonNls String = "shellscript"
  const val ELIXIR: @NonNls String = "elixir"
  const val COLD_FUSION: @NonNls String = "coldfusion"
  const val PREFERENCES_TEST_BUNDLE: @NonNls String = "preferences_test"
  const val MARKDOWN_BLOGGING: @NonNls String = "markdown_blogging"
  const val PYTHON: @NonNls String = "python"
  const val RUBY: @NonNls String = "ruby"
  const val PHP: @NonNls String = "php"
  const val PHP_VSC: @NonNls String = "php_vsc"
  const val SMARTY: @NonNls String = "smarty"
  const val TURTLE: @NonNls String = "turtle"
  const val GIT: @NonNls String = "git-base"
  const val RESTRUCTURED_TEXT: @NonNls String = "restructuredtext"

  fun readBundle(bundleName: String, xmlPlistReader: PlistReaderCore, yamlPlistReader: PlistReaderCore? = null): TextMateBundleReader {
    val resourceReader = TestUtilMultiplatform.getResourceReader(bundleName)
    val bundleType = BundleType.detectBundleType(resourceReader, bundleName)
    val plistReader = JsonOrXmlOrYamlPlistReader(xmlReader = xmlPlistReader, yamlReader = yamlPlistReader)
    return when (bundleType) {
      BundleType.TEXTMATE -> readTextMateBundle(bundleName, plistReader, resourceReader)
      BundleType.SUBLIME -> readSublimeBundle(bundleName, plistReader, resourceReader)
      BundleType.VSCODE -> readVSCBundle(plistReader, resourceReader) ?: error("Cannot read VSCBundle")
      BundleType.UNDEFINED -> error("Unknown bundle type: $bundleName")
    }
  }

  fun scopeFromString(scopeString: String): TextMateScope {
    return scopeString.split(' ').dropLastWhile { it.isEmpty() }.fold(TextMateScope.EMPTY) { acc, i -> acc.add(i) }
  }

  fun TextMateSyntaxTableBuilder.loadBundle(bundleName: String): Map<TextMateFileNameMatcher, CharSequence> {
    val matchers = mutableMapOf<TextMateFileNameMatcher, CharSequence>()
    val grammars = readBundle(bundleName, XmlPlistReaderForTests()).readGrammars().iterator()
    while (grammars.hasNext()) {
      val grammar = grammars.next()
      addSyntax(grammar.plist.value)?.let { rootScope ->
        grammar.fileNameMatchers.forEach { matcher ->
          matchers[matcher] = rootScope
        }
      }
    }
    return matchers
  }

  fun findScopeByFileName(
    matchers: Map<TextMateFileNameMatcher, CharSequence>,
    fileName: String,
  ): CharSequence {
    return matchers[TextMateFileNameMatcher.Name(fileName)] ?: run {
      fileNameExtensions(fileName).firstNotNullOf { extension ->
        matchers[TextMateFileNameMatcher.Extension(extension.toString())]
      }
    }
  }

  private fun fileNameExtensions(fileName: CharSequence): Sequence<CharSequence> {
    return generateSequence(fileNameExtension(fileName)) { s ->
      fileNameExtension(s)
    }
  }

  private fun fileNameExtension(fileName: CharSequence): CharSequence? {
    return when (val i = fileName.indexOf('.')) {
      -1 -> null
      else -> fileName.subSequence(i + 1, fileName.length).ifEmpty { null }
    }
  }
}