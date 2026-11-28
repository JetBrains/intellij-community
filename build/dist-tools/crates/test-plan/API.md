# test-plan

The test plan of a test target: the test units of its jars, the weight of each unit, and the shard of each unit. The
binary `bins/test-plan` reads the jars and writes the plan text. The rustdoc of `lib.rs` states the plan text.

A test unit is a class that a shard runs with all its tests. A class has the shape of a unit when it is none of these:

- a local or an anonymous class: the class has the attribute `EnclosingMethod`;
- an interface, an annotation or an abstract class, by the access flags of the class file;
- a non-static inner class: the entry of the class in its own attribute `InnerClasses` names an outer class and has no
  `ACC_STATIC`, as `ReflectionUtils.isInnerClass` of JUnit decides.

A static nested class has the shape of its own, also in an abstract class or in an interface, and also when it is
private. A class with the shape is a unit when one of these holds:

- the class or a supertype in the jars has a method with a runtime-visible annotation or a `test` prefix, a static
  method `suite`, or a non-static inner class: a test method in sight;
- a supertype is outside the jars, outside the JDK and outside `kotlin.` and `kotlinx.`, so its methods are unknown;
- the class has a runtime-visible annotation whose type is outside the JDK and outside `kotlin.`, such as `@Suite`.

The JDK is the packages `java.`, `javax.`, `jdk.`, `sun.`, `com.sun.`, `com.apple.` and `apple.`. No class of them
declares a JUnit test. A class that extends a class of the JDK of one OS only, such as `com.apple.eawt` or `apple.laf`
of macOS, cannot load with the JDK of another OS. Thus it must be no unit, because the runner fails the run for a unit
that cannot load.

The weight of a unit decides only its shard. A row of the class weights file gives the share of a top-level class in
percent. `bt shards --write` writes the rows: it rounds each share down to two decimals, and its entry threshold applies
to the share before rounding, so a row can hold less than the threshold, such as 0.31 for 2.5 / 8. A row of a class that is no unit goes to its static nested units in even parts. The units with a test method
in sight and without a row share the rest of 100 % in even parts, with a floor. Every other unit weighs the least.

## Known differences from JUnit

- The Vintage engine does not exclude a local or an anonymous class. kotlinc writes `ACC_PUBLIC | ACC_STATIC` into the
  own `InnerClasses` entry of an anonymous class, so a Kotlin `object :` expression with JUnit 4 `@Test` methods can run
  under Vintage. The plan has no such class as a unit.
- The plan does not read `JB_TEST_JUNIT5_FILTERS` of a target. A unit that a package filter of the target excludes still
  counts for the shard count, so a sharded target with such a filter can get a shard without tests. The runner writes
  the report of a shard without tests for it and exits 0.

## Supported subset

- A class file of any version, with the constant pool tags 1, 3 to 12 and 15 to 20 of the JVM specification.
- A name in modified UTF-8.
- A class weights file with a `#` comment line first, then rows `<percent>\t<class>`. A `#` line is a comment anywhere.
  Each row is at most 100.00, and all rows sum to at most 100.00.
- The binary reads the class entries of a jar: each `.class` entry, without `module-info.class` and without an entry
  under `META-INF/versions/`. A class name occurs in one jar only. `units` of the library keeps the first class of a
  name, for a caller that read no jar.
- One shard with no unit: the plan has no unit line, and the runner exits 42 for it.

## Refusals

| Input | Refused by | Text |
|---|---|---|
| Bytes that do not start with `0xCAFEBABE` | `ClassFile::read` | `not a class file: the magic number is not 0xCAFEBABE` |
| A class file that ends early | `ClassFile::read` | `the class file ends at byte <n>, but <m> more bytes are expected` |
| An unknown constant pool tag | `ClassFile::read` | `the constant pool entry <i> has the unknown tag <tag>` |
| An index to a missing or another kind of constant | `ClassFile::read` | `the constant pool has no entry <i>`, `the constant pool entry <i> is not a Utf8 entry`, or `... is not a Class entry` |
| A class name that is not modified UTF-8, or that has a 0x00 byte | `ClassFile::read` | `the name has ...`, with the byte or the unpaired surrogate |
| A class name with a tab, a line feed or a carriage return | `ClassFile::read` | `the class name "<name>" has a tab or a line end, which the plan text cannot hold` |
| A constant pool that ends inside a long or a double | `ClassFile::read` | `the constant pool ends inside a long or a double, entry <i>` |
| An annotation type that is no class type | `ClassFile::read` | `the annotation type `<descriptor>` is not a class type` |
| An unknown element value tag of an annotation | `ClassFile::read` | `an annotation has an element value with the unknown tag <tag>` |
| A weights line without one tab, or with an empty class | `ClassWeights::parse` | `<file>:<line>: expected `<percent>\t<class>`, but got `<line>`` |
| A percent with more than two decimals or another character | `ClassWeights::parse` | `<file>:<line>: expected a percent with at most two decimals, but got `<percent>`` |
| A second row of a class | `ClassWeights::parse` | `<file>:<line>: the class <class> has a second row` |
| A row above 100.00 | `ClassWeights::parse` | `<file>:<line>: the share <percent> of <class> is above 100.00` |
| Rows that sum to more than 100.00 | `ClassWeights::parse` | `<file>:<line>: the shares sum to <sum> with this row, above 100.00` |
| The shard count 0 | `Plan::new` | `the shard count is 0, but a plan has at least one shard` |
| More than one shard, and more shards than units | `Plan::new` | `the shard count <n> is greater than the <m> test units of the jars <jars>: ...`, which names `shard_count` |
| A class in two jars | the binary | `the jars <jar> and <jar> both hold the class <class>, so the plan cannot tell which copy runs` |
| A jar that occurs twice | `Plan::new` | `the jar <runfiles path> occurs twice` |

## Public items

| Item | Description |
|---|---|
| `ClassFile::read(&[u8]) -> Result<ClassFile>` | The facts of one class file that the plan reads. |
| `ClassFile::has_unit_shape`, `ClassFile::is_non_static_inner` | The rules above. |
| `is_class_entry(&str) -> bool` | Whether a jar entry is a class file that the plan reads. |
| `ClassWeights::parse(&str, &str) -> Result<ClassWeights>` | The rows of a class weights file. |
| `units(Vec<ClassFile>, &ClassWeights) -> Vec<Unit>` | The units and their weights, sorted by name. |
| `assign(&[Unit], u32) -> Vec<u32>` | The shard of each unit: the heaviest first, each to the shard with the least load. |
| `Plan::new(u32, Vec<String>, Vec<ClassFile>, &ClassWeights) -> Result<Plan>` | The plan of a target, with `text` and `weights_text`. |
