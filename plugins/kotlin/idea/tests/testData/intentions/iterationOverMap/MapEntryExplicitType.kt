// WITH_STDLIB

fun printAll(map: Map<String, Int>) {
    for (<caret>entry: Map.Entry<String, Int> in map) {
        println(entry.key + entry.value)
    }
}
