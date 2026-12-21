// CHECK_KOTLIN_SYNTAX
import org.intellij.lang.annotations.Language

@Language("kotlin")
val code = """class Item
private val _items = mutableListOf<Item>()
val items: List<Item> get() = _items"""
