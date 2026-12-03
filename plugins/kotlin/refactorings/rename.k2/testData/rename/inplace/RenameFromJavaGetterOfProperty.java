// RENAME: member

class RenameFromJavaGetterOfProperty {
    String f() {
        return new KotlinPropertyHolder().get<caret>SomeField();
    }
}
