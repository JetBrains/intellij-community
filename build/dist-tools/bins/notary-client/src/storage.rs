//! The upload location in Amazon S3 that Apple returns for a submission, and the signature of the upload request.

use std::time::Duration;

use anyhow::{Result, bail};
use aws_lc_rs::digest::{self, SHA256};
use aws_lc_rs::hmac::{self, HMAC_SHA256};
use serde::Deserialize;

/// Apple states no region. Its `notarytool` and the other clients of the API use this one.
const REGION: &str = "us-west-2";

/// The largest object that one upload request can write. A larger one needs the multipart API, which this tool does
/// not support.
pub(crate) const MAX_UPLOAD_SIZE: u64 = 5 * 1024 * 1024 * 1024;

/// The bucket and the object of one upload, with temporary credentials. It has no `Debug`, so they reach no text.
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct UploadLocation {
    aws_access_key_id: String,
    aws_secret_access_key: String,
    aws_session_token: String,
    bucket: String,
    object: String,
}

/// The upload request: a `PUT` of the file with these headers.
pub(crate) struct UploadRequest {
    pub(crate) url: String,
    pub(crate) headers: Vec<(&'static str, String)>,
}

impl UploadLocation {
    /// The signed request for a file with the digest `sha256` at `now`, the time since the Unix epoch.
    /// `storage_url` replaces the URL of the bucket in a test.
    pub(crate) fn upload_request(&self, storage_url: Option<&str>, sha256: &str, now: Duration) -> Result<UploadRequest> {
        // The bucket becomes a part of the host name, so another character could name another host.
        if self.bucket.is_empty() || !self.bucket.bytes().all(|byte| byte.is_ascii_alphanumeric() || byte == b'-') {
            bail!("the notary service returned the bucket {:?}", self.bucket);
        }
        let base = storage_url.map_or_else(|| format!("https://{}.s3.{REGION}.amazonaws.com", self.bucket), str::to_owned);
        let host = base.split_once("://").map_or(base.as_str(), |(_, host)| host).to_owned();
        let path = format!("/{}", encode_path(&self.object));
        let date_time = date_time(now);
        let headers = [
            ("host", host),
            ("x-amz-content-sha256", sha256.to_owned()),
            ("x-amz-date", date_time.clone()),
            ("x-amz-security-token", self.aws_session_token.clone()),
        ];
        let authorization = self.authorization(&path, &headers, sha256, &date_time);
        let [_, sent @ ..] = headers;
        let mut sent = sent.to_vec();
        sent.push(("authorization", authorization));
        Ok(UploadRequest {
            url: format!("{base}{path}"),
            headers: sent,
        })
    }

    /// The `Authorization` header of the AWS Signature Version 4. `headers` are sorted, with names in lowercase.
    fn authorization(&self, path: &str, headers: &[(&str, String)], sha256: &str, date_time: &str) -> String {
        let canonical_headers: String = headers.iter().map(|(name, value)| format!("{name}:{value}\n")).collect();
        let signed_headers = headers.iter().map(|(name, _)| *name).collect::<Vec<_>>().join(";");
        let canonical = format!("PUT\n{path}\n\n{canonical_headers}\n{signed_headers}\n{sha256}");
        let date = &date_time[..8];
        let scope = format!("{date}/{REGION}/s3/aws4_request");
        let text = format!(
            "AWS4-HMAC-SHA256\n{date_time}\n{scope}\n{}",
            hex(digest::digest(&SHA256, canonical.as_bytes()).as_ref())
        );
        let mut key = format!("AWS4{}", self.aws_secret_access_key).into_bytes();
        for part in [date, REGION, "s3", "aws4_request"] {
            key = sign(&key, part);
        }
        format!(
            "AWS4-HMAC-SHA256 Credential={}/{scope}, SignedHeaders={signed_headers}, Signature={}",
            self.aws_access_key_id,
            hex(&sign(&key, &text))
        )
    }
}

fn sign(key: &[u8], text: &str) -> Vec<u8> {
    hmac::sign(&hmac::Key::new(HMAC_SHA256, key), text.as_bytes()).as_ref().to_vec()
}

pub(crate) fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|byte| format!("{byte:02x}")).collect()
}

/// The object key as a URL path: every byte except the unreserved characters and `/` is encoded.
fn encode_path(key: &str) -> String {
    key.bytes()
        .map(|byte| match byte {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'.' | b'_' | b'~' | b'/' => char::from(byte).to_string(),
            _ => format!("%{byte:02X}"),
        })
        .collect()
}

/// The UTC time in the form `20260131T235959Z`. It is written by hand, because no locked crate writes this form.
fn date_time(now: Duration) -> String {
    let seconds = now.as_secs();
    let (days, time) = (seconds / 86_400, seconds % 86_400);
    // The Gregorian date from the days since 0000-03-01, in eras of 400 years.
    let days = days + 719_468;
    let (era, day_of_era) = (days / 146_097, days % 146_097);
    let year_of_era = (day_of_era - day_of_era / 1460 + day_of_era / 36_524 - day_of_era / 146_096) / 365;
    let day_of_year = day_of_era - (365 * year_of_era + year_of_era / 4 - year_of_era / 100);
    let shifted_month = (5 * day_of_year + 2) / 153;
    let day = day_of_year - (153 * shifted_month + 2) / 5 + 1;
    let month = if shifted_month < 10 { shifted_month + 3 } else { shifted_month - 9 };
    let year = era * 400 + year_of_era + u64::from(month <= 2);
    format!(
        "{year:04}{month:02}{day:02}T{:02}{:02}{:02}Z",
        time / 3600,
        time / 60 % 60,
        time % 60
    )
}

#[cfg(test)]
mod tests;
