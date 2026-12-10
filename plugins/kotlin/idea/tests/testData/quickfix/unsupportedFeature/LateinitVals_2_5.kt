// "Configure arguments for the feature: lateinit vals" "true"
// LANGUAGE_VERSION: 2.5
// APPLY_QUICKFIX: false
// K2_ERROR: UNSUPPORTED_FEATURE
// K2_AFTER_ERROR: UNSUPPORTED_FEATURE

open class Parent {
    open <caret>lateinit val name: String
}
// IGNORE_K2
// TODO: KT-92400 has to fix it
