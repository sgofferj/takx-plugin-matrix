use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AccountMetadata {
    pub version: u32,
    #[serde(default = "default_auth_kind")]
    pub auth_kind: String,
    pub homeserver: String,
    pub user_id: String,
    pub device_id: String,
    pub created_at_ms: u64,
}

fn default_auth_kind() -> String {
    "password".to_owned()
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionStatus {
    pub configured: bool,
    pub locked: bool,
    pub authenticated: bool,
    pub user_id: Option<String>,
    pub device_id: Option<String>,
    pub homeserver: Option<String>,
    pub connection: String,
}

impl SessionStatus {
    pub fn unconfigured() -> Self {
        Self {
            configured: false,
            locked: false,
            authenticated: false,
            user_id: None,
            device_id: None,
            homeserver: None,
            connection: "offline".to_owned(),
        }
    }

    pub fn locked(metadata: &AccountMetadata) -> Self {
        Self {
            configured: true,
            locked: true,
            authenticated: false,
            user_id: Some(metadata.user_id.clone()),
            device_id: Some(metadata.device_id.clone()),
            homeserver: Some(metadata.homeserver.clone()),
            connection: "offline".to_owned(),
        }
    }
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RoomSummary {
    pub room_id: String,
    pub name: String,
    pub avatar_url: Option<String>,
    pub is_direct: bool,
    pub is_encrypted: bool,
    pub membership: String,
    pub unread_messages: u64,
    pub unread_notifications: u64,
    pub latest_timestamp_ms: Option<u64>,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TimelineEntry {
    pub item_id: String,
    pub event_id: Option<String>,
    pub sender_id: String,
    pub sender_name: String,
    pub timestamp_ms: u64,
    pub kind: String,
    pub body: String,
    pub formatted_body: Option<String>,
    pub own: bool,
    pub send_state: String,
    pub file_name: Option<String>,
    pub mime_type: Option<String>,
    pub media_size: Option<u64>,
    pub media_available: bool,
    pub cot_available: bool,
    pub location_lat: Option<f64>,
    pub location_lon: Option<f64>,
    pub location_accuracy: Option<f64>,
    pub location_ts: Option<u64>,
    pub reactions: Vec<ReactionSummary>,
    pub read_receipts: Vec<ReceiptSummary>,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ReactionSummary {
    pub key: String,
    pub count: u32,
    pub own: bool,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ReceiptSummary {
    pub user_id: String,
    pub name: String,
    pub timestamp_ms: u64,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TypingUserSummary {
    pub user_id: String,
    pub name: String,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LiveLocationShare {
    pub user_id: String,
    pub name: String,
    pub start_ms: u64,
    pub timeout_ms: u64,
    pub geo_uri: Option<String>,
    pub fix_ms: u64,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct WorkspaceSnapshot {
    pub status: SessionStatus,
    pub rooms: Vec<RoomSummary>,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TimelineSnapshot {
    pub room_id: String,
    pub entries: Vec<TimelineEntry>,
    pub reached_start: bool,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SecurityStatus {
    pub verification_state: String,
    pub recovery_state: String,
    pub cross_signing_ready: bool,
    pub master_key: bool,
    pub self_signing_key: bool,
    pub user_signing_key: bool,
    pub user_id: Option<String>,
    pub device_id: Option<String>,
    pub avatar_url: Option<String>,
    pub flow: Option<VerificationFlow>,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct VerificationFlow {
    pub flow_id: String,
    pub state: String,
    pub incoming: bool,
    pub emojis: Vec<EmojiItem>,
    pub formatted_emojis: Option<String>,
    pub decimals: Option<Vec<u16>>,
    pub message: Option<String>,
    pub other_device_id: Option<String>,
    pub can_accept: bool,
    pub can_confirm: bool,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct EmojiItem {
    pub symbol: String,
    pub description: String,
}
