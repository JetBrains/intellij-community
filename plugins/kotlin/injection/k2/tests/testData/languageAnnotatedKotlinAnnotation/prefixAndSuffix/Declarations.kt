import org.intellij.lang.annotations.Language

annotation class XmlFragment(
    @Language(value = "XML", prefix = "<root>", suffix = "</root>") val value: String
)

annotation class Plain(val value: String)
