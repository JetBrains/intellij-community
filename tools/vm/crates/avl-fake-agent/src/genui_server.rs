//! The GenUI app server of the `genui-host` lane: an MCP server over newline-delimited JSON-RPC on standard input and
//! output.
//!
//! Air starts it from the registry entry that a scenario writes. It answers `initialize`, `ping`, `tools/list`,
//! `tools/call` and `resources/read`, and it ignores every notification. It keeps no view state: a tool reads the state
//! from the data model of the session block of the call meta [CALL_META_KEY], which air-apps writes. A click with a base
//! gives a patch, and a call with no base gives the whole document. Each call writes one line with the prefix
//! [STDERR_PREFIX] to standard error.
//!
//! | tool | answer |
//! | --- | --- |
//! | `show` | the A2UI document: the counter, a table with a `Bump` button per row, the buttons `Slow` and `Die`, and an `OnShow` that calls `refresh` |
//! | `bump` | a patch of the counter and of the clicks of the row `id` |
//! | `refresh` | a patch that sets the status line to [FRESH_STATUS] |
//! | `page` | the data of the view [PAGE_URI], an HTML page that calls the tool `ping` |
//! | `ping` | the text [PONG_PREFIX] and the count of the calls |
//! | `slow` | a plain answer after the delay `ms`, while the server answers other calls |
//! | `die` | a plain answer, and the next `tools/call` ends the process with no answer |
//!
//! Air offers the vocabulary [VOCABULARY] to an app of the user only, and such an app must speak it to serve a view. So the
//! answer to `initialize` takes the offered version, and without an offer the server is a plain MCP server.
//!
//! `testdata/genui-server.json` holds the names that a scenario reads, and a Kotlin test compares it with the names of
//! the scenarios.

use std::io::{self, BufRead, Write};
use std::thread;
use std::time::Duration;

use serde_json::{Value, json};

use crate::json::parse_object;
use crate::lines::read_line;
use crate::process::say;

/// The key of the call meta that air-apps puts into `params._meta` of each `tools/call`: the origin, the app and the
/// session block of the view. The server runs only against the IDE build of its own tree, so it reads no other key.
const CALL_META_KEY: &str = "x-air-app";
/// The start of each line on standard error.
const STDERR_PREFIX: &str = "[genui-fixture]";
/// The line on standard error that the process writes before it ends, as `die` asked.
const DEATH_LINE: &str = "[genui-fixture] the process ends in this call, as die asked";
/// The time between [DEATH_LINE] and the end of the process, in which the IDE reads the line.
const DEATH_DELAY: Duration = Duration::from_millis(300);
const DEATH_EXIT_CODE: i32 = 3;

/// The resource of an Air A2UI view.
const A2UI_URI: &str = "ui://air/a2ui";
/// The resource of the HTML page of the tool `page`.
const PAGE_URI: &str = "ui://fixture/page";
/// The page of [PAGE_URI]: one document with an inline script that speaks the MCP Apps messages by hand. It shows the
/// greeting and the count of each tool result, and its button calls the tool `ping` and shows the answer.
const PAGE_HTML: &str = include_str!("genui_server/page.html");
const PAGE_GREETING: &str = "Hello from the fixture page";
const PONG_PREFIX: &str = "pong";

const A2UI_VERSION: &str = "1.0";
const CATALOG_ID: &str = "https://jetbrains.com/air/genui/v2";
const SURFACE_ID: &str = "fixture";
const TITLE: &str = "Fixture app";
/// The status line of the first document, before `refresh`.
const CACHED_STATUS: &str = "From the cache";
/// The status line after `refresh`.
const FRESH_STATUS: &str = "Fresh";
const BUMP_LABEL: &str = "Bump";
const SLOW_LABEL: &str = "Slow";
const DIE_LABEL: &str = "Die";
/// The delay of the `Slow` button, in milliseconds.
const SLOW_BUTTON_MS: u64 = 4_000;
/// The delay of a `slow` call that names none, in milliseconds.
const SLOW_DEFAULT_MS: u64 = 1_000;
/// The ids of the table rows, in order.
const ROW_IDS: [&str; 3] = ["r1", "r2", "r3"];

/// The vocabulary of an app with IDE views, an experimental capability of MCP.
const VOCABULARY: &str = "x-air-app";

const METHOD_NOT_FOUND: i32 = -32601;
const INVALID_PARAMS: i32 = -32602;

/// Serves the standard input to its end, and answers the exit code of the process.
pub(crate) fn run() -> i32 {
    note(format_args!("started pid={}", std::process::id()));
    let end = Server::default().serve(&mut io::stdin().lock());
    match end {
        Ok(code) => code,
        Err(error) => {
            note(format_args!("failed: {error}"));
            1
        }
    }
}

/// What the process remembers between two calls.
#[derive(Default)]
struct Server {
    die_armed: bool,
    pings: u32,
    pages: u32,
}

impl Server {
    fn serve(&mut self, input: &mut impl BufRead) -> io::Result<i32> {
        while let Some(line) = read_line(input)? {
            if line.trim().is_empty() {
                continue;
            }
            let message = match parse_object(&line) {
                Ok(message) => message,
                Err(reason) => {
                    note(format_args!("a line that is not a JSON object: {reason}"));
                    continue;
                }
            };
            // A message with no method is a response, and the server sends no request.
            let Some(method) = message["method"].as_str() else {
                continue;
            };
            if self.die_armed && method == "tools/call" {
                say(DEATH_LINE);
                thread::sleep(DEATH_DELAY);
                return Ok(DEATH_EXIT_CODE);
            }
            self.handle(method, message.get("id"), &message["params"])?;
        }
        note("the input ended");
        Ok(0)
    }

    fn handle(&mut self, method: &str, id: Option<&Value>, params: &Value) -> io::Result<()> {
        match method {
            _ if id.is_none() && method.starts_with("notifications/") => Ok(()),
            "initialize" => answer(
                id,
                &json!({
                    "protocolVersion": params["protocolVersion"],
                    "capabilities": capabilities(&params["capabilities"]["experimental"][VOCABULARY]["version"]),
                    "serverInfo": { "name": "genui-fixture", "version": "1" },
                    "instructions": "The app of the genui-host lane.",
                }),
            ),
            "ping" => answer(id, &json!({})),
            "tools/list" => answer(id, &json!({ "tools": tools() })),
            "resources/read" => read_resource(id, params["uri"].as_str()),
            "tools/call" => self.call(id, params),
            _ => refuse(id, METHOD_NOT_FOUND, &format!("Unknown method {method}")),
        }
    }

    fn call(&mut self, id: Option<&Value>, params: &Value) -> io::Result<()> {
        let Some(tool) = params["name"].as_str() else {
            return refuse(id, INVALID_PARAMS, "The call names no tool");
        };
        let arguments = &params["arguments"];
        let call = CallMeta(&params["_meta"][CALL_META_KEY]);
        match tool {
            "show" => {
                call.log(tool, "full");
                answer(
                    id,
                    &ui_result("The fixture app shows three rows.", &document(&ViewState::default())),
                )
            }
            "bump" => {
                let row = arguments["id"].as_str().unwrap_or("null");
                let Some(index) = ROW_IDS.iter().position(|id| *id == row) else {
                    call.log(tool, "error");
                    let mut result = text_result(&format!("No row {row}"));
                    result["isError"] = json!(true);
                    return answer(id, &result);
                };
                let mut state = ViewState::of(call.data_model());
                state.counter += 1;
                state.clicks[index] += 1;
                let messages = call.patch_or_document(tool, bump_patch(&state, index), &state);
                answer(id, &ui_result(&format!("Row {row} has {} clicks.", state.clicks[index]), &messages))
            }
            "refresh" => {
                let mut state = ViewState::of(call.data_model());
                FRESH_STATUS.clone_into(&mut state.status);
                let messages = call.patch_or_document(tool, refresh_patch(), &state);
                answer(id, &ui_result("The view is fresh.", &messages))
            }
            "page" => {
                call.log(tool, "page");
                self.pages += 1;
                let mut result = text_result("The page shows the greeting.");
                result["structuredContent"] = json!({ "greeting": PAGE_GREETING, "count": self.pages });
                answer(id, &result)
            }
            "ping" => {
                call.log(tool, "plain");
                self.pings += 1;
                answer(id, &text_result(&format!("{PONG_PREFIX} {}", self.pings)))
            }
            "slow" => {
                let delay = arguments["ms"].as_u64().unwrap_or(SLOW_DEFAULT_MS);
                call.log(tool, &format!("plain after {delay} ms"));
                let id = id.cloned();
                // The end of the process does not wait for this thread.
                thread::spawn(move || {
                    thread::sleep(Duration::from_millis(delay));
                    let result = text_result(&format!("The slow tool answered after {delay} ms."));
                    if let Err(error) = answer(id.as_ref(), &result) {
                        note(format_args!("cannot write the answer of slow: {error}"));
                    }
                });
                Ok(())
            }
            "die" => {
                call.log(tool, "plain");
                self.die_armed = true;
                answer(id, &text_result("The next call ends the process."))
            }
            _ => refuse(id, INVALID_PARAMS, &format!("Unknown tool {tool}")),
        }
    }
}

fn read_resource(id: Option<&Value>, uri: Option<&str>) -> io::Result<()> {
    if uri != Some(PAGE_URI) {
        return refuse(id, INVALID_PARAMS, &format!("Unknown resource {}", uri.unwrap_or("null")));
    }
    note(format_args!("resources/read uri={PAGE_URI}"));
    answer(
        id,
        &json!({ "contents": [{ "uri": PAGE_URI, "mimeType": "text/html", "text": PAGE_HTML }] }),
    )
}

/// The call meta of air-apps, which is `null` for a call that has none. Such a call has no base.
struct CallMeta<'a>(&'a Value);

impl CallMeta<'_> {
    fn session(&self) -> &Value {
        &self.0["session"]
    }

    fn data_model(&self) -> &Value {
        &self.session()["dataModel"]
    }

    fn revision(&self) -> i64 {
        self.session()["revision"].as_i64().unwrap_or_default()
    }

    /// True when the view has a revision that did not fail, and the surface or the tail stands for it.
    fn has_base(&self) -> bool {
        let session = self.session();
        let shown = !session["surface"].is_null() || session["tail"].as_array().is_some_and(|tail| !tail.is_empty());
        self.revision() > 0 && session["status"] != "FAILED" && shown
    }

    /// `patch` for a call with a base, else the document of `state`. The log line of the call names the choice.
    fn patch_or_document(&self, tool: &str, patch: Value, state: &ViewState) -> Value {
        if self.has_base() {
            self.log(tool, "patch");
            patch
        } else {
            self.log(tool, "full");
            document(state)
        }
    }

    fn log(&self, tool: &str, answer: &str) {
        let session = self.session();
        note(format_args!(
            "call tool={tool} origin={} view={} revision={} status={} base={} answer={answer}",
            self.0["origin"].as_str().unwrap_or("null"),
            session["viewId"].as_str().unwrap_or("null"),
            self.revision(),
            session["status"].as_str().unwrap_or("null"),
            self.has_base(),
        ));
    }
}

/// The view state that the data model holds.
struct ViewState {
    counter: i64,
    status: String,
    /// The clicks of each row of [ROW_IDS].
    clicks: [i64; ROW_IDS.len()],
}

impl Default for ViewState {
    fn default() -> Self {
        Self::of(&Value::Null)
    }
}

impl ViewState {
    /// The state of `data_model`. A member that it lacks has the value of the first document.
    fn of(data_model: &Value) -> Self {
        Self {
            counter: data_model["counter"].as_i64().unwrap_or_default(),
            status: data_model["status"].as_str().unwrap_or(CACHED_STATUS).to_owned(),
            clicks: std::array::from_fn(|index| data_model["rows"][index]["clicks"].as_i64().unwrap_or_default()),
        }
    }

    fn to_json(&self) -> Value {
        let rows: Vec<Value> = (1..)
            .zip(ROW_IDS.iter().zip(&self.clicks))
            .map(|(number, (id, clicks))| json!({ "id": id, "name": format!("Row {number}"), "clicks": clicks }))
            .collect();
        json!({ "counter": self.counter, "status": self.status, "rows": rows })
    }
}

/// The A2UI messages of the whole document: one `createSurface` with the components and the data model.
fn document(state: &ViewState) -> Value {
    let components = json!([
        {
            "id": "root",
            "component": "Column",
            "children": ["title", "counter", "status", "rows", "buttons", "onShow"],
        },
        { "id": "title", "component": "Text", "text": TITLE },
        { "id": "counter", "component": "Metric", "label": "Clicks", "value": { "@path": "/counter" } },
        { "id": "status", "component": "Text", "text": { "@path": "/status" } },
        {
            "id": "rows",
            "component": "Table",
            "rowKey": "id",
            "rows": { "@path": "/rows" },
            "columns": [
                { "field": "name", "label": "Row" },
                { "field": "clicks", "label": "Clicks", "type": "number" },
            ],
            "rowActions": [{
                "label": BUMP_LABEL,
                "action": app_tool(&json!({ "name": "bump", "args": {}, "fromEvent": { "id": "key" } })),
            }],
        },
        { "id": "buttons", "component": "Row", "children": ["slow", "die"] },
        {
            "id": "slow",
            "component": "Button",
            "label": SLOW_LABEL,
            "action": app_tool(&json!({ "name": "slow", "args": { "ms": SLOW_BUTTON_MS } })),
        },
        {
            "id": "die",
            "component": "Button",
            "label": DIE_LABEL,
            "action": app_tool(&json!({ "name": "die", "args": {} })),
        },
        {
            "id": "onShow",
            "component": "OnShow",
            "action": app_tool(&json!({ "name": "refresh", "args": {} })),
        },
    ]);
    json!([{
        "version": A2UI_VERSION,
        "createSurface": {
            "surfaceId": SURFACE_ID,
            "catalogId": CATALOG_ID,
            "components": components,
            "dataModel": state.to_json(),
        },
    }])
}

/// The A2UI messages that show the click on the row `index`, which `state` already counts.
fn bump_patch(state: &ViewState, index: usize) -> Value {
    json!([
        data_model_update("/counter", &json!(state.counter)),
        data_model_update(&format!("/rows/{index}/clicks"), &json!(state.clicks[index])),
    ])
}

/// The A2UI messages that set the status line to [FRESH_STATUS].
fn refresh_patch() -> Value {
    json!([data_model_update("/status", &json!(FRESH_STATUS))])
}

fn data_model_update(path: &str, value: &Value) -> Value {
    json!({
        "version": A2UI_VERSION,
        "updateDataModel": { "surfaceId": SURFACE_ID, "path": path, "value": value },
    })
}

/// The A2UI action that calls the client function `appTool` with `args`. A call of 1.0 has no `returnType`.
fn app_tool(args: &Value) -> Value {
    json!({ "functionCall": { "@call": "appTool", "args": args } })
}

/// The capabilities of the server for a client that offers `version` of [VOCABULARY], or null.
fn capabilities(version: &Value) -> Value {
    let mut capabilities = json!({ "tools": {}, "resources": {} });
    if version.is_string() {
        capabilities["experimental"] = json!({ VOCABULARY: { "version": version } });
    }
    capabilities
}

fn tools() -> Value {
    json!([
        tool("show", "Shows the fixture view.", &json!({}), Some(A2UI_URI), true),
        tool(
            "bump",
            "Adds one click to the row id.",
            &json!({ "id": { "type": "string" } }),
            Some(A2UI_URI),
            false
        ),
        tool("refresh", "Marks the view fresh.", &json!({}), Some(A2UI_URI), true),
        tool("page", "Shows the HTML page of the fixture.", &json!({}), Some(PAGE_URI), true),
        tool("ping", "Answers pong.", &json!({}), None, true),
        tool(
            "slow",
            "Answers after ms milliseconds.",
            &json!({ "ms": { "type": "integer" } }),
            None,
            true
        ),
        tool("die", "The next call ends the process.", &json!({}), None, false),
    ])
}

fn tool(name: &str, description: &str, properties: &Value, resource_uri: Option<&str>, read_only: bool) -> Value {
    let mut tool = json!({
        "name": name,
        "description": description,
        "inputSchema": { "type": "object", "properties": properties },
        "annotations": { "readOnlyHint": read_only, "destructiveHint": false },
    });
    if let Some(uri) = resource_uri {
        tool["_meta"] = json!({ "ui": { "resourceUri": uri } });
    }
    tool
}

fn text_result(text: &str) -> Value {
    json!({ "content": [{ "type": "text", "text": text }] })
}

fn ui_result(text: &str, messages: &Value) -> Value {
    let mut result = text_result(text);
    result["structuredContent"] = json!({ "title": TITLE, "messages": messages });
    result
}

fn answer(id: Option<&Value>, result: &Value) -> io::Result<()> {
    write_frame(&json!({ "jsonrpc": "2.0", "id": id, "result": result }))
}

/// Answers a JSON-RPC error. A message with no id gets the line on standard error alone.
fn refuse(id: Option<&Value>, code: i32, text: &str) -> io::Result<()> {
    note(format_args!("error {code}: {text}"));
    match id {
        Some(id) => write_frame(&json!({ "jsonrpc": "2.0", "id": id, "error": { "code": code, "message": text } })),
        None => Ok(()),
    }
}

/// Writes `frame` as one line. The lock keeps the answer of a `slow` thread apart from the other answers.
fn write_frame(frame: &Value) -> io::Result<()> {
    let mut stdout = io::stdout().lock();
    writeln!(stdout, "{frame}")?;
    stdout.flush()
}

/// Writes one line with the prefix [STDERR_PREFIX] on standard error.
fn note(line: impl std::fmt::Display) {
    say(format_args!("{STDERR_PREFIX} {line}"));
}

#[cfg(test)]
mod tests;
