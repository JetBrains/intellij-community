# The frontend asks a handler of a plugin before it sends a click on a file hyperlink to the backend

## Context

A click on a hyperlink that a filter found goes from the frontend to the backend. The backend keeps the
`HyperlinkInfo` of the hyperlink, and it opens the target in the project of the terminal.
A plugin can show a terminal in the window of another project than the project of the file. Then the file must open
in another window.
The [hyperlinks spec](../../../specs/hyperlinks/spec.md) states the behavior.

## Decisions

### D1. The hook is an extension point of the frontend.

The window of the click is a fact of the frontend, and a handler reads it from the editor of the click. In Remote
Development, the backend does not know that window. A click that a handler opens never reaches the backend, so the
backend opens no second target. See
[the handler](../../../specs/hyperlinks/spec.md#requirement-the-click-on-a-file-hyperlink-a-handler-of-a-plugin-opens-the-file-in-place-of-the-terminal).

### D2. The terminal asks a handler only about a hyperlink that names a file.

A handler exists to open a file in another window. A hyperlink of another kind runs the action of its
`HyperlinkInfo`, and no other window can run that action. The frontend already knows which hyperlinks name a file. See
[the other hyperlinks](../../../specs/hyperlinks/spec.md#requirement-the-click-on-a-file-hyperlink-a-hyperlink-that-names-no-file-asks-no-handler).

### D3. A handler returns whether it opened the file.

A handler can need a request to its own backend before it knows the window of the file. So it cannot tell in advance
that it opens the file. The return value lets the terminal open each file that no plugin opens. See
[the fallback](../../../specs/hyperlinks/spec.md#requirement-the-click-on-a-file-hyperlink-the-terminal-opens-the-file-when-no-handler-opens-it).

### D4. A handler gets the ids of the hyperlink, not its file.

In Remote Development, only the backend holds the `HyperlinkInfo`. The frontend holds the id and the file flag of a
hyperlink. A handler sends the project of the editor, the id of the hyperlinks session and the id of the hyperlink to
its backend part. `TerminalFileHyperlinkDescriptors` reads the file there.

## Alternatives rejected

- **D1:**
  - A hook in `BackendTerminalHyperlinkFacade`. The backend does not know the window of the click in Remote
    Development.
  - A handler in the user data of the terminal editor. The terminal creates the editors of a tab itself. So a plugin
    has no point to set the key on each of them.
- **D3:**
  - A handler that names the project in which the terminal opens the file. The plugin then cannot open a closed
    project or raise its window with its own operation.

## Consequences

- A plugin that registers no handler sees no change.
- The terminal waits until a handler returns, so a slow handler delays the click.
- The backend does not count a click that a handler opens in its statistic of followed hyperlinks.
