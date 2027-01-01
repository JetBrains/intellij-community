//! The JetBrains Account and the JetBrains Cloud Platform (JCP) of a lane IDE, emulated on loopback.
//!
//! The emulated account is one user. The login approves at once: the authorization answers a redirect to the IDE's
//! callback with a fixed code. The id token is unsigned and names this server as its issuer, so a login survives an
//! IDE restart. The JCP routes answer the AI access discovery and the provisioning that Air reads before it offers a
//! cloud run, and the repository access check of `repo-connections` that Air makes before it launches one. [spawner]
//! serves the Agent Spawner below them. The agreement routes of the license service answer that the account has no
//! document. A request to any other path answers 501, and the emulator records it.

use std::sync::{Mutex, MutexGuard};

use avl_control::encoding::Base64;
use serde::{Deserialize, Serialize};

use self::spawner::Spawner;
use super::control;
use super::http::{self, Request, Response};
use super::{Handler, Service};
use crate::reply::AgentRefusal;

pub(crate) mod spawner;
#[cfg(test)]
mod tests;

/// The name of the service in its control route and its threads.
pub(crate) const NAME: &str = "cloud";

/// The id of the emulated user, which the bridge spells `AIR_LANE_JETBRAINS_ACCOUNT_USER_ID`.
pub(crate) const USER_ID: &str = "air-lane-user";

const CONFIGURATION_PATH: &str = "/config/JetBrainsAccount.xml";
const RESOURCE_MAPPING_PATH: &str = "/config/JetBrainsResourceMapping.json";
const AUTHORIZATION_PATH: &str = "/oauth2/auth";
const TOKEN_PATH: &str = "/oauth2/token";
const ORGS_USER_INFO_PATH: &str = "/oauth2/orgs-user-info";
const JCP_PATH: &str = "/jcp";
const CLIENT_ID: &str = "ide";
const AUTHORIZATION_CODE: &str = "air-lane-authorization-code";
const REFRESH_TOKEN: &str = "air-lane-refresh-token";

const XML: &str = "application/xml; charset=UTF-8";
const JSON: &str = "application/json; charset=UTF-8";
const TEXT: &str = "text/plain; charset=UTF-8";

const AI_ACCESS_OPTIONS_PATH: &str = "/user-management/api/ai-access-options";
const ORG_FEATURE_FLAGS_PATH: &str = "/user-management/api/org-feature-flags";
const TOOLS_PROVISIONING_PATH: &str = "/ai-management/api/provisioning/v1/tools";
const GATEWAYS_PROVISIONING_PATH: &str = "/ai-management/api/provisioning/v1/gateways";
const AGENTS_PROVISIONING_PATH: &str = "/ai-management/api/provisioning/v1/agents";
const ACP_PROVISIONING_PATH: &str = "/ai-management/api/provisioning/v1/acp";
const MCP_PROVISIONING_PATH: &str = "/ai-management/api/provisioning/v1/mcp";
const REPOSITORY_ACCESS_PATH: &str = "/repo-connections/tokens/state/meta";
/// The start of an authorization of the JetBrains VCS App. It answers the page that the browser opens.
const REPOSITORY_AUTHORIZE_PATH: &str = "/repo-connections/authorize";
/// The page of the provider, outside JCP. The emulated user authorizes the App at once.
const REPOSITORY_PROVIDER_PATH: &str = "/vcs-provider/authorize";
/// The read of an agreement document: the AI terms of Air, and the privacy policy that the IDE updates on its own.
const OBTAIN_AGREEMENT_PATH: &str = "/lservice/rpc/obtainAgreement.action";
/// The read of the revocation and block lists, which the IDE updates with its privacy policy.
const FETCH_DATA_PATH: &str = "/lservice/rpc/fetchData.action";

/// The largest `count` of the control route `spawner/fail`.
const MAX_FAILED_DIALS: usize = 100;

const NO_AI_ACCESS_OPTIONS_BODY: &str = r#"{"aiAccessOptions":[]}"#;
const CLOUD_WORKSPACE_BODY: &str = concat!(
    r#"{"aiAccessOptions":[{"type":"workspace","workspaceId":"air-lane-workspace","workspaceName":"Air Lane Workspace","#,
    r#""orgId":"air-lane-org","orgName":"Air Lane Organization","aiAccessEnabled":true}]}"#
);
const ORG_FEATURE_FLAGS_BODY: &str = concat!(
    r#"{"flags":{"agentic-core/cloud-tasks":true,"agentic-core/cloud-tasks-personal":true,"#,
    r#""ai-seats":true,"ai-seats-personal":true}}"#
);
const TOOLS_PROVISIONING_BODY: &str = r#"{"air":{"status":"allowed","allowCloudAgentsRun":true},"aiAssistant":{"status":"disallowed"}}"#;
const GATEWAYS_PROVISIONING_BODY: &str = r#"{"gateways":[]}"#;
const AGENTS_PROVISIONING_BODY: &str = r#"{"items":[]}"#;
/// The built-in ACP registry, and custom ACP agents allowed. A lane agent is a custom agent, so a session of it keeps
/// running after the sign-in to the workspace.
const ACP_PROVISIONING_BODY: &str = r#"{"registry":"","allowAcpAgentManagement":true}"#;
const GRANTED_REPOSITORY_ACCESS_BODY: &str =
    r#"{"type":"VALID","provider":"github","username":"air-lane","repositoryPermissions":{"read":true,"write":true}}"#;

/// What the emulated account belongs to, as the AI access discovery states it.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Organization {
    /// No organization workspace and no AI license, so the IDE offers no cloud run.
    None,
    /// One organization workspace with AI access that permits cloud runs.
    CloudWorkspace,
}

/// The access of the JetBrains VCS App of the emulated user to every repository.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
enum RepositoryAccess {
    /// The App can read and write, so no launch stops at the access check.
    #[default]
    Granted,
    /// The user did not authorize the App, so a cloud launch is blocked.
    AuthorizationRequired,
    /// The service fails, so the IDE does not know the access and offers a new check.
    CheckFailed,
}

/// The body and the answer of the control route `repository-access`.
#[derive(Clone, Copy, Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct RepositoryAccessState {
    access: RepositoryAccess,
}

/// What the emulator saw since the last clear, as the control route states it.
#[derive(Clone, Debug, Default, Serialize)]
pub(crate) struct Record {
    /// How many AI access discoveries the IDE made.
    pub discoveries: usize,
    /// Every request that a JCP route or an agreement route answered, as `METHOD target`, in arrival order.
    pub served: Vec<String>,
    /// Every request that the emulator could not answer, as `METHOD target`, in arrival order.
    pub unexpected: Vec<String>,
}

/// The handler of the cloud service.
pub(crate) struct Cloud {
    base_url: String,
    organization: Organization,
    record: Mutex<Record>,
    repository_access: Mutex<RepositoryAccess>,
    spawner: Spawner,
}

/// The body of the control route `spawner/fail`: the next `count` dials answer `status`, 401 by default.
#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields)]
struct FailDials {
    count: usize,
    #[serde(default)]
    status: Option<u16>,
}

/// Starts the emulator on `127.0.0.1:<port>`. The AI access discovery answers `organization`.
pub(crate) fn start(port: u16, token: &str, organization: Organization) -> Result<Service<Cloud>, AgentRefusal> {
    Service::start(NAME, port, token, |address| Cloud {
        base_url: format!("http://{address}"),
        organization,
        record: Mutex::new(Record::default()),
        repository_access: Mutex::default(),
        spawner: Spawner::default(),
    })
}

impl Handler for Cloud {
    fn control(&self, request: &Request, route: &str) -> Response {
        match (route, request.method.as_str()) {
            ("record", "GET") => control::answer(&*self.lock()),
            ("record", "DELETE") => control::answer(&self.clear_record()),
            ("spawner", "GET") => control::answer(&self.spawner.record()),
            ("spawner", "DELETE") => control::answer(&self.spawner.clear()),
            ("record" | "spawner", _) => control::method_not_allowed(request, "GET or DELETE"),
            ("repository-access", "POST") => self.set_repository_access(request),
            ("repository-access" | "spawner/fail", method) if method != "POST" => control::method_not_allowed(request, "POST"),
            ("spawner/fail", "POST") => self.fail_dials(request),
            _ => control::unknown_route(request),
        }
    }

    fn handle(&self, request: &Request) -> Response {
        let path = if request.path.len() > 1 {
            request.path.trim_end_matches('/')
        } else {
            &request.path
        };
        let answer = match path {
            CONFIGURATION_PATH => Some(Response::with_body(200, XML, self.configuration())),
            RESOURCE_MAPPING_PATH => Some(Response::with_body(200, JSON, "[]")),
            AUTHORIZATION_PATH => Some(Self::approve_login(request)),
            REPOSITORY_PROVIDER_PATH => Some(self.authorize_repository(request)),
            TOKEN_PATH => Some(Response::with_body(200, JSON, self.token_answer(request))),
            ORGS_USER_INFO_PATH => Some(Response::with_body(
                200,
                JSON,
                r#"{"jwt":"air-lane-orgs-user-info","expires_in":3600}"#,
            )),
            OBTAIN_AGREEMENT_PATH | FETCH_DATA_PATH => Some(self.no_agreement_document(request)),
            _ => path
                .strip_prefix(JCP_PATH)
                .filter(|jcp| jcp.starts_with('/'))
                .and_then(|jcp| self.jcp(request, jcp)),
        };
        answer.unwrap_or_else(|| {
            let target = request.target();
            self.lock().unexpected.push(format!("{} {target}", request.method));
            Response::with_body(501, TEXT, format!("the Air lane emulates no {target}"))
        })
    }

    fn stop(&self) {
        self.spawner.stop();
    }
}

impl Cloud {
    fn lock(&self) -> MutexGuard<'_, Record> {
        self.record.lock().unwrap_or_else(std::sync::PoisonError::into_inner)
    }

    fn lock_repository_access(&self) -> MutexGuard<'_, RepositoryAccess> {
        self.repository_access.lock().unwrap_or_else(std::sync::PoisonError::into_inner)
    }

    /// The base URL of the emulator, the runner value `jetBrainsCloudUrl`.
    pub(crate) fn base_url(&self) -> &str {
        &self.base_url
    }

    /// The Agent Spawner below the JCP base URL.
    pub(crate) const fn spawner(&self) -> &Spawner {
        &self.spawner
    }

    /// Empties the record and the record of the spawner, and grants the repository access again, as the state reset of a
    /// scenario does. The attach of the spawner stays.
    pub(crate) fn clear(&self) {
        *self.lock_repository_access() = RepositoryAccess::default();
        self.clear_record();
        self.spawner.clear();
    }

    /// Empties the record, and answers what it held. The spawner keeps its record.
    pub(crate) fn clear_record(&self) -> Record {
        std::mem::take(&mut *self.lock())
    }

    /// The properties that point the IDE at this emulator. The regional property wins over the plain one for the
    /// default region, so both name the configuration.
    pub(crate) fn launch_properties(&self) -> Vec<(&'static str, String)> {
        let configuration = format!("{}{CONFIGURATION_PATH}", self.base_url);
        vec![
            ("jb.service.configuration.url", configuration.clone()),
            ("jb.service.configuration.url.not_set", configuration),
            ("jb.mapper.configuration.url", format!("{}{RESOURCE_MAPPING_PATH}", self.base_url)),
        ]
    }

    /// The service configuration in the shape of the production `JetBrainsAccount.xml`. Every URL names this server.
    fn configuration(&self) -> String {
        let base = &self.base_url;
        [
            "<config>".to_owned(),
            format!("  <url type=\"auth\" value=\"{base}/lservice/service-auth\" enabled=\"true\"/>"),
            format!("  <url type=\"license\" value=\"{base}/lservice\" enabled=\"true\"/>"),
            format!("  <url type=\"reset_password\" value=\"{base}/forgot-password\" enabled=\"true\"/>"),
            format!("  <url type=\"oauth2\" value=\"{base}/oauth2\" enabled=\"true\"/>"),
            format!("  <url type=\"account_info\" value=\"{base}/lservice/account/info\" enabled=\"true\"/>"),
            format!("  <url type=\"signup\" value=\"{base}/signup\" enabled=\"true\"/>"),
            format!("  <url type=\"manage_account\" value=\"{base}/\" enabled=\"true\"/>"),
            format!("  <url type=\"account_payment_methods\" value=\"{base}/licenses/tokens\" enabled=\"true\"/>"),
            format!("  <url type=\"jcp\" value=\"{base}{JCP_PATH}\" enabled=\"true\"/>"),
            "  <oauth>".to_owned(),
            format!("    <clientId>{CLIENT_ID}</clientId>"),
            "    <scope>offline_access</scope>".to_owned(),
            format!("    <authEndpoint>{base}{AUTHORIZATION_PATH}</authEndpoint>"),
            format!("    <tokenEndpoint>{base}{TOKEN_PATH}</tokenEndpoint>"),
            format!("    <orgsUserInfoJwtEndpoint>{base}{ORGS_USER_INFO_PATH}</orgsUserInfoJwtEndpoint>"),
            "    <providers/>".to_owned(),
            "  </oauth>".to_owned(),
            "</config>".to_owned(),
        ]
        .join("\n")
    }

    fn approve_login(request: &Request) -> Response {
        let Some(redirect) = request.query_param("redirect_uri") else {
            return Response::with_body(500, TEXT, format!("the login request names no redirect_uri: {}", request.target()));
        };
        let state = request.query_param("state").unwrap_or_default();
        Response::empty(302).header(
            "Location",
            &format!("{redirect}?code={AUTHORIZATION_CODE}&state={}", http::form_encode(&state)),
        )
    }

    fn token_answer(&self, request: &Request) -> String {
        let form = http::form(&request.body_text());
        let field = |name: &str| form.iter().find(|(key, _)| key == name).map(|(_, value)| value.as_str());
        if field("grant_type") == Some("authorization_code") {
            format!(
                r#"{{"access_token":"air-lane-login","id_token":"{}","refresh_token":"{REFRESH_TOKEN}","expires_in":3600}}"#,
                self.id_token()
            )
        } else {
            let access = format!("air-lane-{}", field("audience").unwrap_or("token"));
            format!(r#"{{"access_token":{},"expires_in":3600}}"#, serde_json::Value::from(access))
        }
    }

    /// An unsigned id token of the emulated user. The platform reads its claims and checks no signature.
    fn id_token(&self) -> String {
        let payload = format!(
            r#"{{"user_id":"{USER_ID}","email":"air-lane@example.com","jba_login":"air-lane","full_name":"Air Lane","iss":"{}","sub":"{USER_ID}"}}"#,
            self.base_url
        );
        format!("{}.{}.signature", Base64::Url.encode(b"{}"), Base64::Url.encode(payload.as_bytes()))
    }

    /// Answers an agreement route: the emulated account has no document, so the IDE keeps the documents that it has.
    fn no_agreement_document(&self, request: &Request) -> Response {
        self.lock().served.push(format!("{} {}", request.method, request.target()));
        Response::empty(404)
    }

    /// Answers a request below the JCP base URL, or `None` when no JCP route owns `path`.
    fn jcp(&self, request: &Request, path: &str) -> Option<Response> {
        if let Some(answer) = self.spawner.handle(request, path) {
            return Some(answer);
        }
        if path == REPOSITORY_ACCESS_PATH {
            self.lock().served.push(format!("{} {}", request.method, request.target()));
            return Some(self.repository_access_answer());
        }
        if path == REPOSITORY_AUTHORIZE_PATH {
            self.lock().served.push(format!("{} {}", request.method, request.target()));
            let redirect = http::form_encode(&request.query_param("redirectUri").unwrap_or_default());
            let page = format!("{}{REPOSITORY_PROVIDER_PATH}?redirectUri={redirect}", self.base_url);
            return Some(Response::with_body(200, JSON, format!(r#"{{"authorizationUrl":"{page}"}}"#)));
        }
        let body = match path {
            AI_ACCESS_OPTIONS_PATH => Some(match self.organization {
                Organization::None => NO_AI_ACCESS_OPTIONS_BODY,
                Organization::CloudWorkspace => CLOUD_WORKSPACE_BODY,
            }),
            ORG_FEATURE_FLAGS_PATH => Some(ORG_FEATURE_FLAGS_BODY),
            TOOLS_PROVISIONING_PATH => Some(TOOLS_PROVISIONING_BODY),
            GATEWAYS_PROVISIONING_PATH => Some(GATEWAYS_PROVISIONING_BODY),
            AGENTS_PROVISIONING_PATH => Some(AGENTS_PROVISIONING_BODY),
            ACP_PROVISIONING_PATH => Some(ACP_PROVISIONING_BODY),
            // The organization provisions no MCP server. Air reads 404 as "not configured".
            MCP_PROVISIONING_PATH => None,
            _ => return None,
        };
        let mut record = self.lock();
        if path == AI_ACCESS_OPTIONS_PATH {
            record.discoveries += 1;
        }
        record.served.push(format!("{} {}", request.method, request.target()));
        Some(body.map_or_else(|| Response::empty(404), |body| Response::with_body(200, JSON, body)))
    }

    fn repository_access_answer(&self) -> Response {
        let access = *self.lock_repository_access();
        match access {
            RepositoryAccess::Granted => Response::with_body(200, JSON, GRANTED_REPOSITORY_ACCESS_BODY),
            RepositoryAccess::AuthorizationRequired => {
                let authorize_url = format!("{}{JCP_PATH}{REPOSITORY_AUTHORIZE_PATH}", self.base_url);
                let body = format!(r#"{{"type":"AUTH_REQUIRED","provider":"github","authorizeUrl":"{authorize_url}"}}"#);
                Response::with_body(200, JSON, body)
            }
            RepositoryAccess::CheckFailed => Response::empty(500),
        }
    }

    /// Grants the access, and redirects the browser to the return address of the IDE. This address already has the state.
    fn authorize_repository(&self, request: &Request) -> Response {
        let Some(redirect) = request.query_param("redirectUri") else {
            return Response::with_body(500, TEXT, format!("the authorization names no redirectUri: {}", request.target()));
        };
        *self.lock_repository_access() = RepositoryAccess::Granted;
        Response::empty(302).header("Location", &format!("{redirect}&status=success"))
    }

    /// The route `repository-access`: each later access check answers the state of the body.
    fn set_repository_access(&self, request: &Request) -> Response {
        let state: RepositoryAccessState = match control::body(request) {
            Ok(state) => state,
            Err(refusal) => return refusal,
        };
        *self.lock_repository_access() = state.access;
        control::answer(&state)
    }

    /// The route `spawner/fail`: the next dials answer a status instead of the upgrade.
    fn fail_dials(&self, request: &Request) -> Response {
        let body: FailDials = match control::body(request) {
            Ok(body) => body,
            Err(refusal) => return refusal,
        };
        let status = body.status.unwrap_or(spawner::UNAUTHORIZED);
        if !(1..=MAX_FAILED_DIALS).contains(&body.count) || !(400..600).contains(&status) {
            return control::bad_request(&format!(
                "spawner/fail takes a count of 1 to {MAX_FAILED_DIALS} and an error status of 400 to 599, not {} and {status}",
                body.count
            ));
        }
        self.spawner.fail_next_dials(body.count, status);
        control::answer(&self.spawner.record())
    }
}
