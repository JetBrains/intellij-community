# Terminal docs: the process

This page says where the knowledge about the Terminal goes, and how a bug fix and a big change keep it current.
The goal: after each task, the repository tells the next developer and the next agent how the system works now.

## Where each kind of text goes

| Kind of text | Home |
| --- | --- |
| How an area works now, its invariants, its decisions and the rejected alternatives, its limitations and its traps | The design doc of the area, `docs/design/<area>.md` |
| What one class or function does, its contract, its trap | KDoc on the declaration |
| A rule for every task, and the map from the code to the design docs | [`AGENTS.md`](../AGENTS.md) |
| Why one change was made, the root cause of a bug | The commit message |
| The problem, the discussion, the internal context | The YouTrack ticket |
| The research, the plan and the review of a task in progress | The working docs, `docs/changes/<ticket ID>-<slug>/`, next to the design docs of the area. Git ignores this folder. |

A sentence is moved to its home, never dropped. When a task ends, each durable fact of its working docs moves to a
design doc, a KDoc or a commit message. Then you delete the working docs.

`community/` is mirrored to a public repository. A design doc holds no internal content. Link the YouTrack ticket by its URL.
An area with code in `community/` keeps its design doc here, also when Ultimate code uses it. A fact that only the
Ultimate code needs goes to the Ultimate design doc. `plugins/terminal/AGENTS.md` gives the rules of the Ultimate part.

## The design doc

A design doc describes the current code only. A proposal stays in the plan of its task until the code implements it.

```markdown
# <Area>

<One paragraph: what the area is, in words that a newcomer can follow.>

Covers: `<glob>`, `<glob>`

## How it works
The components, the data flow, the threads, the locks and the lifetimes. Name a class and let the reader open its
KDoc. Do not restate the KDoc.

## Invariants
- A rule that must hold. Breaking it is a bug. Name the test that checks it.

## Performance and memory
- A hot path or a budget, with the measured value, the date and the commit.

## Decisions
### XX-D1. <The decision as one sentence>
2026-11-19, https://youtrack.jetbrains.com/issue/IJPL-247248.
Why: One to three sentences.
Rejected: <An alternative>. <The reason in one sentence>.
Revisit when: <The fact that can reopen the decision>.

## Known limitations
- A limitation, with its ticket URL.

## Traps
- A non-obvious behavior of a dependency, the platform or the OS that the code relies on.
```

Leave out a section that has no content. Keep a design doc under about 25 KB, so that an agent can read it in full.
Split an area that grows larger.

The rules for a decision:

- Keep it short. Leave out a decision that is clear from the code and that nobody challenges.
- The prefix is per area. Never reuse an ID. The topic keeps its ID when the decision changes.
- **Change a decision in place.** Rewrite the heading and the reason. The old choice moves to a `Rejected:` line, with
  the date and the reason. So the doc never holds two current answers, and the old choice stays recorded as rejected.
- A rejected idea with no decision gets its own decision: "We do not do X."
- A review finding that you reject is a decision when the next reviewer will raise it again.
- `Revisit when:` names the fact that can reopen the decision. Without that fact, an agent does not propose a change.
- When an agent would likely "fix" some code into a rejected form, the KDoc of that code names the decision:
  `See persistent-sessions.md, PS-D3.`

## A bug fix

A bug fix has no working docs.

1. Read the ticket with the `youtrack` skill. An automated comment on the ticket can name a cause and a test. Treat it
   as a lead, and read the code that it names.
2. Read `AGENTS.md` and the design doc of the area: the invariants, the traps and the decisions. Read them before the
   diagnosis.
3. Write a test that fails without the fix, where the area allows it. Run it once without the fix.
4. Fix the cause. When the fix breaks an invariant or a decision, stop and ask. The task then changes a decision, or it
   becomes a big change.
5. Run the affected tests by the root `AGENTS.md`.
6. Do the knowledge check:

   | Question | Home |
   | --- | --- |
   | Did I learn a non-obvious fact about one declaration? | Its KDoc |
   | Did the fix change how the area works, or add an invariant or a trap? | The design doc |
   | Did I reject an obvious fix for a reason that the next developer can miss? | A decision: "We do not do X." |
   | Is the rest the story of this bug? | The commit message |

7. Commit the code, the test and the doc lines together, by the `commits` skill. The body gives the cause.
8. Report the cause, the fix, the test results, and the cases that you left out with the reason. End with "Docs:".

## A big change

A big change is a feature, a rework, a refactor or a performance task. It spans more than one session, needs research,
or chooses between approaches.

1. **Research.** Create `docs/changes/<ticket ID>-<slug>/`. Read the design docs of the touched areas first. Write the
   facts and the options to `research.md`. Name each decision that an option touches. Do not offer a rejected
   alternative without new evidence.
2. **Plan.** Run the owner check of the `duplicate-and-dead-code` skill before the plan. You choose the approach. Write
   `plan.md`: the decisions of the change, the steps, the tests, and the doc delta. The doc delta lists the design doc
   sections that the change rewrites. For a plan of many sessions, the `session-plan` skill can drive the work.
3. **Implement.** Make one commit for one thing. Each commit holds the code, its tests and the part of the doc delta that
   it makes true.
4. **Review.** An agent that did not write the code reviews it, in a new session. It reads the diff, the plan and the
   design docs. One review point is the drift between the docs and the code. The reviewer writes `review.md`.
5. **Address.** Each finding gets a verdict: fixed, rejected with the reason, or deferred to a ticket. Put the verdicts
   into the description of the merge request. A rejection that the next reviewer will raise again goes into the design
   doc as a decision.
6. **Close.** Check that each decision of the plan is in a design doc, with its rejected alternatives and its key
   evidence. Check the invariants, the traps and the limitations. To keep the full research, attach it to the ticket.
   Then delete `docs/changes/<ticket ID>-<slug>/`.

After the change, these remain: the code and the tests, the KDoc, the commit messages, the design docs, and the
ticket.

## The final report

Each task ends with the line "Docs:". It names the design doc sections that changed, or it says why none needed a
change. An implementation-only refactor needs no doc change, but the report says so.
