# 00PYHB. A set-if-unset write stores a value only into a key with no stored value, and only a value that differs

Date: 2026-12-02T05:45:12Z

## Status

Accepted ([IJPL-261938](https://youtrack.jetbrains.com/issue/IJPL-261938)).

## Context

A migration imports the old state of a feature into the keys. A migration can run again: a user removes its entry
from the migration ledger, or a branch switch brings an older ledger. The source of the migration does not change
after the first import. A plain write would then put the old value over a value that the user set later.

Each migration guarded against it by hand: it read the stored values of the key before the batch, and added a write
only when there were none. The check and the write were two steps, so a write between them was lost.

A plain write already stores a value only when the key reads another value
([ADR 00OKD4](./00OKD4-a-write-stores-a-value-only-when-the-key-reads-another-value-and-a-separate-call-stores-a-value-in-any-case.md)).

## Decision

**The `setIfUnset` entry of a batch stores its value only when no layer that the key reads at the context stores a
value of the key, and only when the value differs from the value that the key reads.**

- The vault makes both checks when it applies the batch, under the lock of the write. So the check and the write
  are one step.
- "Stores a value" means the stored form. A stored value that does not parse still counts, so the entry does not
  write over it.
- The second check is the rule of a plain write. With no stored value the key reads its default, so the entry
  stores no default.
- The entry is checked against the values before the batch, as a `set` entry is.
- There is only the entry of a batch. A migration writes its keys in one batch, and no other caller exists.

## Consequences

- A migration needs no check of its own. It adds a `setIfUnset` entry for each value.
- A repeated run of a migration keeps a value that the user set after the first run.
- A value of the old state that equals the default of its key is not stored. The key then follows a later change
  of the default. The old state did not tell a chosen default from an untouched one either.
- The resulting behavior is in the [settings writes spec](../spec/settings-writes.spec.md) and the
  [settings migrations spec](../spec/settings-migrations.spec.md).

## Rejected alternatives

- **Store in any case into an unset key.** The import would then pin each default of the old state, and the key
  would no longer follow a change of its default. It also breaks the one rule of a write: a value that the key
  already reads is not stored.
- **Keep the check in each migration.** Each migration repeats it, and the check is not atomic with the write.
