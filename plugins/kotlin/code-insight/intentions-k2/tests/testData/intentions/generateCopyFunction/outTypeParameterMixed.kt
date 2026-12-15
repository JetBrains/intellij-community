// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// KTIJ-41013: only a parameter type that uses an 'out' type parameter gets '@UnsafeVariance'

<caret>value class Holder<out A, B>(val first: A, val second: B, val items: List<A>)
