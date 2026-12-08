// "Remove 'value' modifier" "false"
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// K2_ERROR: FORBIDDEN_IDENTITY_EQUALS
// K2_AFTER_ERROR: FORBIDDEN_IDENTITY_EQUALS

sealed value class Shape

value class Circle(val radius: Int) : Shape()

fun f(c1: Circle, c2: Circle) = c1 <caret>=== c2
