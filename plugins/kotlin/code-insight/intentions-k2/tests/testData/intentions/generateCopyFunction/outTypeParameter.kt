// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// KTIJ-41013: a parameter type with an 'out' type parameter needs '@UnsafeVariance'

<caret>value class Box<out T : Any>(val first: T, val second: T)
