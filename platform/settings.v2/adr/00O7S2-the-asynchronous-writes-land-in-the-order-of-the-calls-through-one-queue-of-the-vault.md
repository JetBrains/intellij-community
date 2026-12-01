# 00O7S2. The asynchronous writes land in the order of the calls, through one queue of the vault

Date: 2026-12-01T07:10:51Z

## Status

Accepted ([IJPL-261938](https://youtrack.jetbrains.com/issue/IJPL-261938)).

## Context

An asynchronous write, `SettingsKey.setAsync` or `SettingsMutationBuilder.applyAsync`, is for a caller that can
neither suspend nor block, such as an action on the EDT. It returns at once, and the vault applies the write later,
in its own coroutine scope.
With one coroutine per write, two quick writes of one key can land in the wrong order, and the older value wins.
A user who toggles a setting twice then sees the first choice.

The platform saves the settings before the application closes. A write that is still pending at that time must not
be lost.

## Decision

**The vault keeps one queue of the asynchronous writes, and one coroutine applies them one by one, in the order of
the calls.**

- A batch is one entry of the queue. It stays atomic.
- A failed write is logged, and the next write of the queue applies.
- `flush(scope)` first waits for the asynchronous writes that were queued before it. Then it saves. So the save at
  the application close holds them.
- A suspend write does not go through the queue. It has no order against the asynchronous writes.

## Consequences

- Two asynchronous writes of one key always end with the value of the last call.
- A write that waits delays every write behind it, also a write of another feature at another context. A write
  waits until its context is ready
  ([ADR 0063](./0063-a-write-waits-for-its-scope-to-be-ready-and-a-read-never-waits.md)), for example while a
  project opens.
- A flush waits behind the same queue. A write whose context never becomes ready would hold the flush.
- The vault holds the key and the value of each queued write until the write lands, also for the time that the
  write waits behind another one.
- The resulting behavior is in the [settings writes spec](../spec/settings-writes.spec.md).

## Rejected alternatives

- **One coroutine per write, with no queue.** It is the simplest, and no write waits for another one. The order of
  two quick writes of one key is then not defined.
- **One queue per context.** The writes at one context keep their order, and a project that opens does not delay a
  write at the application context. It needs more code in the vault: a map of queues and their cleanup. It can
  replace the single queue later with no change of the API, when the delay shows up in practice.
