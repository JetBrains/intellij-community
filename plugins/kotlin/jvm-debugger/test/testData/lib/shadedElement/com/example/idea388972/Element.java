package com.example.idea388972;

import com.example.idea388972.shaded.Reference;

/**
 * IDEA-388972: COMPILE-TIME ("shaded") variant of Element. Attached via // ATTACH_LIBRARY_COMPILE_ONLY to the
 * fragment-compile (module) classpath only. Same FQN as the runtime variant, but getReference() returns
 * com.example.idea388972.shaded.Reference, so the debugger compiles the fragment with a relocated return-type
 * descriptor ()Lcom/example/idea388972/shaded/Reference; that does not exist on the unshaded runtime object.
 */
public class Element {
    public Reference ref = new Reference();

    public Reference getReference() {
        return new Reference();
    }
}
