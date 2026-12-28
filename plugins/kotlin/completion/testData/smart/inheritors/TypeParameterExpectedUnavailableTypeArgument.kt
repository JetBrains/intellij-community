interface I<A>
abstract class Direct<B> : I<B>
abstract class Nested<C> : I<List<C>>

fun <R, T : I<R>> consume(item: T) {}

fun test() {
    consume(<caret>)
}

// EXIST: { itemText: "object : I<...>{...}" }
// EXIST: { itemText: "object : Direct<...>(){...}" }
// ABSENT: { itemText: "object : Direct<R>(){...}" }
