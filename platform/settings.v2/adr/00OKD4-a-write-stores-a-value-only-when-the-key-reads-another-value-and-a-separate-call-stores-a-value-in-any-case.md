# 00OKD4. A write stores a value only when the key reads another value, and a separate call stores a value in any case

Date: 2026-12-01T11:42:41Z

## Status

Accepted ([IJPL-263244](https://youtrack.jetbrains.com/issue/IJPL-263244)).

## Context

A write stored its value in every case, also a value that the key already read. The harm is a write of the value
that the key reads while no layer of the write target stores it:

- A default gets stored, so the config file pins it. A default that depends on the OS or on the look and feel, or a
  default that changes in a later version, no longer applies.
- A value that the team shares gets a local copy, which hides a later change of the team value.
- The config file gets noise, and the vault saves a file that holds nothing new.

A settings page on Kotlin UI DSL does not hit this, because the DSL calls a setter only for a changed input. An
action, a drag handler and a facade over the keys do. Three features guarded their writes by hand with "if the
value differs", each in its own way.

A rule "skip a write that changes nothing" needs one value to compare with. In the team-editing mode a read and a
write used different orders of the localities, so no such value existed.
[ADR 00OB5G](./00OB5G-the-team-editing-mode-turns-the-local-layers-off-for-reads-and-for-writes.md) removed that:
in each mode a write lands where a read looks first.

## Decision

**A write stores its value only when the key reads another value at the context of the write, at the moment when
the vault applies the write. A separate call, `store`, stores the value in any case.**

- The rule holds for every form of a write: the suspend write, the blocking write, the asynchronous write, and
  each `set` entry of a batch.
- The vault compares the value that the key reads with the new value through `equals`. So the type of a key must
  have value equality. A key with no stored value reads its default, so a write of the default stores nothing.
- The vault compares with a plain read of the key, so with the current values of the vault. Each `set` entry of a
  batch is checked on its own, against the values before the batch.
- An asynchronous write is checked at its turn, not at the call.
- A write removes the stored value of its target layer when, without that stored value, the key reads the new
  value. So a write of the default over a stored value restores the default, and a write of the team value over a
  local value drops the local value. The layer then holds no value of the key, and the key follows a later change
  of the default or of the wider value.
- A write that is skipped saves nothing and fires no listener. The checks of a write still run: a read-only key,
  an invalid value and a slot with no pin fail as before.
- `store` is a suspend call on the key and an entry of a batch. It is for a caller that must have the value in
  the layer, such as a caller that pins a value against a later change of the default.

## Consequences

- No feature needs an "if the value differs" guard.
- A value of a type with no value equality, such as an array, never equals the value that the key reads. Each
  write of it is stored, as before this decision.
- A plain write cannot pin the current default, also over a stored value: such a write removes the stored value.
  A caller that wants to pin it uses `store`.
- A key whose default reads other state, such as a component that follows the key, reads that state as its default.
  A write of the plain default of such a key is stored, because the default of that moment is another value.
- A stored value that does not parse reads as the default. A write of the default is skipped, so it does not
  repair the file. A write is not meant to repair a file.
- A write at a narrow context of the value that a wider context holds is skipped. So a plain write cannot create
  an override that equals the inherited value.
- A local value that equals the team value is also a pin against another state of the team file, such as a stale
  branch or a later revert of the team value. A plain write of that value removes the pin, and it creates none when
  no local value exists. After the team file goes back to its old value, the key reads the old value, and the choice
  of the user is lost. The vault cannot tell a pin from a leftover. A user of a settings page cannot pin a value,
  because the page makes a plain write.
  [IJPL-263237](https://youtrack.jetbrains.com/issue/IJPL-263237) has the same problem for the cleanup of an
  existing local value.
- An entry of a batch does not see the entries before it. A batch that writes a new value of a key and then the
  old value again, or that writes a key after a slot operation that removes its value, skips the later entry. Such
  a batch is not expected, and `store` covers it.
- A contextual listener compares the stored values. A plain write of the default with nothing stored no longer
  fires it. A `store` of that value does.
- The resulting behavior is in the [settings writes spec](../spec/settings-writes.spec.md) and the
  [change listeners spec](../spec/change-listeners.spec.md).

## Rejected alternatives

- **Keep the write as it is, and add a set-if-differs call.** Each caller must then know the rule and pick the
  right call. The harmless choice must be the default one.
- **Compare with the value of the target layer of the write.** It was the way out while a read and a write used
  different orders of the localities. A write of the value that a wider layer holds would still create an equal
  override.
- **Compare at the call of an asynchronous write.** Two quick writes then break: the second one compares with a
  value that the first one is about to replace.
