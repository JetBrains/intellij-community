// IS_APPLICABLE: false
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// K2_ERROR: INCOMPATIBLE_MODIFIERS
// K2_ERROR: INCOMPATIBLE_MODIFIERS
// An inline value class gets no 'copy' function, the same as a @JvmInline value class

inline <caret>value class Id(val raw: Long)
