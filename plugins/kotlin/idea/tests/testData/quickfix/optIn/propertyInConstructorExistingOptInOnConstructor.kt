// "Opt in for 'PropertyTypeMarker' on constructor" "true"
// PRIORITY: HIGH
// K2_ERROR: OPT_IN_USAGE_ERROR

@RequiresOptIn
annotation class OtherMarker

@OtherMarker
class OtherMarked

@RequiresOptIn
annotation class PropertyTypeMarker

@PropertyTypeMarker
class PropertyTypeMarked

class PropertyTypeContainer @OptIn(OtherMarker::class) constructor(val other: OtherMarked, val subject: Property<caret>TypeMarked)

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.quickfix.OptInFixes$ModifyOptInAnnotationFix
