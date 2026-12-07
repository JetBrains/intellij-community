# Decision Records

One decision per file. Write the record after the decision is taken. When a new decision replaces an older one, set the old `Status` to `obsolete (superseded by decision YYYY-MM-DD-slug)` and write a new record. Do not edit the body of an accepted record.

A record covers a decision that spans Eel, or one that two or more viable options made hard. One method's shape needs no record: its KDoc and the commit message carry it. The rule lives in step 7 of [How to Add an Eel API](../internal/adding-api.md).

The file name is `YYYY-MM-DD-slug.md`: the date of the decision and a slug of one to five words. The stem is the id of the record. Cite it as `decision 2026-12-07-one-error-channel`.

The head of a record:

- `# title`. The title is the decision.
- `Status: accepted (YYYY-MM-DD; supersedes …)` or `Status: obsolete (superseded by decision YYYY-MM-DD-slug)`.
- `Evidence:` the YouTrack issue, the commit, or the measurement that the decision rests on.
- `Code:` where the decision lives.
- `Why:` the one reason.

The sections are Context, Decision, Alternatives considered and Consequences, in that order. The Decision opens with one sentence of this form:

> In the context of *the situation*, facing *the force*, we chose *this*, to *gain this*, accepting *this cost*.

If the sentence does not write, the record holds two decisions. How a mechanism works belongs in a doc comment on the code, not in the record. A number appears where it is the argument.

The shape follows the IJent records in [`fleet/native/ijent/docs/decisions/`](../../../../../fleet/native/ijent/docs/decisions/README.md). When an Eel decision and an IJent decision are one decision, record it on the side that owns it, and link the record from the other side.
