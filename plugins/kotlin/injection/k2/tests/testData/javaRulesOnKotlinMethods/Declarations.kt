package library

class Parser {
    fun parse(xml: String) {}
    fun parse(xml: String, plain: String) {}
    fun withContext(plain: String, xml: String) {}
    fun parseAll(vararg xml: String) {}
    infix fun matches(xml: String) {}
}

class OtherParser {
    fun parse(xml: String) {}
}

fun String.parseExtension(xml: String) {}
