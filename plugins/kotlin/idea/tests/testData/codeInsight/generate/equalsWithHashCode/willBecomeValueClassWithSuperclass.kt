// LANGUAGE_VERSION: 2.5
// TEMPLATES: IntelliJ Value Class
@file:OptIn(ExperimentalValueClassesApi::class)

@WillBecomeValue
abstract class Shape(val name: String) {
    override fun equals(other: Any?): Boolean = other is Shape && other.name == name
    override fun hashCode(): Int = name.hashCode()
    override fun toString(): String = name
}

// The superclass declares equals and hashCode, so the generated functions call them
@WillBecomeValue
class <caret>Circle(name: String, val radius: Int) : Shape(name)
