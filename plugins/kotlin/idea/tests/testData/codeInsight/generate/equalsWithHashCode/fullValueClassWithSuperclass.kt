// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// TEMPLATES: IntelliJ Value Class
abstract value class Shape(val name: String) {
    override fun equals(other: Any?): Boolean = other is Shape && other.name == name
    override fun hashCode(): Int = name.hashCode()
}

value class <caret>Square(name: String, val side: Int) : Shape(name)
