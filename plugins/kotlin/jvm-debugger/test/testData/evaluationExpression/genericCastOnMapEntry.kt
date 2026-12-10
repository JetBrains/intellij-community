package genericCastOnMapEntry

interface I

class B<T>(val v: T) : I

fun main() {
    val values: Map<String, I> = mapOf("k" to B("value"))
    val keys: Map<I, String> = mapOf(B("key") to "v")
    val nested: Map<String, Map<String, String>> = mapOf("a" to mapOf("b" to "nested"))
    //Breakpoint!
    println()
}

// KTIJ-41044: the key and the value of a Map entry get the runtime cast, as the elements of an Array and a List do.
// VARIABLE_PATH: values.0.value.v
// EVAL_EXPRESSION: (values.entries.elementAt(0).value as B<*>).v
// EVAL_RESULT: value
// VARIABLE_PATH: keys.0.key.v
// EVAL_EXPRESSION: (keys.entries.elementAt(0).key as B<*>).v
// EVAL_RESULT: key

// The runtime class `Collections.SingletonMap` is private, so the value gets the cast to the class of the child expression.
// VARIABLE_PATH: nested.0.value.0.value
// EVAL_EXPRESSION: (nested.entries.elementAt(0).value as kotlin.collections.Map<*, *>).entries.elementAt(0).value
// EVAL_RESULT: nested
