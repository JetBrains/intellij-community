//! The App Store Connect API key, and the token that it signs for each request.

use std::fs;
use std::path::Path;
use std::time::Duration;

use anyhow::{Context as _, Result, anyhow, bail};
use aws_lc_rs::rand::SystemRandom;
use aws_lc_rs::signature::{ECDSA_P256_SHA256_FIXED_SIGNING, EcdsaKeyPair};
use base64::Engine as _;
use base64::prelude::{BASE64_STANDARD, BASE64_URL_SAFE_NO_PAD};
use serde_json::json;

const ISSUER_ID: &str = "APPLE_ISSUER_ID";
const KEY_ID: &str = "APPLE_KEY_ID";
const PRIVATE_KEY: &str = "APPLE_PRIVATE_KEY";

/// The life of a token. Apple refuses more than 20 minutes.
const TOKEN_LIFE: Duration = Duration::from_mins(10);

/// The key of the Notary API. It has no `Debug`, so the key reaches no text.
pub(crate) struct ApiKey {
    issuer_id: String,
    key_id: String,
    key_pair: EcdsaKeyPair,
}

impl ApiKey {
    /// Reads the credentials file: one `key=value` per line, with the names of the environment variables of the build
    /// scripts. The private key is the text of the `.p8` file without the line breaks, with or without the PEM markers.
    /// An error names the file and the key, never a value.
    pub(crate) fn read(path: &Path) -> Result<Self> {
        let text = fs::read_to_string(path).with_context(|| {
            format!(
                "cannot read the notarization credentials {}, which must state {ISSUER_ID}, {KEY_ID} and {PRIVATE_KEY}",
                path.display()
            )
        })?;
        let (mut issuer_id, mut key_id, mut private_key) = (None, None, None);
        for line in text.lines().filter(|line| !line.trim().is_empty()) {
            let Some((key, value)) = line.split_once('=') else {
                bail!("the notarization credentials {} hold a line that is not key=value", path.display());
            };
            let slot = match key.trim() {
                ISSUER_ID => &mut issuer_id,
                KEY_ID => &mut key_id,
                PRIVATE_KEY => &mut private_key,
                other => bail!("the notarization credentials {} state the unknown key {other}", path.display()),
            };
            *slot = Some(value.trim().to_owned()).filter(|value| !value.is_empty());
        }
        let missing = |key: &str| anyhow!("the notarization credentials {} do not state {key}", path.display());
        Ok(Self {
            issuer_id: issuer_id.ok_or_else(|| missing(ISSUER_ID))?,
            key_id: key_id.ok_or_else(|| missing(KEY_ID))?,
            key_pair: parse_private_key(&private_key.ok_or_else(|| missing(PRIVATE_KEY))?)
                .with_context(|| format!("the notarization credentials {}", path.display()))?,
        })
    }

    /// A JSON web token that starts at `now`, the time since the Unix epoch.
    pub(crate) fn token(&self, now: Duration) -> Result<String> {
        let header = json!({"alg": "ES256", "kid": self.key_id, "typ": "JWT"}).to_string();
        let payload = json!({
            "iss": self.issuer_id,
            "iat": now.as_secs(),
            "exp": (now + TOKEN_LIFE).as_secs(),
            "aud": "appstoreconnect-v1",
        })
        .to_string();
        let content = format!(
            "{}.{}",
            BASE64_URL_SAFE_NO_PAD.encode(header),
            BASE64_URL_SAFE_NO_PAD.encode(payload)
        );
        let Ok(signature) = self.key_pair.sign(&SystemRandom::new(), content.as_bytes()) else {
            bail!("cannot sign the access token");
        };
        Ok(format!("{content}.{}", BASE64_URL_SAFE_NO_PAD.encode(signature)))
    }
}

fn parse_private_key(text: &str) -> Result<EcdsaKeyPair> {
    let body: String = text
        .replace("-----BEGIN PRIVATE KEY-----", "")
        .replace("-----END PRIVATE KEY-----", "")
        .split_whitespace()
        .collect();
    // The error of a decoder can quote the key.
    let key_pair = BASE64_STANDARD
        .decode(body)
        .ok()
        .and_then(|der| EcdsaKeyPair::from_pkcs8(&ECDSA_P256_SHA256_FIXED_SIGNING, &der).ok());
    key_pair.with_context(|| format!("{PRIVATE_KEY} is not a PKCS#8 key of the curve P-256"))
}

#[cfg(test)]
mod tests;
