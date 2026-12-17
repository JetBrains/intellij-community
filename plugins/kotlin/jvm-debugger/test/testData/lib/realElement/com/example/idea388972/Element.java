package com.example.idea388972;

import com.example.idea388972.real.Reference;

/**
 * IDEA-388972: RUNTIME variant of Element. Attached via // ATTACH_LIBRARY_RUNTIME_ONLY to the debuggee classpath only.
 * Same FQN as the shaded variant, but getReference() returns the unshaded com.example.idea388972.real.Reference.
 * At debug time the live el is THIS class, whose method is getReference()Lcom/example/idea388972/real/Reference; .
 * A fragment compiled against the shaded variant asks for ()L.../shaded/Reference; which is absent here -> NoSuchMethodError.
 */
public class Element {
    public Reference ref = new Reference();

    public Reference getReference() {
        return new Reference();
    }
}
