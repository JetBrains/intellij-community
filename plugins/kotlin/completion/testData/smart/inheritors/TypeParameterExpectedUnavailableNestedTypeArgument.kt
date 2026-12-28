interface I<A>
abstract class Direct<B> : I<B>

fun <R, T : I<List<R>>> consume(item: T) {}

fun test() {
    consume(<caret>)
}

// EXIST: { itemText: "object : I<...>{...}" }
// EXIST: { itemText: "object : Direct<...>(){...}" }
