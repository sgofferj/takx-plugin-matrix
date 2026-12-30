use std::collections::hash_map::DefaultHasher;
use std::collections::{HashMap, HashSet};
use std::fs::{self, File, OpenOptions};
use std::hash::{Hash, Hasher};
use std::io::Cursor;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::atomic::{AtomicU8, Ordering};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use futures_util::StreamExt;
use matrix_sdk::attachment::{
    AttachmentConfig, AttachmentInfo, BaseAudioInfo, BaseFileInfo, BaseImageInfo, BaseVideoInfo,
    Thumbnail,
};
use matrix_sdk::authentication::matrix::MatrixSession;
use matrix_sdk::authentication::oauth::registration::{
    ApplicationType, ClientMetadata, Localized, OAuthGrantType,
};
use matrix_sdk::authentication::oauth::{CsrfToken, OAuthSession};
use matrix_sdk::config::SyncSettings;
use matrix_sdk::encryption::recovery::RecoveryState;
use matrix_sdk::encryption::verification::{
    SasState, SasVerification, VerificationRequest, VerificationRequestState, format_emojis,
};
use matrix_sdk::encryption::{BackupDownloadStrategy, EncryptionSettings, VerificationState};
use matrix_sdk::live_locations_observer::LiveLocationsObserver;
use matrix_sdk::media::{MediaFormat, MediaRequestParameters, MediaThumbnailSettings};
use matrix_sdk::ruma::api::client::receipt::create_receipt::v3::ReceiptType;
use matrix_sdk::ruma::events::key::verification::VerificationMethod;
use matrix_sdk::ruma::events::room::MediaSource;
use matrix_sdk::ruma::events::room::message::{
    LocationMessageEventContent, MessageType, RoomMessageEventContent, TextMessageEventContent,
};
use matrix_sdk::ruma::events::{
    AnyMessageLikeEventContent, ToDeviceEvent,
    key::verification::request::ToDeviceKeyVerificationRequestEventContent,
};
use matrix_sdk::ruma::serde::Raw;
use matrix_sdk::ruma::{
    OwnedMxcUri, OwnedTransactionId, OwnedUserId, RoomId, RoomOrAliasId, UInt, uint,
};
use matrix_sdk::send_queue::{RoomSendQueueUpdate, SendHandle, SendQueueUpdate};
use matrix_sdk::store::RoomLoadSettings;
use matrix_sdk::utils::UrlOrQuery;
use matrix_sdk::{
    Client, LoopCtrl, Room, RoomDisplayName, RoomMemberships, RoomState, SessionChange,
    SqliteStoreConfig,
};
use matrix_sdk_ui::timeline::{
    EventTimelineItem, RoomExt, Timeline, TimelineDetails, TimelineFocus, TimelineItemContent,
    TimelineReadReceiptTracking,
};
use mime::Mime;
use rand::RngCore;
use serde::Deserialize;
use serde::de::DeserializeOwned;
use serde_json::{Value, json};
use tokio::sync::{Mutex, Notify, broadcast};
use tokio::task::JoinHandle;
use url::Url;

use crate::models::{
    AccountMetadata, EmojiItem, LiveLocationShare, ReactionSummary, ReceiptSummary, RoomSummary,
    SecurityStatus, SessionStatus, TimelineEntry, TimelineSnapshot, TypingUserSummary,
    VerificationFlow,
};
use crate::protocol::{
    EventEmitter, INVALID_REQUEST, METHOD_NOT_FOUND, ProtocolError, error_response, result_response,
};
use crate::vault::{self, VaultMaterial};

const ACCOUNT_METADATA_VERSION: u32 = 1;
const CLIENT_URI: &str = "https://github.com/sgofferj/takx-plugin-matrix";
const CONNECTION_OFFLINE: u8 = 0;
const CONNECTION_CONNECTING: u8 = 1;
const CONNECTION_ONLINE: u8 = 2;
const CONNECTION_ERROR: u8 = 3;
const MAX_TEXT_CHARS: usize = 16_000;
const MAX_FORMATTED_HTML_CHARS: usize = 16_000;
const MAX_IDENTIFIER_CHARS: usize = 256;
const PAGE_SIZE: u16 = 30;
const MAX_PAGE_SIZE: u16 = 100;
const MAX_TIMELINE_ENTRIES: usize = 400;
const MAX_READ_RECEIPTS: usize = 50;
const MAX_TYPING_USERS: usize = 20;
const MAX_ATTACHMENT_BYTES: u64 = 50 * 1024 * 1024;
const MAX_MEDIA_DOWNLOAD_BYTES: usize = 50 * 1024 * 1024;
const MAX_ATTACHMENT_FILENAME_CHARS: usize = 255;
const MAX_COT_BYTES: usize = 16 * 1024;
const MAX_OPEN_TIMELINES: usize = 8;
const PREVIEW_MAX_DIMENSION: u32 = 360;
const THUMBNAIL_MAX_DIMENSION: u32 = 320;

pub struct AppState {
    inner: Arc<Mutex<Inner>>,
    emitter: EventEmitter,
    wake: Arc<Notify>,
    _account_lock: File,
}

struct Inner {
    data_dir: PathBuf,
    session: Option<ActiveSession>,
    pending_oauth: Option<PendingOAuth>,
    pending_sso: Option<PendingSso>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum AuthKind {
    Matrix,
    OAuth,
    Sso,
}

impl AuthKind {
    fn as_str(self) -> &'static str {
        match self {
            Self::Matrix => "password",
            Self::OAuth => "oauth",
            Self::Sso => "sso",
        }
    }
}

struct PendingOAuth {
    flow_id: String,
    client: Client,
    state: CsrfToken,
    redirect_uri: Url,
    material: VaultMaterial,
}

struct PendingSso {
    flow_id: String,
    client: Client,
    redirect_uri: Url,
    material: VaultMaterial,
}

struct ActiveSession {
    client: Client,
    metadata: AccountMetadata,
    connection: Arc<AtomicU8>,
    tasks: Vec<JoinHandle<()>>,
    open_timelines: HashMap<String, OpenTimeline>,
    incoming_verifications: Arc<std::sync::Mutex<Vec<IncomingVerification>>>,
    verification: Option<ActiveVerification>,
    account_avatar_url: Option<String>,
    avatar_lookup_done: bool,
    live_observers: HashMap<String, LiveLocationsObserver>,
    location_lines: HashMap<String, (f64, f64, u64)>,
    pending_uploads: Arc<Mutex<HashMap<String, PendingUpload>>>,
    read_markers_ms: HashMap<String, u64>,
    dirty_rooms: bool,
    dirty_timelines: HashSet<String>,
    dirty_security: bool,
}

#[derive(Clone)]
struct PendingUpload {
    upload_id: String,
    room_id: String,
    file_name: String,
    total_bytes: u64,
    transaction_id: OwnedTransactionId,
    handle: SendHandle,
}

struct OpenTimeline {
    room_id: String,
    timeline: Timeline,
    reached_start: bool,
    watch_task: JoinHandle<()>,
    typing_task: JoinHandle<()>,
}

impl Drop for OpenTimeline {
    fn drop(&mut self) {
        self.watch_task.abort();
        self.typing_task.abort();
    }
}

struct IncomingVerification {
    user_id: String,
    flow_id: String,
}

struct ActiveVerification {
    flow_id: String,
    incoming: bool,
    accepted_request: bool,
    accepted_sas: bool,
    request: VerificationRequest,
    sas: Option<SasVerification>,
    state: String,
    message: Option<String>,
    other_device_id: Option<String>,
    emojis: Vec<EmojiItem>,
    formatted_emojis: Option<String>,
    decimals: Option<Vec<u16>>,
    can_accept: bool,
    can_confirm: bool,
}

#[derive(Debug, thiserror::Error)]
pub enum AppError {
    #[error("Unknown method")]
    MethodNotFound,
    #[error("{0}")]
    InvalidParams(String),
    #[error("Matrix is not signed in")]
    NotAuthenticated,
    #[error("An account is already configured on this installation")]
    AlreadyConfigured,
    #[error("No Matrix account is configured")]
    NotConfigured,
    #[error("The saved Matrix account could not be restored")]
    Locked,
    #[error("{0}")]
    Auth(String),
    #[error("{0}")]
    Matrix(String),
    #[error("{0}")]
    Vault(String),
    #[error("{0}")]
    Room(String),
    #[error("I/O error: {0}")]
    Io(String),
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct LoginPasswordParams {
    server: String,
    username: String,
    password: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct OAuthStartParams {
    server: String,
    redirect_uri: String,
    #[serde(default)]
    homeserver: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct OAuthFinishParams {
    flow_id: String,
    callback_url: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct OAuthFlowParams {
    flow_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SsoStartParams {
    server: String,
    redirect_uri: String,
    #[serde(default)]
    homeserver: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SsoFinishParams {
    flow_id: String,
    callback_url: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SsoFlowParams {
    flow_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct CancelUploadParams {
    upload_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct JoinRoomParams {
    room_id_or_alias: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct CreateDmParams {
    user_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct InviteUserParams {
    room_id: String,
    user_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ToggleReactionParams {
    room_id: String,
    item_id: String,
    key: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RoomParams {
    room_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SetTypingParams {
    room_id: String,
    typing: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct LocationRuleParams {
    room_id: String,
    #[serde(default)]
    allow_other_servers: bool,
}

#[derive(Deserialize, Clone, Copy)]
#[serde(rename_all = "camelCase")]
struct LocationParams {
    latitude: f64,
    longitude: f64,
    #[serde(default)]
    accuracy: Option<f64>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SendTextParams {
    room_id: String,
    text: String,
    #[serde(default)]
    location: Option<LocationParams>,
    #[serde(default)]
    allow_other_servers: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SendMapItemParams {
    room_id: String,
    body: String,
    latitude: f64,
    longitude: f64,
    cot_xml: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SendAttachmentParams {
    room_id: String,
    path: String,
    caption: Option<String>,
    #[serde(default)]
    location: Option<LocationParams>,
    #[serde(default)]
    allow_other_servers: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct MediaItemParams {
    room_id: String,
    item_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PaginateParams {
    room_id: String,
    count: Option<u16>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RecoverParams {
    recovery_key: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct VerificationConfirmParams {
    #[serde(default)]
    flow_id: Option<String>,
    approve: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct AvatarParams {
    mxc_url: String,
}

impl AppState {
    pub fn new(data_dir: PathBuf) -> Result<Self, AppError> {
        Self::with_events(data_dir, EventEmitter::disabled())
    }

    pub fn with_events(data_dir: PathBuf, emitter: EventEmitter) -> Result<Self, AppError> {
        fs::create_dir_all(&data_dir).map_err(io_error)?;
        vault::set_directory_permissions(&data_dir).map_err(vault_error)?;
        let lock_path = data_dir.join("account.lock");
        let lock_file = OpenOptions::new()
            .create(true)
            .read(true)
            .write(true)
            .truncate(false)
            .open(&lock_path)
            .map_err(io_error)?;
        vault::set_file_permissions(&lock_path).map_err(vault_error)?;
        lock_file.try_lock().map_err(|_| {
            AppError::Io("Matrix account data is already in use by another instance".to_owned())
        })?;
        Ok(Self {
            inner: Arc::new(Mutex::new(Inner {
                data_dir,
                session: None,
                pending_oauth: None,
                pending_sso: None,
            })),
            emitter,
            wake: Arc::new(Notify::new()),
            _account_lock: lock_file,
        })
    }

    pub async fn initialize(&self) {
        let mut inner = self.inner.lock().await;
        if inner.session.is_none()
            && let Err(error) = inner
                .restore_saved_session(&self.inner, &self.emitter, &self.wake)
                .await
        {
            eprintln!("Matrix session was not restored automatically: {error}");
        }
    }

    pub async fn dispatch(&self, request: &crate::protocol::Request) -> Value {
        let id = request.id.clone().unwrap_or(Value::Null);
        if request.jsonrpc != "2.0" {
            return error_response(id, INVALID_REQUEST, "jsonrpc must be exactly 2.0");
        }
        match self.dispatch_inner(request).await {
            Ok(result) => result_response(id, result),
            Err(error) => ProtocolError::from(&error).response(id),
        }
    }

    async fn dispatch_inner(&self, request: &crate::protocol::Request) -> Result<Value, AppError> {
        match request.method.as_str() {
            "system.ping" => Ok(json!({
                "protocol": crate::protocol::PROTOCOL_NAME,
                "sidecarVersion": env!("CARGO_PKG_VERSION"),
                "processId": std::process::id(),
                "capabilities": [
                    "system.ping",
                    "system.shutdown",
                    "auth.loginPassword",
                    "auth.oauthStart",
                    "auth.oauthFinish",
                    "auth.oauthCancel",
                    "auth.ssoStart",
                    "auth.ssoFinish",
                    "auth.ssoCancel",
                    "session.status",
                    "session.unlock",
                    "session.logout",
                    "rooms.list",
                    "room.open",
                    "room.timeline",
                    "room.paginate",
                    "room.sendText",
                    "room.sendMapItem",
                    "room.sendAttachment",
                    "attachment.cancel",
                    "room.toggleReaction",
                    "room.mapItemCot",
                    "room.locationRule",
                    "room.markRead",
                    "room.setTyping",
                    "room.join",
                    "room.invite",
                    "room.acceptInvite",
                    "room.declineInvite",
                    "dm.create",
                    "liveLocations.list",
                    "media.thumbnail",
                    "media.download",
                    "security.status",
                    "security.recover",
                    "security.enableRecovery",
                    "security.verificationStart",
                    "security.verificationAccept",
                    "security.verificationConfirm",
                    "security.verificationCancel",
                    "security.verificationReset",
                    "avatars.fetch"
                ]
            })),
            "auth.loginPassword" => {
                let params: LoginPasswordParams = parse_params(request.params.clone())?;
                self.login_password(params).await
            }
            "auth.oauthStart" => {
                let params: OAuthStartParams = parse_params(request.params.clone())?;
                self.oauth_start(params).await
            }
            "auth.oauthFinish" => {
                let params: OAuthFinishParams = parse_params(request.params.clone())?;
                self.oauth_finish(params).await
            }
            "auth.oauthCancel" => {
                let params: OAuthFlowParams = parse_params(request.params.clone())?;
                self.oauth_cancel(params).await
            }
            "auth.ssoStart" => {
                let params: SsoStartParams = parse_params(request.params.clone())?;
                self.sso_start(params).await
            }
            "auth.ssoFinish" => {
                let params: SsoFinishParams = parse_params(request.params.clone())?;
                self.sso_finish(params).await
            }
            "auth.ssoCancel" => {
                let params: SsoFlowParams = parse_params(request.params.clone())?;
                self.sso_cancel(params).await
            }
            "session.status" => self.status().await,
            "session.unlock" => self.unlock().await,
            "session.logout" => self.logout().await,
            "rooms.list" => self.rooms_list().await,
            "room.open" => {
                let params: RoomParams = parse_params(request.params.clone())?;
                self.open_room(params).await
            }
            "room.timeline" => {
                let params: RoomParams = parse_params(request.params.clone())?;
                self.room_timeline(params).await
            }
            "room.paginate" => {
                let params: PaginateParams = parse_params(request.params.clone())?;
                self.paginate(params).await
            }
            "room.sendText" => {
                let params: SendTextParams = parse_params(request.params.clone())?;
                self.send_text(params).await
            }
            "room.sendMapItem" => {
                let params: SendMapItemParams = parse_params(request.params.clone())?;
                self.send_map_item(params).await
            }
            "room.sendAttachment" => {
                let params: SendAttachmentParams = parse_params(request.params.clone())?;
                self.send_attachment(params).await
            }
            "attachment.cancel" => {
                let params: CancelUploadParams = parse_params(request.params.clone())?;
                self.cancel_attachment(params).await
            }
            "room.toggleReaction" => {
                let params: ToggleReactionParams = parse_params(request.params.clone())?;
                self.toggle_reaction(params).await
            }
            "media.thumbnail" => {
                let params: MediaItemParams = parse_params(request.params.clone())?;
                self.media_thumbnail(params).await
            }
            "media.download" => {
                let params: MediaItemParams = parse_params(request.params.clone())?;
                self.media_download(params).await
            }
            "room.mapItemCot" => {
                let params: MediaItemParams = parse_params(request.params.clone())?;
                self.map_item_cot(params).await
            }
            "room.locationRule" => {
                let params: LocationRuleParams = parse_params(request.params.clone())?;
                self.location_rule(params).await
            }
            "liveLocations.list" => self.live_locations().await,
            "room.markRead" => {
                let params: RoomParams = parse_params(request.params.clone())?;
                self.mark_read(params).await
            }
            "room.setTyping" => {
                let params: SetTypingParams = parse_params(request.params.clone())?;
                self.set_typing(params).await
            }
            "room.join" => {
                let params: JoinRoomParams = parse_params(request.params.clone())?;
                self.join_room(params).await
            }
            "room.invite" => {
                let params: InviteUserParams = parse_params(request.params.clone())?;
                self.invite_user(params).await
            }
            "room.acceptInvite" => {
                let params: RoomParams = parse_params(request.params.clone())?;
                self.accept_invite(params).await
            }
            "room.declineInvite" => {
                let params: RoomParams = parse_params(request.params.clone())?;
                self.decline_invite(params).await
            }
            "dm.create" => {
                let params: CreateDmParams = parse_params(request.params.clone())?;
                self.create_dm(params).await
            }
            "security.status" => self.security_status().await,
            "security.recover" => {
                let params: RecoverParams = parse_params(request.params.clone())?;
                self.security_recover(params).await
            }
            "security.enableRecovery" => self.security_enable_recovery().await,
            "security.verificationStart" => self.security_verification_start().await,
            "security.verificationAccept" => self.security_verification_accept().await,
            "security.verificationConfirm" => {
                let params: VerificationConfirmParams = parse_params(request.params.clone())?;
                self.security_verification_confirm(params).await
            }
            "security.verificationCancel" => self.security_verification_cancel().await,
            "security.verificationReset" => self.security_verification_reset().await,
            "avatars.fetch" => {
                let params: AvatarParams = parse_params(request.params.clone())?;
                self.fetch_avatar(params).await
            }
            _ => Err(AppError::MethodNotFound),
        }
    }

    async fn status(&self) -> Result<Value, AppError> {
        let inner = self.inner.lock().await;
        serde_json::to_value(inner.status()).map_err(json_error)
    }

    async fn login_password(&self, params: LoginPasswordParams) -> Result<Value, AppError> {
        validate_server(&params.server)?;
        validate_identifier(&params.username, "username")?;
        if params.password.is_empty() || params.password.len() > 1024 {
            return Err(AppError::InvalidParams(
                "Password must not be empty or excessively long".to_owned(),
            ));
        }

        let mut inner = self.inner.lock().await;
        if inner.session.is_some() || inner.metadata()?.is_some() {
            return Err(AppError::AlreadyConfigured);
        }
        if inner.pending_oauth.is_some() || inner.pending_sso.is_some() {
            return Err(AppError::Auth(
                "A browser sign-in is already in progress".to_owned(),
            ));
        }
        let account_dir = inner.account_dir();
        let cache_dir = inner.cache_dir();
        let material = VaultMaterial::generate();
        let result = perform_password_login(
            &params.server,
            &params.username,
            &params.password,
            &account_dir,
            &cache_dir,
            &material.store_key,
        )
        .await;
        match result {
            Ok((client, metadata, session)) => {
                if let Err(error) = persist_account(
                    &inner.data_dir,
                    &account_dir,
                    &metadata,
                    &session,
                    &material,
                ) {
                    drop(client);
                    cleanup_account_dirs(&inner.data_dir);
                    vault::clear_material(&inner.data_dir);
                    return Err(error);
                }
                inner.install_session(
                    &self.inner,
                    &self.emitter,
                    &self.wake,
                    client,
                    metadata,
                    AuthKind::Matrix,
                    material,
                    &account_dir,
                );
                serde_json::to_value(inner.status()).map_err(json_error)
            }
            Err(error) => {
                cleanup_account_dirs(&inner.data_dir);
                vault::clear_material(&inner.data_dir);
                Err(error)
            }
        }
    }

    async fn oauth_start(&self, params: OAuthStartParams) -> Result<Value, AppError> {
        validate_server(&params.server)?;
        let redirect_uri = validate_loopback_redirect(&params.redirect_uri)?;
        let homeserver = params
            .homeserver
            .as_deref()
            .map(validate_oauth_homeserver)
            .transpose()?;
        let server = if homeserver.is_some() {
            params.server.trim().to_owned()
        } else {
            normalize_oauth_server(&params.server)?
        };
        let mut inner = self.inner.lock().await;
        if inner.session.is_some() || inner.metadata()?.is_some() {
            return Err(AppError::AlreadyConfigured);
        }
        if inner.pending_oauth.is_some() || inner.pending_sso.is_some() {
            return Err(AppError::Auth(
                "A browser sign-in is already in progress".to_owned(),
            ));
        }
        cleanup_account_dirs(&inner.data_dir);
        vault::clear_material(&inner.data_dir);
        let account_dir = inner.account_dir();
        let cache_dir = inner.cache_dir();
        let material = VaultMaterial::generate();
        match perform_oauth_start(
            &server,
            homeserver.as_deref(),
            redirect_uri,
            &account_dir,
            &cache_dir,
            material,
        )
        .await
        {
            Ok((pending, url)) => {
                let flow_id = pending.flow_id.clone();
                inner.pending_oauth = Some(pending);
                Ok(json!({ "flowId": flow_id, "url": url }))
            }
            Err(error) => {
                cleanup_account_dirs(&inner.data_dir);
                vault::clear_material(&inner.data_dir);
                Err(error)
            }
        }
    }

    async fn oauth_finish(&self, params: OAuthFinishParams) -> Result<Value, AppError> {
        if params.callback_url.is_empty()
            || params.callback_url.len() > 2048
            || params.callback_url.chars().any(char::is_control)
        {
            return Err(AppError::InvalidParams(
                "Invalid OAuth callback URL".to_owned(),
            ));
        }
        let mut inner = self.inner.lock().await;
        let Some(pending) = inner.pending_oauth.take() else {
            return Err(AppError::Auth("No OAuth sign-in is in progress".to_owned()));
        };
        if pending.flow_id != params.flow_id {
            inner.pending_oauth = Some(pending);
            return Err(AppError::InvalidParams(
                "OAuth sign-in flow does not match".to_owned(),
            ));
        }
        let callback = match Url::parse(&params.callback_url) {
            Ok(url) => url,
            Err(_) => {
                abort_pending_oauth(&inner, pending).await;
                return Err(AppError::InvalidParams(
                    "Invalid OAuth callback URL".to_owned(),
                ));
            }
        };
        if callback.scheme() != pending.redirect_uri.scheme()
            || callback.host_str() != pending.redirect_uri.host_str()
            || callback.port() != pending.redirect_uri.port()
            || callback.path() != pending.redirect_uri.path()
            || callback.username() != ""
            || callback.password().is_some()
        {
            abort_pending_oauth(&inner, pending).await;
            return Err(AppError::InvalidParams(
                "OAuth callback does not match the sign-in redirect".to_owned(),
            ));
        }
        if let Err(error) = pending.client.oauth().finish_login(callback.into()).await {
            abort_pending_oauth(&inner, pending).await;
            return Err(AppError::Auth(format!(
                "Sign-in failed: {}",
                sanitize_error(&error.to_string())
            )));
        }
        let Some(meta) = pending.client.session_meta().cloned() else {
            abort_pending_oauth(&inner, pending).await;
            return Err(AppError::Auth(
                "Homeserver did not return a session".to_owned(),
            ));
        };
        let Some(session) = pending.client.oauth().full_session() else {
            abort_pending_oauth(&inner, pending).await;
            return Err(AppError::Auth(
                "Homeserver did not return an OAuth session".to_owned(),
            ));
        };
        let metadata = AccountMetadata {
            version: ACCOUNT_METADATA_VERSION,
            auth_kind: AuthKind::OAuth.as_str().to_owned(),
            homeserver: pending.client.homeserver().to_string(),
            user_id: meta.user_id.to_string(),
            device_id: meta.device_id.to_string(),
            created_at_ms: now_ms(),
        };
        let data_dir = inner.data_dir.clone();
        let account_dir = inner.account_dir();
        if let Err(error) = persist_oauth_account(
            &data_dir,
            &account_dir,
            &metadata,
            &session,
            &pending.material,
        ) {
            abort_pending_oauth(&inner, pending).await;
            return Err(error);
        }
        let PendingOAuth {
            client, material, ..
        } = pending;
        inner.install_session(
            &self.inner,
            &self.emitter,
            &self.wake,
            client,
            metadata,
            AuthKind::OAuth,
            material,
            &account_dir,
        );
        serde_json::to_value(inner.status()).map_err(json_error)
    }

    async fn oauth_cancel(&self, params: OAuthFlowParams) -> Result<Value, AppError> {
        let mut inner = self.inner.lock().await;
        let Some(pending) = inner.pending_oauth.take() else {
            return Ok(json!({ "cancelled": false }));
        };
        if pending.flow_id != params.flow_id {
            inner.pending_oauth = Some(pending);
            return Err(AppError::InvalidParams(
                "OAuth sign-in flow does not match".to_owned(),
            ));
        }
        let _ = pending.client.oauth().abort_login(&pending.state).await;
        cleanup_account_dirs(&inner.data_dir);
        vault::clear_material(&inner.data_dir);
        Ok(json!({ "cancelled": true }))
    }

    async fn sso_start(&self, params: SsoStartParams) -> Result<Value, AppError> {
        validate_server(&params.server)?;
        let redirect_uri = validate_loopback_redirect(&params.redirect_uri)?;
        let homeserver = params
            .homeserver
            .as_deref()
            .map(validate_oauth_homeserver)
            .transpose()?;
        let server = if homeserver.is_some() {
            params.server.trim().to_owned()
        } else {
            normalize_oauth_server(&params.server)?
        };
        let mut inner = self.inner.lock().await;
        if inner.session.is_some() || inner.metadata()?.is_some() {
            return Err(AppError::AlreadyConfigured);
        }
        if inner.pending_oauth.is_some() || inner.pending_sso.is_some() {
            return Err(AppError::Auth(
                "A browser sign-in is already in progress".to_owned(),
            ));
        }
        cleanup_account_dirs(&inner.data_dir);
        vault::clear_material(&inner.data_dir);
        let account_dir = inner.account_dir();
        let cache_dir = inner.cache_dir();
        let material = VaultMaterial::generate();
        match perform_sso_start(
            &server,
            homeserver.as_deref(),
            redirect_uri,
            &account_dir,
            &cache_dir,
            material,
        )
        .await
        {
            Ok((pending, url)) => {
                let flow_id = pending.flow_id.clone();
                inner.pending_sso = Some(pending);
                Ok(json!({ "flowId": flow_id, "url": url }))
            }
            Err(error) => {
                cleanup_account_dirs(&inner.data_dir);
                vault::clear_material(&inner.data_dir);
                Err(error)
            }
        }
    }

    async fn sso_finish(&self, params: SsoFinishParams) -> Result<Value, AppError> {
        if params.callback_url.is_empty()
            || params.callback_url.len() > 2048
            || params.callback_url.chars().any(char::is_control)
        {
            return Err(AppError::InvalidParams(
                "Invalid SSO callback URL".to_owned(),
            ));
        }
        let mut inner = self.inner.lock().await;
        let Some(pending) = inner.pending_sso.take() else {
            return Err(AppError::Auth("No SSO sign-in is in progress".to_owned()));
        };
        if pending.flow_id != params.flow_id {
            inner.pending_sso = Some(pending);
            return Err(AppError::InvalidParams(
                "SSO sign-in flow does not match".to_owned(),
            ));
        }
        let callback = match validate_callback_url(&params.callback_url, &pending.redirect_uri) {
            Ok(url) => url,
            Err(error) => {
                abort_pending_sso(&inner, pending).await;
                return Err(error);
            }
        };
        let login_result = match pending
            .client
            .matrix_auth()
            .login_with_sso_callback(UrlOrQuery::Url(callback))
        {
            Ok(login) => login
                .request_refresh_token()
                .initial_device_display_name("TAKX Matrix")
                .send()
                .await
                .map_err(|error| {
                    AppError::Auth(format!(
                        "Sign-in failed: {}",
                        sanitize_error(&error.to_string())
                    ))
                }),
            Err(_) => Err(AppError::Auth(
                "Sign-in failed: callback did not include a login token".to_owned(),
            )),
        };
        if let Err(error) = login_result {
            abort_pending_sso(&inner, pending).await;
            return Err(error);
        }
        let Some(session) = pending.client.matrix_auth().session() else {
            abort_pending_sso(&inner, pending).await;
            return Err(AppError::Auth(
                "Homeserver did not return a session".to_owned(),
            ));
        };
        let metadata = AccountMetadata {
            version: ACCOUNT_METADATA_VERSION,
            auth_kind: AuthKind::Sso.as_str().to_owned(),
            homeserver: pending.client.homeserver().to_string(),
            user_id: session.meta.user_id.to_string(),
            device_id: session.meta.device_id.to_string(),
            created_at_ms: now_ms(),
        };
        let data_dir = inner.data_dir.clone();
        let account_dir = inner.account_dir();
        if let Err(error) = persist_account(
            &data_dir,
            &account_dir,
            &metadata,
            &session,
            &pending.material,
        ) {
            abort_pending_sso(&inner, pending).await;
            return Err(error);
        }
        let PendingSso {
            client, material, ..
        } = pending;
        inner.install_session(
            &self.inner,
            &self.emitter,
            &self.wake,
            client,
            metadata,
            AuthKind::Sso,
            material,
            &account_dir,
        );
        serde_json::to_value(inner.status()).map_err(json_error)
    }

    async fn sso_cancel(&self, params: SsoFlowParams) -> Result<Value, AppError> {
        let mut inner = self.inner.lock().await;
        let Some(pending) = inner.pending_sso.take() else {
            return Ok(json!({ "cancelled": false }));
        };
        if pending.flow_id != params.flow_id {
            inner.pending_sso = Some(pending);
            return Err(AppError::InvalidParams(
                "SSO sign-in flow does not match".to_owned(),
            ));
        }
        cleanup_account_dirs(&inner.data_dir);
        vault::clear_material(&inner.data_dir);
        Ok(json!({ "cancelled": true }))
    }

    async fn unlock(&self) -> Result<Value, AppError> {
        let mut inner = self.inner.lock().await;
        if inner.session.is_some() {
            return serde_json::to_value(inner.status()).map_err(json_error);
        }
        inner
            .restore_saved_session(&self.inner, &self.emitter, &self.wake)
            .await?;
        serde_json::to_value(inner.status()).map_err(json_error)
    }

    async fn logout(&self) -> Result<Value, AppError> {
        let mut inner = self.inner.lock().await;
        let had_account = inner.session.is_some() || inner.metadata()?.is_some();
        if !had_account {
            return Ok(json!({ "loggedOut": true, "remoteLogout": false }));
        }
        let active = inner.session.take();
        let remote_logout = if let Some(mut active) = active {
            active.stop_tasks();
            let remote = tokio::time::timeout(Duration::from_secs(5), active.client.logout())
                .await
                .is_ok_and(|result| result.is_ok());
            drop(active);
            remote
        } else {
            false
        };
        cleanup_account_dirs(&inner.data_dir);
        vault::clear_material(&inner.data_dir);
        self.wake.notify_one();
        Ok(json!({ "loggedOut": true, "remoteLogout": remote_logout }))
    }

    async fn rooms_list(&self) -> Result<Value, AppError> {
        let inner = self.inner.lock().await;
        let active = inner.active()?;
        let rooms = room_summaries(&active.client, &active.read_markers_ms).await;
        Ok(json!({
            "connection": connection_name(&active.connection),
            "rooms": rooms
        }))
    }

    async fn open_room(&self, params: RoomParams) -> Result<Value, AppError> {
        validate_room_id(&params.room_id)?;
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        let opened = build_timeline(
            &active.client,
            &params.room_id,
            self.inner.clone(),
            self.wake.clone(),
            self.emitter.clone(),
        )
        .await?;
        let snapshot = snapshot_from_timeline(&opened, active.client.user_id()).await?;
        if !active.open_timelines.contains_key(&params.room_id)
            && active.open_timelines.len() >= MAX_OPEN_TIMELINES
            && let Some(oldest) = active.open_timelines.keys().next().cloned()
        {
            active.open_timelines.remove(&oldest);
        }
        active.open_timelines.insert(params.room_id.clone(), opened);
        serde_json::to_value(snapshot).map_err(json_error)
    }

    async fn room_timeline(&self, params: RoomParams) -> Result<Value, AppError> {
        validate_room_id(&params.room_id)?;
        let inner = self.inner.lock().await;
        let active = inner.active()?;
        let open = active.open_timelines.get(&params.room_id).ok_or_else(|| {
            AppError::Room("Open the room before reading its timeline".to_owned())
        })?;
        let snapshot = snapshot_from_timeline(open, active.client.user_id()).await?;
        serde_json::to_value(snapshot).map_err(json_error)
    }

    async fn paginate(&self, params: PaginateParams) -> Result<Value, AppError> {
        validate_room_id(&params.room_id)?;
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        let own_user_id = active.client.user_id().map(ToOwned::to_owned);
        let count = params.count.unwrap_or(PAGE_SIZE).clamp(1, MAX_PAGE_SIZE);
        let open = active
            .open_timelines
            .get_mut(&params.room_id)
            .ok_or_else(|| {
                AppError::Room("Open the room before loading older messages".to_owned())
            })?;
        let reached_start = open
            .timeline
            .paginate_backwards(count)
            .await
            .map_err(matrix_error("Could not load older messages"))?;
        open.reached_start = reached_start;
        let snapshot = snapshot_from_timeline(open, own_user_id.as_deref()).await?;
        serde_json::to_value(snapshot).map_err(json_error)
    }

    async fn send_text(&self, params: SendTextParams) -> Result<Value, AppError> {
        validate_room_id(&params.room_id)?;
        if params.text.is_empty() || params.text.chars().count() > MAX_TEXT_CHARS {
            return Err(AppError::InvalidParams(format!(
                "Message must contain 1–{MAX_TEXT_CHARS} characters"
            )));
        }
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        let room_id = RoomId::parse(&params.room_id)
            .map_err(|_| AppError::InvalidParams("Invalid room ID".to_owned()))?;
        let room = active
            .client
            .get_room(&room_id)
            .ok_or_else(|| AppError::Room("Room is not available".to_owned()))?;
        let mut text = params.text;
        let mut extra_content = None;
        if let Some(location) = params.location {
            let (latitude, longitude, accuracy) = normalize_location(location)?;
            if !room_allows_location_sharing(&room, params.allow_other_servers).await {
                return Err(AppError::InvalidParams(
                    "Location sharing is not allowed in this room".to_owned(),
                ));
            }
            let mut extra = serde_json::Map::new();
            extra.insert(
                "fi.opendefence.location".to_owned(),
                json!({
                    "geo_uri": format_geo_uri(latitude, longitude, accuracy),
                    "ts": now_ms()
                }),
            );
            extra_content = Some(extra);
            let now = now_ms();
            let due = active.location_lines.get(&params.room_id).is_none_or(
                |&(last_lat, last_lon, last_at)| {
                    now.saturating_sub(last_at) > 10 * 60_000
                        || distance_m(last_lat, last_lon, latitude, longitude) > 100.0
                },
            );
            if due {
                let line = format!(
                    "📍 {}, {}",
                    format_degrees(latitude),
                    format_degrees(longitude)
                );
                text = format!("{}\n\n{}", text.trim_end(), line);
                active
                    .location_lines
                    .insert(params.room_id.clone(), (latitude, longitude, now));
            }
        }
        if !active.open_timelines.contains_key(&params.room_id) {
            let opened = build_timeline(
                &active.client,
                &params.room_id,
                self.inner.clone(),
                self.wake.clone(),
                self.emitter.clone(),
            )
            .await?;
            active.open_timelines.insert(params.room_id.clone(), opened);
        }
        let open = active
            .open_timelines
            .get(&params.room_id)
            .expect("opened above");
        let content =
            AnyMessageLikeEventContent::RoomMessage(RoomMessageEventContent::text_plain(text));
        open.timeline
            .send_with_extra_content(content, extra_content)
            .await
            .map_err(matrix_error("Could not queue the message"))?;
        active.mark_room_dirty(&params.room_id);
        Ok(json!({ "queued": true }))
    }

    async fn send_map_item(&self, params: SendMapItemParams) -> Result<Value, AppError> {
        validate_room_id(&params.room_id)?;
        let body = params.body.trim();
        let geo_uri = validate_map_item(body, params.latitude, params.longitude, &params.cot_xml)?;
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        let room = active
            .client
            .get_room(
                &RoomId::parse(&params.room_id)
                    .map_err(|_| AppError::InvalidParams("Invalid room ID".to_owned()))?,
            )
            .ok_or_else(|| AppError::Room("Room is not available".to_owned()))?;
        let content = RoomMessageEventContent::new(MessageType::Location(
            LocationMessageEventContent::new(body.to_owned(), geo_uri),
        ));
        let mut extra_content = serde_json::Map::new();
        extra_content.insert(
            "fi.opendefence.cot".to_owned(),
            Value::String(params.cot_xml),
        );
        room.send_queue()
            .send(AnyMessageLikeEventContent::RoomMessage(content))
            .with_extra_content(extra_content)
            .await
            .map_err(matrix_error("Could not queue the map item message"))?;
        active.mark_room_dirty(&params.room_id);
        Ok(json!({ "queued": true }))
    }

    async fn send_attachment(&self, params: SendAttachmentParams) -> Result<Value, AppError> {
        validate_room_id(&params.room_id)?;
        if params.path.is_empty()
            || params.path.len() > 4096
            || params.path.chars().any(char::is_control)
        {
            return Err(AppError::InvalidParams(
                "Invalid attachment path".to_owned(),
            ));
        }
        let path = PathBuf::from(&params.path);
        let metadata = fs::symlink_metadata(&path)
            .map_err(|_| AppError::InvalidParams("Attachment file is not accessible".to_owned()))?;
        if !metadata.file_type().is_file() {
            return Err(AppError::InvalidParams(
                "Attachment is not a regular file".to_owned(),
            ));
        }
        let file_size = metadata.len();
        if file_size == 0 || file_size > MAX_ATTACHMENT_BYTES {
            return Err(AppError::InvalidParams(format!(
                "Attachment must be between 1 byte and {} MiB",
                MAX_ATTACHMENT_BYTES / (1024 * 1024)
            )));
        }
        let filename = path
            .file_name()
            .and_then(|name| name.to_str())
            .map(str::to_owned)
            .ok_or_else(|| AppError::InvalidParams("Invalid attachment filename".to_owned()))?;
        validate_attachment_filename(&filename)?;
        let mut caption = normalize_caption(params.caption)?;
        let data = fs::read(&path).map_err(io_error)?;
        if data.is_empty() || data.len() as u64 > MAX_ATTACHMENT_BYTES {
            return Err(AppError::InvalidParams(
                "Attachment exceeds the size limit".to_owned(),
            ));
        }
        let (content_type, thumbnail, info) = prepare_attachment(&filename, &data)?;
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        let room_id = RoomId::parse(&params.room_id)
            .map_err(|_| AppError::InvalidParams("Invalid room ID".to_owned()))?;
        let room = active
            .client
            .get_room(&room_id)
            .ok_or_else(|| AppError::Room("Room is not available".to_owned()))?;
        let mut extra_content = None;
        if let Some(location) = params.location {
            let (latitude, longitude, accuracy) = normalize_location(location)?;
            if !room_allows_location_sharing(&room, params.allow_other_servers).await {
                return Err(AppError::InvalidParams(
                    "Location sharing is not allowed in this room".to_owned(),
                ));
            }
            let mut extra = serde_json::Map::new();
            extra.insert(
                "fi.opendefence.location".to_owned(),
                json!({
                    "geo_uri": format_geo_uri(latitude, longitude, accuracy),
                    "ts": now_ms()
                }),
            );
            extra_content = Some(extra);
            let now = now_ms();
            let due = active.location_lines.get(&params.room_id).is_none_or(
                |&(last_lat, last_lon, last_at)| {
                    now.saturating_sub(last_at) > 10 * 60_000
                        || distance_m(last_lat, last_lon, latitude, longitude) > 100.0
                },
            );
            if due {
                let line = format!(
                    "📍 {}, {}",
                    format_degrees(latitude),
                    format_degrees(longitude)
                );
                caption = Some(match caption {
                    Some(existing) if !existing.is_empty() => {
                        format!("{}\n\n{}", existing.trim_end(), line)
                    }
                    _ => line,
                });
                active
                    .location_lines
                    .insert(params.room_id.clone(), (latitude, longitude, now));
            }
        }
        let mut config = AttachmentConfig::new().info(info);
        if let Some(thumbnail) = thumbnail {
            config = config.thumbnail(Some(thumbnail));
        }
        if let Some(caption) = caption {
            config = config.caption(Some(TextMessageEventContent::plain(caption)));
        }
        if let Some(extra_content) = extra_content {
            config = config.extra_content(Some(extra_content));
        }
        let upload_id = random_flow_id();
        let file_name_for_event = filename.clone();
        let handle = room
            .send_queue()
            .send_attachment(filename, content_type, data, config)
            .await
            .map_err(matrix_error("Could not queue the attachment"))?;
        let transaction_id = handle.transaction_id().to_owned();
        active.pending_uploads.lock().await.insert(
            upload_id.clone(),
            PendingUpload {
                upload_id: upload_id.clone(),
                room_id: params.room_id.clone(),
                file_name: file_name_for_event.clone(),
                total_bytes: file_size,
                transaction_id,
                handle,
            },
        );
        active.mark_room_dirty(&params.room_id);
        emit_attachment_progress(
            &self.emitter,
            &upload_id,
            &params.room_id,
            &file_name_for_event,
            "queued",
            0,
            file_size,
            None,
        );
        self.wake.notify_one();
        Ok(json!({
            "queued": true,
            "uploadId": upload_id,
            "fileName": file_name_for_event,
            "totalBytes": file_size
        }))
    }

    async fn cancel_attachment(&self, params: CancelUploadParams) -> Result<Value, AppError> {
        let upload_id = params.upload_id.trim();
        if upload_id.len() != 32
            || !upload_id
                .chars()
                .all(|character| character.is_ascii_hexdigit())
        {
            return Err(AppError::InvalidParams(
                "Invalid attachment upload ID".to_owned(),
            ));
        }
        let uploads = {
            let inner = self.inner.lock().await;
            let active = inner.active()?;
            active.pending_uploads.clone()
        };
        let upload = {
            let pending = uploads.lock().await;
            pending.get(upload_id).cloned()
        };
        let Some(upload) = upload else {
            return Ok(json!({ "cancelled": false }));
        };
        let cancelled = upload
            .handle
            .abort()
            .await
            .map_err(matrix_error("Could not cancel the attachment upload"))?;
        if cancelled {
            let removed = uploads.lock().await.remove(upload_id);
            if removed.is_some() {
                emit_attachment_progress(
                    &self.emitter,
                    &upload.upload_id,
                    &upload.room_id,
                    &upload.file_name,
                    "cancelled",
                    upload.total_bytes,
                    upload.total_bytes,
                    None,
                );
            }
            self.wake.notify_one();
        }
        Ok(json!({ "cancelled": cancelled }))
    }

    async fn toggle_reaction(&self, params: ToggleReactionParams) -> Result<Value, AppError> {
        validate_room_id(&params.room_id)?;
        if params.item_id.is_empty()
            || params.item_id.len() > 256
            || params.item_id.chars().any(char::is_control)
        {
            return Err(AppError::InvalidParams(
                "Invalid reaction target".to_owned(),
            ));
        }
        if params.key.is_empty()
            || params.key.chars().count() > 64
            || params.key.chars().any(char::is_control)
        {
            return Err(AppError::InvalidParams(
                "Reaction must contain 1-64 printable characters".to_owned(),
            ));
        }
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        let open = active
            .open_timelines
            .get_mut(&params.room_id)
            .ok_or_else(|| AppError::Room("Open the room before reacting".to_owned()))?;
        let target = {
            let items = open.timeline.items().await;
            items
                .iter()
                .find(|item| item.unique_id().0 == params.item_id)
                .and_then(|item| item.as_event())
                .map(|event| event.identifier())
        }
        .ok_or_else(|| AppError::Room("The message is no longer in the timeline".to_owned()))?;
        let added = open
            .timeline
            .toggle_reaction(&target, &params.key)
            .await
            .map_err(matrix_error("Could not update reaction"))?;
        active.mark_room_dirty(&params.room_id);
        Ok(json!({ "added": added }))
    }

    async fn media_thumbnail(&self, params: MediaItemParams) -> Result<Value, AppError> {
        validate_media_params(&params)?;
        let (client, descriptor, previews_dir, key) = {
            let inner = self.inner.lock().await;
            let active = inner.active()?;
            let open = active
                .open_timelines
                .get(&params.room_id)
                .ok_or_else(|| AppError::Room("Open the room before loading media".to_owned()))?;
            let descriptor = find_media_descriptor(&open.timeline, &params.item_id).await?;
            if descriptor
                .size
                .is_some_and(|size| size > MAX_MEDIA_DOWNLOAD_BYTES as u64)
            {
                return Err(AppError::Matrix(
                    "Media exceeds the preview size limit".to_owned(),
                ));
            }
            let key = format!(
                "{}\n{}\n{}",
                params.room_id,
                params.item_id,
                media_source_key(&descriptor.source)
            );
            (
                active.client.clone(),
                descriptor,
                inner.data_dir.join("previews"),
                key,
            )
        };
        let path = media_cache_path(&previews_dir, &key, "png")?;
        if !path.is_file() {
            let bytes = if let Some(thumbnail_source) = descriptor.thumbnail_source {
                match fetch_media_bytes(&client, thumbnail_source).await {
                    Ok(bytes) => bytes,
                    Err(_) => fetch_media_bytes(&client, descriptor.source).await?,
                }
            } else {
                fetch_media_bytes(&client, descriptor.source).await?
            };
            check_media_size(&bytes)?;
            let png = reencode_preview(&bytes)?;
            write_private_atomic(&path, &png)?;
        }
        Ok(json!({ "path": path.to_string_lossy() }))
    }

    async fn media_download(&self, params: MediaItemParams) -> Result<Value, AppError> {
        validate_media_params(&params)?;
        let (client, descriptor, downloads_dir, key) = {
            let inner = self.inner.lock().await;
            let active = inner.active()?;
            let open = active.open_timelines.get(&params.room_id).ok_or_else(|| {
                AppError::Room("Open the room before downloading media".to_owned())
            })?;
            let descriptor = find_media_descriptor(&open.timeline, &params.item_id).await?;
            if descriptor
                .size
                .is_some_and(|size| size > MAX_MEDIA_DOWNLOAD_BYTES as u64)
            {
                return Err(AppError::Matrix(
                    "Attachment exceeds the download size limit".to_owned(),
                ));
            }
            let key = format!(
                "{}\n{}\n{}",
                params.room_id,
                params.item_id,
                media_source_key(&descriptor.source)
            );
            (
                active.client.clone(),
                descriptor,
                inner.data_dir.join("downloads"),
                key,
            )
        };
        let path = media_cache_path(&downloads_dir, &key, "bin")?;
        if !path.is_file() {
            let bytes = fetch_media_bytes(&client, descriptor.source).await?;
            check_media_size(&bytes)?;
            write_private_atomic(&path, &bytes)?;
        }
        Ok(json!({ "path": path.to_string_lossy() }))
    }

    async fn map_item_cot(&self, params: MediaItemParams) -> Result<Value, AppError> {
        validate_media_params(&params)?;
        let inner = self.inner.lock().await;
        let active = inner.active()?;
        let open = active
            .open_timelines
            .get(&params.room_id)
            .ok_or_else(|| AppError::Room("Open the room before loading a map item".to_owned()))?;
        let items = open.timeline.items().await;
        for item in items.iter() {
            if item.unique_id().0 != params.item_id {
                continue;
            }
            let Some(event) = item.as_event() else {
                break;
            };
            let cot = inbound_cot_xml(event)
                .ok_or_else(|| AppError::Room("Map item data is not available".to_owned()))?;
            return Ok(json!({ "cot": cot }));
        }
        Err(AppError::Room(
            "Map item is no longer in the timeline".to_owned(),
        ))
    }

    async fn location_rule(&self, params: LocationRuleParams) -> Result<Value, AppError> {
        validate_room_id(&params.room_id)?;
        let inner = self.inner.lock().await;
        let active = inner.active()?;
        let room_id = RoomId::parse(&params.room_id)
            .map_err(|_| AppError::InvalidParams("Invalid room ID".to_owned()))?;
        let room = active
            .client
            .get_room(&room_id)
            .ok_or_else(|| AppError::Room("Room is not available".to_owned()))?;
        Ok(json!({
            "allowed": room_allows_location_sharing(&room, params.allow_other_servers).await
        }))
    }

    async fn live_locations(&self) -> Result<Value, AppError> {
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        let shares = collect_live_locations(active).await;
        Ok(json!({ "shares": shares }))
    }

    async fn mark_read(&self, params: RoomParams) -> Result<Value, AppError> {
        validate_room_id(&params.room_id)?;
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        let latest_ms = {
            let open = active
                .open_timelines
                .get(&params.room_id)
                .ok_or_else(|| AppError::Room("Open the room before marking it read".to_owned()))?;
            let latest_ms = open
                .timeline
                .room()
                .latest_event_timestamp()
                .map(|timestamp| i64::from(timestamp.0).max(0) as u64);
            open.timeline
                .mark_as_read(ReceiptType::Read)
                .await
                .map_err(matrix_error("Could not mark the room read"))?;
            latest_ms
        };
        if let Some(marker) = latest_ms {
            active
                .read_markers_ms
                .insert(params.room_id.clone(), marker);
        }
        active.dirty_rooms = true;
        drop(inner);
        self.wake.notify_one();
        Ok(json!({ "ok": true }))
    }

    async fn set_typing(&self, params: SetTypingParams) -> Result<Value, AppError> {
        validate_room_id(&params.room_id)?;
        let room = {
            let inner = self.inner.lock().await;
            let active = inner.active()?;
            let room_id = RoomId::parse(&params.room_id)
                .map_err(|_| AppError::InvalidParams("Invalid room ID".to_owned()))?;
            active
                .client
                .get_room(&room_id)
                .ok_or_else(|| AppError::Room("Room is not available".to_owned()))?
        };
        room.typing_notice(params.typing)
            .await
            .map_err(matrix_error("Could not update typing state"))?;
        Ok(json!({ "typing": params.typing }))
    }

    async fn join_room(&self, params: JoinRoomParams) -> Result<Value, AppError> {
        let target = params.room_id_or_alias.trim();
        if target.is_empty()
            || target.len() > MAX_IDENTIFIER_CHARS
            || target.chars().any(char::is_control)
            || target.chars().any(char::is_whitespace)
        {
            return Err(AppError::InvalidParams(
                "Invalid room ID or alias".to_owned(),
            ));
        }
        let alias = <&RoomOrAliasId>::try_from(target)
            .map_err(|_| AppError::InvalidParams("Invalid room ID or alias".to_owned()))?;
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        let room = active
            .client
            .join_room_by_id_or_alias(alias, &[])
            .await
            .map_err(matrix_error("Could not join the room"))?;
        active.dirty_rooms = true;
        Ok(json!({
            "roomId": room.room_id().to_string(),
            "joined": true
        }))
    }

    async fn invite_user(&self, params: InviteUserParams) -> Result<Value, AppError> {
        validate_room_id(&params.room_id)?;
        validate_identifier(&params.user_id, "user ID")?;
        let user_id = OwnedUserId::try_from(params.user_id.as_str())
            .map_err(|_| AppError::InvalidParams("Invalid Matrix user ID".to_owned()))?;
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        if active
            .client
            .user_id()
            .is_some_and(|current| current.as_str() == user_id.as_str())
        {
            return Err(AppError::InvalidParams(
                "You cannot invite yourself to a room".to_owned(),
            ));
        }
        let room_id = RoomId::parse(&params.room_id)
            .map_err(|_| AppError::InvalidParams("Invalid room ID".to_owned()))?;
        let room = active
            .client
            .get_room(&room_id)
            .ok_or_else(|| AppError::Room("Room is not available".to_owned()))?;
        if room.state() != RoomState::Joined {
            return Err(AppError::Room(
                "Users can only be invited to a joined room".to_owned(),
            ));
        }
        room.invite_user_by_id(&user_id)
            .await
            .map_err(matrix_error("Could not invite the user"))?;
        active.dirty_rooms = true;
        Ok(json!({
            "invited": true,
            "roomId": room_id.to_string(),
            "userId": user_id.to_string()
        }))
    }

    async fn accept_invite(&self, params: RoomParams) -> Result<Value, AppError> {
        validate_room_id(&params.room_id)?;
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        let room_id = RoomId::parse(&params.room_id)
            .map_err(|_| AppError::InvalidParams("Invalid room ID".to_owned()))?;
        let room = active
            .client
            .get_room(&room_id)
            .ok_or_else(|| AppError::Room("Room is not available".to_owned()))?;
        if room.state() != RoomState::Invited {
            return Err(AppError::Room("Room is not an invitation".to_owned()));
        }
        room.join()
            .await
            .map_err(matrix_error("Could not accept the invitation"))?;
        active.dirty_rooms = true;
        Ok(json!({
            "roomId": room_id.to_string(),
            "joined": true
        }))
    }

    async fn decline_invite(&self, params: RoomParams) -> Result<Value, AppError> {
        validate_room_id(&params.room_id)?;
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        let room_id = RoomId::parse(&params.room_id)
            .map_err(|_| AppError::InvalidParams("Invalid room ID".to_owned()))?;
        let room = active
            .client
            .get_room(&room_id)
            .ok_or_else(|| AppError::Room("Room is not available".to_owned()))?;
        if room.state() != RoomState::Invited {
            return Err(AppError::Room("Room is not an invitation".to_owned()));
        }
        room.leave()
            .await
            .map_err(matrix_error("Could not decline the invitation"))?;
        active.dirty_rooms = true;
        Ok(json!({
            "roomId": room_id.to_string(),
            "declined": true
        }))
    }

    async fn create_dm(&self, params: CreateDmParams) -> Result<Value, AppError> {
        validate_identifier(&params.user_id, "user ID")?;
        let user_id = OwnedUserId::try_from(params.user_id.as_str())
            .map_err(|_| AppError::InvalidParams("Invalid Matrix user ID".to_owned()))?;
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        if let Some(existing) = active.client.get_dm_room(&user_id) {
            return Ok(json!({
                "roomId": existing.room_id().to_string(),
                "created": false
            }));
        }
        let room = active
            .client
            .create_dm(&user_id)
            .await
            .map_err(matrix_error("Could not start the direct message"))?;
        active.dirty_rooms = true;
        Ok(json!({
            "roomId": room.room_id().to_string(),
            "created": true
        }))
    }

    async fn security_status(&self) -> Result<Value, AppError> {
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        let status = build_security_status(active).await?;
        active.dirty_security = false;
        serde_json::to_value(status).map_err(json_error)
    }

    async fn security_recover(&self, params: RecoverParams) -> Result<Value, AppError> {
        let key = params.recovery_key.trim();
        if key.is_empty() || key.len() > 512 || key.chars().any(|c| c == '\n' || c == '\r') {
            return Err(AppError::InvalidParams(
                "Recovery key is empty or invalid".to_owned(),
            ));
        }
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        active
            .client
            .encryption()
            .recovery()
            .recover_and_fix_backup(key)
            .await
            .map_err(matrix_error(
                "Could not restore encryption from the recovery key",
            ))?;
        active
            .client
            .encryption()
            .wait_for_e2ee_initialization_tasks()
            .await;
        let status = build_security_status(active).await?;
        active.dirty_security = true;
        serde_json::to_value(status).map_err(json_error)
    }

    async fn security_enable_recovery(&self) -> Result<Value, AppError> {
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        let recovery_key = active
            .client
            .encryption()
            .recovery()
            .enable()
            .wait_for_backups_to_upload()
            .await
            .map_err(matrix_error("Could not enable encryption recovery"))?;
        let status = build_security_status(active).await?;
        active.dirty_security = true;
        Ok(json!({
            "recoveryKey": recovery_key,
            "status": status
        }))
    }

    async fn security_verification_start(&self) -> Result<Value, AppError> {
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        if active
            .verification
            .as_ref()
            .is_some_and(|flow| !is_terminal_verification_state(&flow.state))
        {
            return Err(AppError::Auth(
                "A verification is already in progress".to_owned(),
            ));
        }
        let user_id = active
            .client
            .user_id()
            .ok_or(AppError::NotAuthenticated)?
            .to_owned();
        let mut identity = active
            .client
            .encryption()
            .request_user_identity(&user_id)
            .await
            .map_err(matrix_error("Could not load the encryption identity"))?;
        if identity.is_none() {
            active
                .client
                .encryption()
                .bootstrap_cross_signing_if_needed(None)
                .await
                .map_err(matrix_error("Could not initialize cross-signing"))?;
            identity = active
                .client
                .encryption()
                .request_user_identity(&user_id)
                .await
                .map_err(matrix_error("Could not load the encryption identity"))?;
        }
        let identity = identity.ok_or_else(|| {
            AppError::Auth(
                "Cross-signing identity is unavailable; restore with a recovery key or sign in again"
                    .to_owned(),
            )
        })?;
        let request = identity
            .request_verification_with_methods(vec![VerificationMethod::SasV1])
            .await
            .map_err(matrix_error("Could not start device verification"))?;
        let flow_id = request.flow_id().to_owned();
        active.verification = Some(ActiveVerification::new(flow_id, request, false));
        let status = build_security_status(active).await?;
        active.dirty_security = true;
        serde_json::to_value(status).map_err(json_error)
    }

    async fn security_verification_accept(&self) -> Result<Value, AppError> {
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        advance_verification(active).await?;
        let flow = active
            .verification
            .as_mut()
            .ok_or_else(|| AppError::Auth("No verification request is active".to_owned()))?;
        if flow.incoming && !flow.accepted_request {
            flow.request
                .accept()
                .await
                .map_err(matrix_error("Could not accept verification"))?;
            flow.accepted_request = true;
            flow.message = Some("Verification accepted; waiting for the other device.".to_owned());
        }
        let status = build_security_status(active).await?;
        active.dirty_security = true;
        serde_json::to_value(status).map_err(json_error)
    }

    async fn security_verification_confirm(
        &self,
        params: VerificationConfirmParams,
    ) -> Result<Value, AppError> {
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        advance_verification(active).await?;
        let flow = active
            .verification
            .as_mut()
            .ok_or_else(|| AppError::Auth("No verification is active".to_owned()))?;
        check_flow_id(flow, params.flow_id.as_deref())?;
        let sas = flow
            .sas
            .as_ref()
            .ok_or_else(|| AppError::Auth("Verification is not ready to confirm".to_owned()))?;
        if !matches!(sas.state(), SasState::KeysExchanged { .. }) {
            return Err(AppError::Auth(
                "Verification codes are not ready yet".to_owned(),
            ));
        }
        if params.approve {
            sas.confirm()
                .await
                .map_err(matrix_error("Could not confirm verification"))?;
            flow.message = Some("Confirmed; waiting for the other device.".to_owned());
        } else {
            sas.mismatch()
                .await
                .map_err(matrix_error("Could not reject verification"))?;
            flow.state = "cancelled".to_owned();
            flow.message = Some("Verification rejected: codes did not match.".to_owned());
        }
        let status = build_security_status(active).await?;
        active.dirty_security = true;
        serde_json::to_value(status).map_err(json_error)
    }

    async fn security_verification_cancel(&self) -> Result<Value, AppError> {
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        advance_verification(active).await?;
        let flow = active
            .verification
            .as_mut()
            .ok_or_else(|| AppError::Auth("No verification is active".to_owned()))?;
        if let Some(sas) = &flow.sas {
            sas.cancel()
                .await
                .map_err(matrix_error("Could not cancel verification"))?;
        } else {
            flow.request
                .cancel()
                .await
                .map_err(matrix_error("Could not cancel verification"))?;
        }
        flow.state = "cancelled".to_owned();
        flow.message = Some("Verification cancelled.".to_owned());
        let status = build_security_status(active).await?;
        active.dirty_security = true;
        serde_json::to_value(status).map_err(json_error)
    }

    async fn security_verification_reset(&self) -> Result<Value, AppError> {
        let mut inner = self.inner.lock().await;
        let active = inner.active_mut()?;
        active.verification = None;
        let status = build_security_status(active).await?;
        active.dirty_security = true;
        serde_json::to_value(status).map_err(json_error)
    }

    async fn fetch_avatar(&self, params: AvatarParams) -> Result<Value, AppError> {
        let mxc = params.mxc_url.trim();
        if !mxc.starts_with("mxc://")
            || mxc.len() > 512
            || mxc.chars().any(|c| c.is_control() || c.is_whitespace())
        {
            return Err(AppError::InvalidParams("Invalid avatar MXC URI".to_owned()));
        }
        let mxc = OwnedMxcUri::from(mxc);
        let (client, avatars_dir) = {
            let inner = self.inner.lock().await;
            let active = inner.active()?;
            (active.client.clone(), inner.data_dir.join("avatars"))
        };
        fs::create_dir_all(&avatars_dir).map_err(io_error)?;
        vault::set_directory_permissions(&avatars_dir).map_err(vault_error)?;
        let mut hasher = DefaultHasher::new();
        mxc.as_str().hash(&mut hasher);
        let path = avatars_dir.join(format!("{:016x}.png", hasher.finish()));
        if !path.is_file() {
            let bytes = fetch_avatar_bytes(&client, mxc).await?;
            let png = reencode_avatar(&bytes)?;
            let temporary =
                avatars_dir.join(format!(".avatar-{}-{}.tmp", std::process::id(), now_ms()));
            fs::write(&temporary, png).map_err(io_error)?;
            vault::set_file_permissions(&temporary).map_err(vault_error)?;
            fs::rename(&temporary, &path).map_err(io_error)?;
        }
        Ok(json!({ "path": path.to_string_lossy() }))
    }
}

impl Inner {
    fn account_dir(&self) -> PathBuf {
        self.data_dir.join("account")
    }

    fn cache_dir(&self) -> PathBuf {
        self.data_dir.join("cache")
    }

    fn metadata_path(&self) -> PathBuf {
        self.account_dir().join("account.json")
    }

    fn metadata(&self) -> Result<Option<AccountMetadata>, AppError> {
        let path = self.metadata_path();
        match fs::read(&path) {
            Ok(bytes) => {
                let metadata: AccountMetadata = serde_json::from_slice(&bytes)
                    .map_err(|_| AppError::Vault("Account metadata is invalid".to_owned()))?;
                if metadata.version != ACCOUNT_METADATA_VERSION {
                    return Err(AppError::Vault(
                        "Unsupported account metadata version".to_owned(),
                    ));
                }
                Ok(Some(metadata))
            }
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(None),
            Err(error) => Err(io_error(error)),
        }
    }

    fn status(&self) -> SessionStatus {
        if let Some(active) = &self.session {
            return SessionStatus {
                configured: true,
                locked: false,
                authenticated: true,
                user_id: Some(active.metadata.user_id.clone()),
                device_id: Some(active.metadata.device_id.clone()),
                homeserver: Some(active.metadata.homeserver.clone()),
                connection: connection_name(&active.connection),
            };
        }
        match self.metadata() {
            Ok(Some(metadata)) => SessionStatus::locked(&metadata),
            _ => SessionStatus::unconfigured(),
        }
    }

    fn active(&self) -> Result<&ActiveSession, AppError> {
        self.session.as_ref().ok_or_else(|| {
            if self.metadata().ok().flatten().is_some() {
                AppError::Locked
            } else {
                AppError::NotAuthenticated
            }
        })
    }

    fn active_mut(&mut self) -> Result<&mut ActiveSession, AppError> {
        if self.session.is_none() {
            return Err(if self.metadata().ok().flatten().is_some() {
                AppError::Locked
            } else {
                AppError::NotAuthenticated
            });
        }
        Ok(self.session.as_mut().expect("checked above"))
    }

    async fn restore_saved_session(
        &mut self,
        handle: &Arc<Mutex<Inner>>,
        emitter: &EventEmitter,
        wake: &Arc<Notify>,
    ) -> Result<(), AppError> {
        if self.pending_oauth.is_some() || self.pending_sso.is_some() {
            return Err(AppError::Auth(
                "A browser sign-in is already in progress".to_owned(),
            ));
        }
        let metadata = self.metadata()?.ok_or(AppError::NotConfigured)?;
        let data_dir = self.data_dir.clone();
        let account_dir = self.account_dir();
        let cache_dir = self.cache_dir();
        let material = vault::load_material(&data_dir)
            .map_err(vault_error)?
            .ok_or(AppError::Locked)?;
        let blob = vault::load_file(&account_dir.join("session.vault")).map_err(vault_error)?;
        let plaintext = vault::decrypt(&material, &blob).map_err(vault_error)?;
        let value: Value = serde_json::from_slice(&plaintext)
            .map_err(|_| AppError::Vault("Saved session is invalid".to_owned()))?;
        let is_oauth = value.get("client_id").is_some();
        let client = build_client(
            ClientTarget::Homeserver(&metadata.homeserver),
            &account_dir,
            &cache_dir,
            &material.store_key,
        )
        .await?;
        if is_oauth {
            let session: OAuthSession = serde_json::from_slice(&plaintext)
                .map_err(|_| AppError::Vault("Saved OAuth session is invalid".to_owned()))?;
            if session.user.meta.user_id.as_str() != metadata.user_id
                || session.user.meta.device_id.as_str() != metadata.device_id
            {
                return Err(AppError::Vault(
                    "Saved session does not match the configured account".to_owned(),
                ));
            }
            client
                .oauth()
                .restore_session(session, RoomLoadSettings::default())
                .await
                .map_err(matrix_error("Could not restore the Matrix OAuth session"))?;
            self.install_session(
                handle,
                emitter,
                wake,
                client,
                metadata,
                AuthKind::OAuth,
                material,
                &account_dir,
            );
        } else {
            let session: MatrixSession = serde_json::from_slice(&plaintext)
                .map_err(|_| AppError::Vault("Saved session is invalid".to_owned()))?;
            if session.meta.user_id.as_str() != metadata.user_id
                || session.meta.device_id.as_str() != metadata.device_id
            {
                return Err(AppError::Vault(
                    "Saved session does not match the configured account".to_owned(),
                ));
            }
            let auth_kind = if metadata.auth_kind == "sso" {
                AuthKind::Sso
            } else {
                AuthKind::Matrix
            };
            client
                .restore_session(session)
                .await
                .map_err(matrix_error("Could not restore the Matrix session"))?;
            self.install_session(
                handle,
                emitter,
                wake,
                client,
                metadata,
                auth_kind,
                material,
                &account_dir,
            );
        }
        Ok(())
    }

    #[allow(clippy::too_many_arguments)]
    fn install_session(
        &mut self,
        handle: &Arc<Mutex<Inner>>,
        emitter: &EventEmitter,
        wake: &Arc<Notify>,
        client: Client,
        metadata: AccountMetadata,
        auth_kind: AuthKind,
        material: VaultMaterial,
        account_dir: &Path,
    ) {
        if let Some(mut previous) = self.session.take() {
            previous.stop_tasks();
        }
        let connection = Arc::new(AtomicU8::new(CONNECTION_CONNECTING));
        let incoming_verifications = Arc::new(std::sync::Mutex::new(Vec::new()));
        register_verification_listener(
            &client,
            metadata.user_id.clone(),
            incoming_verifications.clone(),
        );
        let pending_uploads = Arc::new(Mutex::new(HashMap::new()));
        client.send_queue().enable_upload_progress(true);
        let tasks = vec![
            spawn_sync_task(client.clone(), connection.clone()),
            spawn_token_persistence_task(
                client.clone(),
                account_dir.to_path_buf(),
                metadata.clone(),
                auth_kind,
                material,
            ),
            spawn_event_pump(
                handle.clone(),
                emitter.clone(),
                wake.clone(),
                client.clone(),
            ),
            spawn_attachment_task(
                client.clone(),
                pending_uploads.clone(),
                emitter.clone(),
                handle.clone(),
                wake.clone(),
            ),
        ];
        self.session = Some(ActiveSession {
            client,
            metadata,
            connection,
            tasks,
            open_timelines: HashMap::new(),
            incoming_verifications,
            verification: None,
            account_avatar_url: None,
            avatar_lookup_done: false,
            live_observers: HashMap::new(),
            location_lines: HashMap::new(),
            pending_uploads,
            read_markers_ms: HashMap::new(),
            dirty_rooms: true,
            dirty_timelines: HashSet::new(),
            dirty_security: true,
        });
        wake.notify_one();
    }
}

impl ActiveSession {
    fn stop_tasks(&mut self) {
        for task in self.tasks.drain(..) {
            task.abort();
        }
        self.open_timelines.clear();
        self.dirty_timelines.clear();
        self.read_markers_ms.clear();
    }

    fn mark_room_dirty(&mut self, room_id: &str) {
        if self.open_timelines.contains_key(room_id) {
            self.dirty_timelines.insert(room_id.to_owned());
        }
    }
}

impl ActiveVerification {
    fn new(flow_id: String, request: VerificationRequest, incoming: bool) -> Self {
        Self {
            flow_id,
            incoming,
            accepted_request: !incoming,
            accepted_sas: false,
            request,
            sas: None,
            state: if incoming { "requested" } else { "starting" }.to_owned(),
            message: Some(if incoming {
                "Another device wants to verify this session.".to_owned()
            } else {
                "Waiting for another Matrix device to respond.".to_owned()
            }),
            other_device_id: None,
            emojis: Vec::new(),
            formatted_emojis: None,
            decimals: None,
            can_accept: incoming,
            can_confirm: false,
        }
    }

    fn to_dto(&self) -> VerificationFlow {
        VerificationFlow {
            flow_id: self.flow_id.clone(),
            state: self.state.clone(),
            incoming: self.incoming,
            emojis: self.emojis.clone(),
            formatted_emojis: self.formatted_emojis.clone(),
            decimals: self.decimals.clone(),
            message: self.message.clone(),
            other_device_id: self.other_device_id.clone(),
            can_accept: self.can_accept,
            can_confirm: self.can_confirm,
        }
    }
}

fn is_terminal_verification_state(state: &str) -> bool {
    matches!(state, "done" | "cancelled")
}

fn check_flow_id(flow: &ActiveVerification, flow_id: Option<&str>) -> Result<(), AppError> {
    if flow_id.is_some_and(|provided| provided != flow.flow_id) {
        return Err(AppError::Auth(
            "The verification request changed; refresh security status".to_owned(),
        ));
    }
    Ok(())
}

fn register_verification_listener(
    client: &Client,
    own_user_id: String,
    incoming: Arc<std::sync::Mutex<Vec<IncomingVerification>>>,
) {
    client.add_event_handler(
        move |event: ToDeviceEvent<ToDeviceKeyVerificationRequestEventContent>| {
            let incoming = incoming.clone();
            let own_user_id = own_user_id.clone();
            async move {
                if event.sender.as_str() != own_user_id {
                    return;
                }
                let flow_id = event.content.transaction_id.to_string();
                if let Ok(mut guard) = incoming.lock()
                    && !guard.iter().any(|item| item.flow_id == flow_id)
                {
                    guard.push(IncomingVerification {
                        user_id: event.sender.to_string(),
                        flow_id,
                    });
                }
            }
        },
    );
}

async fn advance_verification(active: &mut ActiveSession) -> Result<(), AppError> {
    let client = active.client.clone();
    if active.verification.is_none() {
        let next = active
            .incoming_verifications
            .lock()
            .ok()
            .and_then(|mut guard| guard.pop());
        if let Some(candidate) = next
            && let Ok(user_id) = OwnedUserId::try_from(candidate.user_id.as_str())
            && let Some(request) = client
                .encryption()
                .get_verification_request(&user_id, &candidate.flow_id)
                .await
        {
            active.verification = Some(ActiveVerification::new(candidate.flow_id, request, true));
        }
    }

    let Some(flow) = active.verification.as_mut() else {
        return Ok(());
    };
    flow.can_accept = false;
    flow.can_confirm = false;

    if flow.sas.is_none() {
        match flow.request.state() {
            VerificationRequestState::Created { .. } => {
                flow.state = "requested".to_owned();
                flow.message = Some("Waiting for another Matrix device to respond.".to_owned());
            }
            VerificationRequestState::Requested {
                other_device_data, ..
            } => {
                flow.other_device_id = Some(other_device_data.device_id().to_string());
                flow.state = "requested".to_owned();
                if flow.incoming && !flow.accepted_request {
                    flow.can_accept = true;
                    flow.message = Some("Another device wants to verify this session.".to_owned());
                } else {
                    flow.message = Some("Waiting for the other device to accept.".to_owned());
                }
            }
            VerificationRequestState::Ready {
                other_device_data, ..
            } => {
                flow.other_device_id = Some(other_device_data.device_id().to_string());
                if flow.incoming {
                    flow.state = "ready".to_owned();
                    flow.message =
                        Some("Waiting for the other device to start SAS verification.".to_owned());
                } else if let Some(sas) = flow
                    .request
                    .start_sas()
                    .await
                    .map_err(matrix_error("Could not start SAS verification"))?
                {
                    flow.sas = Some(sas);
                    flow.state = "accepted".to_owned();
                    flow.message = Some("Waiting for the other device to accept.".to_owned());
                } else {
                    flow.state = "cancelled".to_owned();
                    flow.message =
                        Some("The other device does not support SAS verification.".to_owned());
                }
            }
            VerificationRequestState::Transitioned { verification } => {
                if let Some(sas) = verification.sas() {
                    if flow.incoming && !flow.accepted_sas {
                        sas.accept()
                            .await
                            .map_err(matrix_error("Could not accept SAS verification"))?;
                        flow.accepted_sas = true;
                    }
                    flow.sas = Some(sas);
                    flow.state = "accepted".to_owned();
                    flow.message = Some("Waiting for verification keys.".to_owned());
                }
            }
            VerificationRequestState::Done => {
                flow.state = "done".to_owned();
                flow.message = Some("Device verified.".to_owned());
                flow.sas = None;
            }
            VerificationRequestState::Cancelled(info) => {
                flow.state = "cancelled".to_owned();
                flow.message = Some(format!("Verification cancelled: {}", info.reason()));
                flow.sas = None;
            }
        }
    }

    if let Some(sas) = flow.sas.clone() {
        if flow.other_device_id.is_none() {
            flow.other_device_id = Some(sas.other_device().device_id().to_string());
        }
        match sas.state() {
            SasState::Created { .. } => {
                flow.state = "requested".to_owned();
                flow.message = Some("Waiting for the other device to accept.".to_owned());
            }
            SasState::Started { .. } => {
                flow.state = "started".to_owned();
                flow.message = Some("SAS verification is starting.".to_owned());
            }
            SasState::Accepted { .. } => {
                flow.state = "accepted".to_owned();
                flow.message = Some("Exchanging verification keys.".to_owned());
            }
            SasState::KeysExchanged { emojis, decimals } => {
                flow.state = "keysExchanged".to_owned();
                flow.decimals = Some(vec![decimals.0, decimals.1, decimals.2]);
                flow.can_confirm = true;
                if let Some(emojis) = emojis {
                    flow.emojis = emojis
                        .emojis
                        .iter()
                        .map(|emoji| EmojiItem {
                            symbol: emoji.symbol.to_owned(),
                            description: emoji.description.to_owned(),
                        })
                        .collect();
                    flow.formatted_emojis = Some(format_emojis(emojis.emojis.clone()));
                } else {
                    flow.emojis.clear();
                    flow.formatted_emojis = None;
                }
                flow.message = Some(
                    "Compare the emojis or numbers with the other device, then confirm.".to_owned(),
                );
            }
            SasState::Confirmed => {
                flow.state = "confirmed".to_owned();
                flow.message = Some("Confirmed; waiting for the other device.".to_owned());
            }
            SasState::Done { .. } => {
                flow.state = "done".to_owned();
                flow.message = Some("Device verified.".to_owned());
                flow.sas = None;
            }
            SasState::Cancelled(info) => {
                flow.state = "cancelled".to_owned();
                flow.message = Some(format!("Verification cancelled: {}", info.reason()));
                flow.sas = None;
            }
        }
    }
    Ok(())
}

async fn build_security_status(active: &mut ActiveSession) -> Result<SecurityStatus, AppError> {
    advance_verification(active).await?;
    if !active.avatar_lookup_done {
        active.avatar_lookup_done = true;
        if let Ok(Some(url)) = active.client.account().get_avatar_url().await {
            active.account_avatar_url = Some(url.to_string());
        }
    }
    let encryption = active.client.encryption();
    let verification_state = match encryption.verification_state().get() {
        VerificationState::Verified => "verified",
        VerificationState::Unverified => "unverified",
        VerificationState::Unknown => "unknown",
    };
    let recovery_state = match encryption.recovery().state() {
        RecoveryState::Enabled => "enabled",
        RecoveryState::Disabled => "disabled",
        RecoveryState::Incomplete => "incomplete",
        RecoveryState::Unknown => "unknown",
    };
    let cross_signing = encryption.cross_signing_status().await;
    Ok(SecurityStatus {
        verification_state: verification_state.to_owned(),
        recovery_state: recovery_state.to_owned(),
        cross_signing_ready: cross_signing
            .as_ref()
            .is_some_and(|status| status.is_complete()),
        master_key: cross_signing
            .as_ref()
            .is_some_and(|status| status.has_master),
        self_signing_key: cross_signing
            .as_ref()
            .is_some_and(|status| status.has_self_signing),
        user_signing_key: cross_signing
            .as_ref()
            .is_some_and(|status| status.has_user_signing),
        user_id: active.client.user_id().map(ToString::to_string),
        device_id: active.client.device_id().map(ToString::to_string),
        avatar_url: active.account_avatar_url.clone(),
        flow: active.verification.as_ref().map(ActiveVerification::to_dto),
    })
}

impl Drop for ActiveSession {
    fn drop(&mut self) {
        self.stop_tasks();
    }
}

enum ClientTarget<'a> {
    ServerOrUrl(&'a str),
    Homeserver(&'a str),
}

async fn build_client(
    target: ClientTarget<'_>,
    account_dir: &Path,
    cache_dir: &Path,
    store_key: &[u8; 32],
) -> Result<Client, AppError> {
    fs::create_dir_all(account_dir).map_err(io_error)?;
    fs::create_dir_all(cache_dir).map_err(io_error)?;
    vault::set_directory_permissions(account_dir).map_err(vault_error)?;
    vault::set_directory_permissions(cache_dir).map_err(vault_error)?;
    let store = SqliteStoreConfig::new(account_dir).key(Some(store_key.as_slice()));
    let mut builder = match target {
        ClientTarget::ServerOrUrl(server) => {
            Client::builder().server_name_or_homeserver_url(server)
        }
        ClientTarget::Homeserver(url) => Client::builder().homeserver_url(url),
    };
    builder = builder
        .sqlite_store_with_config_and_cache_path(store, Some(cache_dir))
        .handle_refresh_tokens()
        .with_encryption_settings(EncryptionSettings {
            auto_enable_cross_signing: true,
            backup_download_strategy: BackupDownloadStrategy::OneShot,
            auto_enable_backups: false,
        })
        .user_agent(concat!("TAKX-Matrix/", env!("CARGO_PKG_VERSION")));
    builder
        .build()
        .await
        .map_err(matrix_error("Could not initialize the Matrix client"))
}

async fn perform_password_login(
    server: &str,
    username: &str,
    password: &str,
    account_dir: &Path,
    cache_dir: &Path,
    store_key: &[u8; 32],
) -> Result<(Client, AccountMetadata, MatrixSession), AppError> {
    let client = build_client(
        ClientTarget::ServerOrUrl(server),
        account_dir,
        cache_dir,
        store_key,
    )
    .await?;
    client
        .matrix_auth()
        .login_username(username, password)
        .request_refresh_token()
        .initial_device_display_name("TAKX Matrix")
        .send()
        .await
        .map_err(|error| {
            AppError::Auth(format!(
                "Sign-in failed: {}",
                sanitize_error(&error.to_string())
            ))
        })?;
    let session = client
        .matrix_auth()
        .session()
        .ok_or_else(|| AppError::Auth("Homeserver did not return a session".to_owned()))?;
    let metadata = AccountMetadata {
        version: ACCOUNT_METADATA_VERSION,
        auth_kind: AuthKind::Matrix.as_str().to_owned(),
        homeserver: client.homeserver().to_string(),
        user_id: session.meta.user_id.to_string(),
        device_id: session.meta.device_id.to_string(),
        created_at_ms: now_ms(),
    };
    Ok((client, metadata, session))
}

async fn perform_oauth_start(
    server: &str,
    homeserver: Option<&str>,
    redirect_uri: Url,
    account_dir: &Path,
    cache_dir: &Path,
    material: VaultMaterial,
) -> Result<(PendingOAuth, String), AppError> {
    let target = match homeserver {
        Some(url) => ClientTarget::Homeserver(url),
        None => ClientTarget::ServerOrUrl(server),
    };
    let client = build_client(target, account_dir, cache_dir, &material.store_key).await?;
    let client_uri = Url::parse(CLIENT_URI)
        .map_err(|_| AppError::Auth("OAuth client URI is invalid".to_owned()))?;
    let metadata = Raw::new(&ClientMetadata::new(
        ApplicationType::Native,
        vec![OAuthGrantType::AuthorizationCode {
            redirect_uris: vec![redirect_uri.clone()],
        }],
        Localized::new(client_uri, std::iter::empty()),
    ))
    .map_err(json_error)?;
    let auth_data = client
        .oauth()
        .login(redirect_uri.clone(), None, Some(metadata.into()), None)
        .build()
        .await
        .map_err(|error| {
            AppError::Auth(format!(
                "Could not start OAuth sign-in: {}",
                sanitize_error(&error.to_string())
            ))
        })?;
    let flow_id = random_flow_id();
    Ok((
        PendingOAuth {
            flow_id,
            client,
            state: auth_data.state,
            redirect_uri,
            material,
        },
        auth_data.url.to_string(),
    ))
}

async fn abort_pending_oauth(inner: &Inner, pending: PendingOAuth) {
    let _ = pending.client.oauth().abort_login(&pending.state).await;
    cleanup_account_dirs(&inner.data_dir);
    vault::clear_material(&inner.data_dir);
}

async fn perform_sso_start(
    server: &str,
    homeserver: Option<&str>,
    redirect_uri: Url,
    account_dir: &Path,
    cache_dir: &Path,
    material: VaultMaterial,
) -> Result<(PendingSso, String), AppError> {
    use matrix_sdk::ruma::api::client::session::get_login_types::v3::LoginType;

    let target = match homeserver {
        Some(url) => ClientTarget::Homeserver(url),
        None => ClientTarget::ServerOrUrl(server),
    };
    let client = build_client(target, account_dir, cache_dir, &material.store_key).await?;
    let login_types = client
        .matrix_auth()
        .get_login_types()
        .await
        .map_err(|error| {
            AppError::Auth(format!(
                "Could not query sign-in methods: {}",
                sanitize_error(&error.to_string())
            ))
        })?;
    if !login_types
        .flows
        .iter()
        .any(|flow| matches!(flow, LoginType::Sso(_)))
    {
        return Err(AppError::Auth(
            "This homeserver does not advertise legacy SSO sign-in".to_owned(),
        ));
    }
    let url = client
        .matrix_auth()
        .get_sso_login_url(redirect_uri.as_str(), None)
        .await
        .map_err(|error| {
            AppError::Auth(format!(
                "Could not start SSO sign-in: {}",
                sanitize_error(&error.to_string())
            ))
        })?;
    let flow_id = random_flow_id();
    Ok((
        PendingSso {
            flow_id,
            client,
            redirect_uri,
            material,
        },
        url,
    ))
}

async fn abort_pending_sso(inner: &Inner, _pending: PendingSso) {
    cleanup_account_dirs(&inner.data_dir);
    vault::clear_material(&inner.data_dir);
}

fn validate_callback_url(callback_url: &str, redirect_uri: &Url) -> Result<Url, AppError> {
    let callback = Url::parse(callback_url)
        .map_err(|_| AppError::InvalidParams("Invalid sign-in callback URL".to_owned()))?;
    if callback.scheme() != redirect_uri.scheme()
        || callback.host_str() != redirect_uri.host_str()
        || callback.port() != redirect_uri.port()
        || callback.path() != redirect_uri.path()
        || callback.username() != ""
        || callback.password().is_some()
    {
        return Err(AppError::InvalidParams(
            "Sign-in callback does not match the redirect".to_owned(),
        ));
    }
    Ok(callback)
}

fn persist_account(
    data_dir: &Path,
    account_dir: &Path,
    metadata: &AccountMetadata,
    session: &MatrixSession,
    material: &VaultMaterial,
) -> Result<(), AppError> {
    let plaintext = serde_json::to_vec(session).map_err(json_error)?;
    persist_plaintext_session(data_dir, account_dir, metadata, &plaintext, material)
}

fn persist_oauth_account(
    data_dir: &Path,
    account_dir: &Path,
    metadata: &AccountMetadata,
    session: &OAuthSession,
    material: &VaultMaterial,
) -> Result<(), AppError> {
    let plaintext = serde_json::to_vec(session).map_err(json_error)?;
    persist_plaintext_session(data_dir, account_dir, metadata, &plaintext, material)
}

fn persist_plaintext_session(
    data_dir: &Path,
    account_dir: &Path,
    metadata: &AccountMetadata,
    plaintext: &[u8],
    material: &VaultMaterial,
) -> Result<(), AppError> {
    write_metadata(account_dir, metadata)?;
    save_session_vault(account_dir, plaintext, material)?;
    vault::store_material(data_dir, material).map_err(vault_error)?;
    Ok(())
}

fn save_session_vault(
    account_dir: &Path,
    plaintext: &[u8],
    material: &VaultMaterial,
) -> Result<(), AppError> {
    let blob = vault::encrypt(material, plaintext).map_err(vault_error)?;
    vault::save_file(&account_dir.join("session.vault"), &blob).map_err(vault_error)?;
    Ok(())
}

fn write_metadata(account_dir: &Path, metadata: &AccountMetadata) -> Result<(), AppError> {
    fs::create_dir_all(account_dir).map_err(io_error)?;
    vault::set_directory_permissions(account_dir).map_err(vault_error)?;
    let path = account_dir.join("account.json");
    let temporary = account_dir.join(format!(".account-{}.tmp", std::process::id()));
    let bytes = serde_json::to_vec(metadata).map_err(json_error)?;
    fs::write(&temporary, bytes).map_err(io_error)?;
    vault::set_file_permissions(&temporary).map_err(vault_error)?;
    #[cfg(windows)]
    if path.exists() {
        fs::remove_file(&path).map_err(io_error)?;
    }
    fs::rename(&temporary, &path).map_err(io_error)?;
    Ok(())
}

fn spawn_sync_task(client: Client, connection: Arc<AtomicU8>) -> JoinHandle<()> {
    tokio::spawn(async move {
        loop {
            connection.store(CONNECTION_CONNECTING, Ordering::Relaxed);
            let state = connection.clone();
            let result = client
                .sync_with_callback(SyncSettings::default(), move |_| {
                    state.store(CONNECTION_ONLINE, Ordering::Relaxed);
                    async { LoopCtrl::Continue }
                })
                .await;
            if result.is_err() {
                connection.store(CONNECTION_ERROR, Ordering::Relaxed);
            } else {
                connection.store(CONNECTION_OFFLINE, Ordering::Relaxed);
            }
            tokio::time::sleep(Duration::from_secs(5)).await;
        }
    })
}

fn spawn_event_pump(
    inner: Arc<Mutex<Inner>>,
    emitter: EventEmitter,
    wake: Arc<Notify>,
    client: Client,
) -> JoinHandle<()> {
    tokio::spawn(async move {
        let mut room_updates = client.subscribe_to_all_room_updates();
        let mut last_status: Option<Value> = None;
        let mut last_rooms: Option<Value> = None;
        let mut last_security: Option<Value> = None;
        let mut last_shares: Option<Value> = None;
        let mut last_timelines: HashMap<String, Value> = HashMap::new();
        let mut last_security_check = Instant::now();
        let mut last_live_check = Instant::now();
        loop {
            tokio::select! {
                update = room_updates.recv() => {
                    match update {
                        Ok(updates) => {
                            let mut guard = inner.lock().await;
                            if let Some(active) = guard.session.as_mut() {
                                active.dirty_rooms = true;
                                active.dirty_security = true;
                                for room_id in updates.iter_all_room_ids() {
                                    active.mark_room_dirty(room_id.as_str());
                                }
                            }
                        }
                        Err(broadcast::error::RecvError::Lagged(_)) => {
                            let mut guard = inner.lock().await;
                            if let Some(active) = guard.session.as_mut() {
                                active.dirty_rooms = true;
                                active.dirty_security = true;
                                let open_ids: Vec<String> =
                                    active.open_timelines.keys().cloned().collect();
                                active.dirty_timelines.extend(open_ids);
                            }
                        }
                        Err(broadcast::error::RecvError::Closed) => break,
                    }
                }
                _ = wake.notified() => {}
                _ = tokio::time::sleep(Duration::from_millis(250)) => {}
            }

            let mut emits: Vec<(&'static str, Value)> = Vec::new();
            {
                let mut guard = inner.lock().await;
                let status = guard.status();
                let status_changed = match serde_json::to_value(&status) {
                    Ok(value) => {
                        let changed = last_status.as_ref() != Some(&value);
                        if changed {
                            emits.push(("event.status", json!({ "status": value.clone() })));
                            last_status = Some(value);
                        }
                        changed
                    }
                    Err(_) => false,
                };
                match guard.session.as_mut() {
                    None => {
                        last_timelines.clear();
                        let empty_rooms = json!({ "connection": "offline", "rooms": [] });
                        if last_rooms.as_ref() != Some(&empty_rooms) {
                            emits.push(("event.rooms", empty_rooms.clone()));
                            last_rooms = Some(empty_rooms);
                        }
                        if last_security.as_ref() != Some(&Value::Null) {
                            emits.push(("event.security", json!({ "security": Value::Null })));
                            last_security = Some(Value::Null);
                        }
                        let empty_shares = json!({ "shares": [] });
                        if last_shares.as_ref() != Some(&empty_shares) {
                            emits.push(("event.liveLocations", empty_shares.clone()));
                            last_shares = Some(empty_shares);
                        }
                    }
                    Some(active) => {
                        if status_changed {
                            active.dirty_rooms = true;
                        }
                        if active.dirty_rooms {
                            active.dirty_rooms = false;
                            let rooms =
                                room_summaries(&active.client, &active.read_markers_ms).await;
                            let payload = json!({
                                "connection": connection_name(&active.connection),
                                "rooms": rooms,
                            });
                            if last_rooms.as_ref() != Some(&payload) {
                                emits.push(("event.rooms", payload.clone()));
                                last_rooms = Some(payload);
                            }
                        }
                        if active.dirty_security
                            || last_security_check.elapsed() >= Duration::from_secs(2)
                        {
                            active.dirty_security = false;
                            last_security_check = Instant::now();
                            if let Ok(status) = build_security_status(active).await
                                && let Ok(value) = serde_json::to_value(&status)
                            {
                                let payload = json!({ "security": value });
                                if last_security.as_ref() != Some(&payload) {
                                    emits.push(("event.security", payload.clone()));
                                    last_security = Some(payload);
                                }
                            }
                        }
                        if last_live_check.elapsed() >= Duration::from_secs(4) {
                            last_live_check = Instant::now();
                            let shares = collect_live_locations(active).await;
                            let payload = json!({ "shares": shares });
                            if last_shares.as_ref() != Some(&payload) {
                                emits.push(("event.liveLocations", payload.clone()));
                                last_shares = Some(payload);
                            }
                        }
                        let dirty_timelines: Vec<String> = active.dirty_timelines.drain().collect();
                        let own_user_id = active.client.user_id().map(ToOwned::to_owned);
                        for room_id in dirty_timelines {
                            if let Some(open) = active.open_timelines.get(&room_id)
                                && let Ok(snapshot) =
                                    snapshot_from_timeline(open, own_user_id.as_deref()).await
                                && let Ok(value) = serde_json::to_value(&snapshot)
                            {
                                let payload = json!({ "timeline": value });
                                if last_timelines.get(&room_id) != Some(&payload) {
                                    emits.push(("event.timeline", payload.clone()));
                                    last_timelines.insert(room_id, payload);
                                }
                            } else if !active.open_timelines.contains_key(&room_id) {
                                last_timelines.remove(&room_id);
                            }
                        }
                    }
                }
            }
            for (method, params) in emits {
                emitter.emit(method, params);
            }
        }
    })
}

fn spawn_attachment_task(
    client: Client,
    uploads: Arc<Mutex<HashMap<String, PendingUpload>>>,
    emitter: EventEmitter,
    inner: Arc<Mutex<Inner>>,
    wake: Arc<Notify>,
) -> JoinHandle<()> {
    tokio::spawn(async move {
        let mut updates = client.send_queue().subscribe();
        loop {
            match updates.recv().await {
                Ok(SendQueueUpdate { room_id, update }) => {
                    let room_id_text = room_id.to_string();
                    {
                        let mut guard = inner.lock().await;
                        if let Some(active) = guard.session.as_mut() {
                            active.mark_room_dirty(&room_id_text);
                        }
                    }
                    wake.notify_one();
                    match update {
                        RoomSendQueueUpdate::MediaUpload {
                            related_to,
                            progress,
                            ..
                        } => {
                            if let Some(upload) = find_upload(&uploads, &related_to).await {
                                let total = if progress.total > 0 {
                                    progress.total as u64
                                } else {
                                    upload.total_bytes
                                };
                                let current = (progress.current as u64).min(total);
                                emit_attachment_progress(
                                    &emitter,
                                    &upload.upload_id,
                                    &upload.room_id,
                                    &upload.file_name,
                                    "uploading",
                                    current,
                                    total,
                                    None,
                                );
                            }
                        }
                        RoomSendQueueUpdate::NewLocalEvent(echo) => {
                            if let Some(upload) = find_upload(&uploads, &echo.transaction_id).await
                            {
                                emit_attachment_progress(
                                    &emitter,
                                    &upload.upload_id,
                                    &upload.room_id,
                                    &upload.file_name,
                                    "sending",
                                    upload.total_bytes,
                                    upload.total_bytes,
                                    None,
                                );
                            }
                        }
                        RoomSendQueueUpdate::RetryEvent { transaction_id } => {
                            if let Some(upload) = find_upload(&uploads, &transaction_id).await {
                                emit_attachment_progress(
                                    &emitter,
                                    &upload.upload_id,
                                    &upload.room_id,
                                    &upload.file_name,
                                    "retrying",
                                    0,
                                    upload.total_bytes,
                                    None,
                                );
                            }
                        }
                        RoomSendQueueUpdate::SentEvent { transaction_id, .. } => {
                            if let Some(upload) = take_upload(&uploads, &transaction_id).await {
                                emit_attachment_progress(
                                    &emitter,
                                    &upload.upload_id,
                                    &upload.room_id,
                                    &upload.file_name,
                                    "done",
                                    upload.total_bytes,
                                    upload.total_bytes,
                                    None,
                                );
                            }
                        }
                        RoomSendQueueUpdate::SendError {
                            transaction_id,
                            error,
                            ..
                        } => {
                            if let Some(upload) = take_upload(&uploads, &transaction_id).await {
                                let message = sanitize_error(&error.to_string());
                                emit_attachment_progress(
                                    &emitter,
                                    &upload.upload_id,
                                    &upload.room_id,
                                    &upload.file_name,
                                    "failed",
                                    upload.total_bytes,
                                    upload.total_bytes,
                                    Some(&message),
                                );
                            }
                        }
                        RoomSendQueueUpdate::CancelledLocalEvent { transaction_id } => {
                            if let Some(upload) = take_upload(&uploads, &transaction_id).await {
                                emit_attachment_progress(
                                    &emitter,
                                    &upload.upload_id,
                                    &upload.room_id,
                                    &upload.file_name,
                                    "cancelled",
                                    upload.total_bytes,
                                    upload.total_bytes,
                                    None,
                                );
                            }
                        }
                        _ => {}
                    }
                }
                Err(broadcast::error::RecvError::Lagged(_)) => continue,
                Err(broadcast::error::RecvError::Closed) => break,
            }
        }
    })
}

async fn find_upload(
    uploads: &Mutex<HashMap<String, PendingUpload>>,
    transaction_id: &OwnedTransactionId,
) -> Option<PendingUpload> {
    let guard = uploads.lock().await;
    guard
        .values()
        .find(|upload| upload.transaction_id == *transaction_id)
        .cloned()
}

async fn take_upload(
    uploads: &Mutex<HashMap<String, PendingUpload>>,
    transaction_id: &OwnedTransactionId,
) -> Option<PendingUpload> {
    let mut guard = uploads.lock().await;
    let key = guard
        .iter()
        .find(|(_, upload)| upload.transaction_id == *transaction_id)
        .map(|(key, _)| key.clone())?;
    guard.remove(&key)
}

#[allow(clippy::too_many_arguments)]
fn emit_attachment_progress(
    emitter: &EventEmitter,
    upload_id: &str,
    room_id: &str,
    file_name: &str,
    phase: &str,
    current: u64,
    total: u64,
    message: Option<&str>,
) {
    let percent = if total > 0 {
        ((current.min(total) as f64 / total as f64) * 100.0).round() as u32
    } else if phase == "done" {
        100
    } else {
        0
    };
    let mut params = json!({
        "uploadId": upload_id,
        "roomId": room_id,
        "fileName": file_name,
        "phase": phase,
        "current": current,
        "total": total,
        "percent": percent,
    });
    if let Some(message) = message {
        params["message"] = json!(message);
    }
    emitter.emit("event.attachment", params);
}

async fn collect_live_locations(active: &mut ActiveSession) -> Vec<LiveLocationShare> {
    let rooms = active.client.rooms();
    let joined: Vec<_> = rooms
        .into_iter()
        .filter(|room| room.state() == RoomState::Joined)
        .collect();
    let joined_ids: HashSet<String> = joined
        .iter()
        .map(|room| room.room_id().to_string())
        .collect();
    active
        .live_observers
        .retain(|room_id, _| joined_ids.contains(room_id));
    for room in &joined {
        let room_id = room.room_id().to_string();
        if let std::collections::hash_map::Entry::Vacant(slot) =
            active.live_observers.entry(room_id)
        {
            let observer = room.live_locations_observer().await;
            slot.insert(observer);
        }
    }
    let mut shares = Vec::new();
    for (room_id, observer) in &active.live_observers {
        let Ok(parsed_room_id) = RoomId::parse(room_id) else {
            continue;
        };
        let Some(room) = active.client.get_room(&parsed_room_id) else {
            continue;
        };
        let (current, _stream) = observer.subscribe();
        for share in current.iter() {
            let name = room
                .get_member_no_sync(&share.user_id)
                .await
                .ok()
                .flatten()
                .and_then(|member| member.display_name().map(str::to_owned))
                .filter(|name| !name.trim().is_empty())
                .unwrap_or_else(|| share.user_id.to_string());
            let (geo_uri, fix_ms) = match &share.last_location {
                Some(last) => (
                    Some(last.location.uri.clone()),
                    i64::from(last.ts.0).max(0) as u64,
                ),
                None => (None, 0),
            };
            shares.push(LiveLocationShare {
                user_id: share.user_id.to_string(),
                name,
                start_ms: i64::from(share.beacon_info.ts.0).max(0) as u64,
                timeout_ms: share
                    .beacon_info
                    .timeout
                    .as_millis()
                    .min(u128::from(u64::MAX)) as u64,
                geo_uri,
                fix_ms,
            });
            if shares.len() >= 200 {
                break;
            }
        }
        if shares.len() >= 200 {
            break;
        }
    }
    shares
}

fn spawn_token_persistence_task(
    client: Client,
    account_dir: PathBuf,
    metadata: AccountMetadata,
    auth_kind: AuthKind,
    material: VaultMaterial,
) -> JoinHandle<()> {
    tokio::spawn(async move {
        let mut changes = client.subscribe_to_session_changes();
        while let Ok(SessionChange::TokensRefreshed) = changes.recv().await {
            let plaintext = match auth_kind {
                AuthKind::Matrix | AuthKind::Sso => client
                    .matrix_auth()
                    .session()
                    .and_then(|session| serde_json::to_vec(&session).ok()),
                AuthKind::OAuth => client
                    .oauth()
                    .full_session()
                    .and_then(|session| serde_json::to_vec(&session).ok()),
            };
            let Some(plaintext) = plaintext else {
                continue;
            };
            if let Ok(current) = read_metadata(&account_dir)
                && current.device_id == metadata.device_id
            {
                let _ = save_session_vault(&account_dir, &plaintext, &material);
            }
        }
    })
}

async fn fetch_avatar_bytes(client: &Client, mxc: OwnedMxcUri) -> Result<Vec<u8>, AppError> {
    let thumbnail_request = MediaRequestParameters {
        source: MediaSource::Plain(mxc.clone()),
        format: MediaFormat::Thumbnail(MediaThumbnailSettings::new(uint!(96), uint!(96))),
    };
    let bytes = match client
        .media()
        .get_media_content(&thumbnail_request, true)
        .await
    {
        Ok(bytes) => bytes,
        Err(_) => {
            let file_request = MediaRequestParameters {
                source: MediaSource::Plain(mxc),
                format: MediaFormat::File,
            };
            client
                .media()
                .get_media_content(&file_request, true)
                .await
                .map_err(matrix_error("Could not download the Matrix avatar"))?
        }
    };
    if bytes.is_empty() || bytes.len() > 4 * 1024 * 1024 {
        return Err(AppError::Matrix(
            "Matrix avatar is empty or exceeds the 4 MiB limit".to_owned(),
        ));
    }
    Ok(bytes)
}

fn reencode_avatar(bytes: &[u8]) -> Result<Vec<u8>, AppError> {
    let format = image::guess_format(bytes)
        .map_err(|_| AppError::Matrix("Avatar is not a supported image".to_owned()))?;
    if !matches!(
        format,
        image::ImageFormat::Png | image::ImageFormat::Jpeg | image::ImageFormat::Gif
    ) {
        return Err(AppError::Matrix(
            "Avatar image format is not supported".to_owned(),
        ));
    }
    let mut limits = image::Limits::default();
    limits.max_image_width = Some(1024);
    limits.max_image_height = Some(1024);
    limits.max_alloc = Some(16 * 1024 * 1024);
    let mut reader = image::ImageReader::with_format(Cursor::new(bytes), format);
    reader.limits(limits);
    let decoded = reader
        .decode()
        .map_err(|_| AppError::Matrix("Avatar image could not be decoded safely".to_owned()))?;
    let resized = decoded.resize_to_fill(96, 96, image::imageops::FilterType::Triangle);
    let mut output = Cursor::new(Vec::new());
    resized
        .write_to(&mut output, image::ImageFormat::Png)
        .map_err(|_| AppError::Matrix("Avatar image could not be encoded".to_owned()))?;
    Ok(output.into_inner())
}

async fn room_summaries(
    client: &Client,
    read_markers_ms: &HashMap<String, u64>,
) -> Vec<RoomSummary> {
    let mut rooms = Vec::new();
    for room in client.rooms() {
        let membership = match room.state() {
            RoomState::Joined => "joined",
            RoomState::Invited => "invited",
            _ => continue,
        };
        let display_name = room
            .display_name()
            .await
            .unwrap_or(RoomDisplayName::Empty)
            .to_string();
        let mut avatar_url = room.avatar_url().map(|url| url.to_string());
        if avatar_url.is_none()
            && room.is_dm()
            && let Ok(members) = room.members_no_sync(RoomMemberships::JOIN).await
            && let Some(member) = members
                .iter()
                .find(|member| member.user_id() != room.own_user_id())
        {
            avatar_url = member.avatar_url().map(|url| url.to_string());
        }
        let latest_timestamp_ms = room
            .latest_event_timestamp()
            .map(|timestamp| i64::from(timestamp.0).max(0) as u64);
        let marked_read = latest_timestamp_ms.is_some_and(|latest| {
            read_markers_ms
                .get(room.room_id().as_str())
                .is_some_and(|marker| latest <= *marker)
        });
        rooms.push(RoomSummary {
            room_id: room.room_id().to_string(),
            name: if display_name.is_empty() {
                room.room_id().to_string()
            } else {
                display_name
            },
            avatar_url,
            is_direct: room.is_dm(),
            is_encrypted: room.encryption_state().is_encrypted(),
            membership: membership.to_owned(),
            unread_messages: if marked_read {
                0
            } else {
                room.num_unread_messages()
            },
            unread_notifications: if marked_read {
                0
            } else {
                room.num_unread_notifications()
            },
            latest_timestamp_ms,
        });
    }
    rooms.sort_by(|a, b| {
        b.latest_timestamp_ms
            .cmp(&a.latest_timestamp_ms)
            .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
    });
    rooms.truncate(500);
    rooms
}

async fn build_timeline(
    client: &Client,
    room_id: &str,
    inner: Arc<Mutex<Inner>>,
    wake: Arc<Notify>,
    emitter: EventEmitter,
) -> Result<OpenTimeline, AppError> {
    let room_id = RoomId::parse(room_id)
        .map_err(|_| AppError::InvalidParams("Invalid room ID".to_owned()))?;
    let room = client
        .get_room(&room_id)
        .ok_or_else(|| AppError::Room("Room is not available".to_owned()))?;
    let timeline = room
        .timeline_builder()
        .with_focus(TimelineFocus::Live {
            hide_threaded_events: true,
        })
        .track_read_marker_and_receipts(TimelineReadReceiptTracking::MessageLikeEvents)
        .build()
        .await
        .map_err(matrix_error("Could not open the room timeline"))?;
    let reached_start = timeline
        .paginate_backwards(PAGE_SIZE)
        .await
        .map_err(matrix_error("Could not load room messages"))?;
    let (_, mut changes) = timeline.subscribe().await;
    let watch_room = room_id.to_string();
    let watch_task = tokio::spawn(async move {
        while changes.next().await.is_some() {
            {
                let mut guard = inner.lock().await;
                if let Some(active) = guard.session.as_mut() {
                    active.mark_room_dirty(&watch_room);
                }
            }
            wake.notify_one();
        }
    });
    let (typing_guard, mut typing_updates) = room.subscribe_to_typing_notifications();
    let typing_room = room_id.to_string();
    let typing_task = tokio::spawn(async move {
        let _guard = typing_guard;
        loop {
            match typing_updates.recv().await {
                Ok(user_ids) => {
                    let typing = typing_user_summaries(&room, user_ids).await;
                    emitter.emit(
                        "event.typing",
                        json!({ "roomId": typing_room, "typing": typing }),
                    );
                }
                Err(broadcast::error::RecvError::Lagged(_)) => {}
                Err(broadcast::error::RecvError::Closed) => break,
            }
        }
    });
    Ok(OpenTimeline {
        room_id: room_id.to_string(),
        timeline,
        reached_start,
        watch_task,
        typing_task,
    })
}

async fn typing_user_summaries(room: &Room, user_ids: Vec<OwnedUserId>) -> Vec<TypingUserSummary> {
    let mut typing = Vec::new();
    for user_id in user_ids.into_iter().take(MAX_TYPING_USERS) {
        let name = match room.get_member_no_sync(&user_id).await {
            Ok(Some(member)) => member
                .display_name()
                .map(|name| clean_system_text(name, 100))
                .filter(|name| !name.is_empty() && name != user_id.as_str())
                .unwrap_or_else(|| user_id.to_string()),
            _ => user_id.to_string(),
        };
        typing.push(TypingUserSummary {
            user_id: user_id.to_string(),
            name,
        });
    }
    typing
}

async fn snapshot_from_timeline(
    open: &OpenTimeline,
    own_user_id: Option<&matrix_sdk::ruma::UserId>,
) -> Result<TimelineSnapshot, AppError> {
    let items = open.timeline.items().await;
    let room = open.timeline.room();
    let mut receipt_names: HashMap<OwnedUserId, String> = HashMap::new();
    let mut entries = Vec::new();
    for item in items.iter().rev() {
        let Some(event) = item.as_event() else {
            continue;
        };
        let (kind, body) = describe_content(event.content());
        if kind == "reaction" {
            continue;
        }
        let formatted_body = formatted_html(event.content());
        let sender = event.sender().to_string();
        let sender_name = match event.sender_profile() {
            TimelineDetails::Ready(profile) => profile
                .display_name
                .clone()
                .filter(|name| !name.trim().is_empty())
                .unwrap_or_else(|| sender.clone()),
            _ => sender.clone(),
        };
        let mut body = body;
        if matches!(kind, "text" | "notice" | "emote" | "image" | "video") {
            body = strip_location_line(&body);
        }
        let (file_name, mime_type, media_size, media_available) =
            media_snapshot_fields(event.content());
        let cot_available = kind == "location" && inbound_cot_xml(event).is_some();
        let location = inbound_location(event);
        let send_state = match event.send_state() {
            None => "sent",
            Some(matrix_sdk_ui::timeline::EventSendState::NotSentYet { .. }) => "sending",
            Some(matrix_sdk_ui::timeline::EventSendState::SendingFailed { .. }) => "failed",
            Some(matrix_sdk_ui::timeline::EventSendState::Sent { .. }) => "sent",
        };
        entries.push(TimelineEntry {
            item_id: item.unique_id().0.clone(),
            event_id: event.event_id().map(ToString::to_string),
            sender_id: sender,
            sender_name,
            timestamp_ms: i64::from(event.timestamp().0).max(0) as u64,
            kind: kind.to_owned(),
            body: truncate_chars(&body, MAX_TEXT_CHARS),
            formatted_body,
            own: event.is_own(),
            send_state: send_state.to_owned(),
            file_name,
            mime_type,
            media_size,
            media_available,
            cot_available,
            location_lat: location.map(|value| value.latitude),
            location_lon: location.map(|value| value.longitude),
            location_accuracy: location.map(|value| value.accuracy),
            location_ts: location.map(|value| value.timestamp_ms),
            reactions: reaction_summaries(event, own_user_id),
            read_receipts: receipt_summaries(event, own_user_id, room, &mut receipt_names).await,
        });
        if entries.len() >= MAX_TIMELINE_ENTRIES {
            break;
        }
    }
    entries.reverse();
    Ok(TimelineSnapshot {
        room_id: open.room_id.clone(),
        entries,
        reached_start: open.reached_start,
    })
}

async fn receipt_summaries(
    event: &EventTimelineItem,
    own_user_id: Option<&matrix_sdk::ruma::UserId>,
    room: &Room,
    names: &mut HashMap<OwnedUserId, String>,
) -> Vec<ReceiptSummary> {
    let mut raw: Vec<(OwnedUserId, u64)> = event
        .read_receipts()
        .iter()
        .filter(|(user_id, _)| !own_user_id.is_some_and(|own| own.as_str() == user_id.as_str()))
        .map(|(user_id, receipt)| {
            let timestamp_ms = receipt
                .ts
                .map(|ts| i64::from(ts.0).max(0) as u64)
                .unwrap_or(0);
            (user_id.clone(), timestamp_ms)
        })
        .collect();
    raw.sort_by(|a, b| a.1.cmp(&b.1).then_with(|| a.0.as_str().cmp(b.0.as_str())));
    raw.truncate(MAX_READ_RECEIPTS);
    let mut receipts = Vec::with_capacity(raw.len());
    for (user_id, timestamp_ms) in raw {
        let name = if let Some(name) = names.get(&user_id) {
            name.clone()
        } else {
            let resolved = match room.get_member_no_sync(&user_id).await {
                Ok(Some(member)) => member
                    .display_name()
                    .map(|name| clean_system_text(name, 100))
                    .filter(|name| !name.is_empty() && name != user_id.as_str())
                    .unwrap_or_else(|| user_id.to_string()),
                _ => user_id.to_string(),
            };
            names.insert(user_id.clone(), resolved.clone());
            resolved
        };
        receipts.push(ReceiptSummary {
            user_id: user_id.to_string(),
            name,
            timestamp_ms,
        });
    }
    receipts
}

fn reaction_summaries(
    event: &EventTimelineItem,
    own_user_id: Option<&matrix_sdk::ruma::UserId>,
) -> Vec<ReactionSummary> {
    let mut reactions = Vec::new();
    for (key, by_user) in event.reactions().iter() {
        if key.is_empty() || key.chars().count() > 64 || key.chars().any(char::is_control) {
            continue;
        }
        reactions.push(ReactionSummary {
            key: key.clone(),
            count: u32::try_from(by_user.len()).unwrap_or(u32::MAX),
            own: own_user_id.is_some_and(|user_id| by_user.contains_key(user_id)),
        });
    }
    reactions
}

fn describe_content(content: &TimelineItemContent) -> (&'static str, String) {
    use matrix_sdk_ui::timeline::MsgLikeKind;

    let TimelineItemContent::MsgLike(msg_like) = content else {
        return match content {
            TimelineItemContent::MembershipChange(change) => {
                ("system", describe_membership_change(change))
            }
            TimelineItemContent::ProfileChange(change) => {
                ("system", describe_profile_change(change))
            }
            TimelineItemContent::OtherState(state) => ("system", describe_other_state(state)),
            TimelineItemContent::FailedToParseMessageLike { .. }
            | TimelineItemContent::FailedToParseState { .. } => {
                ("unsupported", "Unsupported Matrix event".to_owned())
            }
            TimelineItemContent::CallInvite => ("system", "Call invite".to_owned()),
            TimelineItemContent::RtcNotification { .. } => {
                ("system", "Call notification".to_owned())
            }
            TimelineItemContent::MsgLike(_) => {
                ("unsupported", "Unsupported Matrix event".to_owned())
            }
        };
    };
    match &msg_like.kind {
        MsgLikeKind::Message(message) => {
            use matrix_sdk::ruma::events::room::message::MessageType;
            let body = message.body().to_owned();
            let kind = match message.msgtype() {
                MessageType::Text(_) => "text",
                MessageType::Notice(_) | MessageType::ServerNotice(_) => "notice",
                MessageType::Emote(_) => "emote",
                MessageType::Image(_) => "image",
                MessageType::File(_) => "file",
                MessageType::Audio(_) => "audio",
                MessageType::Video(_) => "video",
                MessageType::Location(_) => "location",
                _ => "unsupported",
            };
            (kind, body)
        }
        MsgLikeKind::Redacted => ("redacted", "Message was removed".to_owned()),
        MsgLikeKind::UnableToDecrypt(_) => (
            "undecryptable",
            "Encrypted message — waiting for keys".to_owned(),
        ),
        MsgLikeKind::Sticker(_) => (
            "unsupported",
            "Sticker messages are not shown yet".to_owned(),
        ),
        MsgLikeKind::Poll(_) => ("unsupported", "Polls are not shown yet".to_owned()),
        MsgLikeKind::Other(other) => {
            let event_type = other.event_type().to_string();
            if event_type == "m.reaction" {
                ("reaction", String::new())
            } else {
                (
                    "unsupported",
                    format!("Unsupported Matrix event ({event_type})"),
                )
            }
        }
        MsgLikeKind::LiveLocation(state) => (
            "live_location",
            state
                .description()
                .filter(|description| !description.trim().is_empty())
                .unwrap_or("Live location")
                .to_owned(),
        ),
    }
}

fn formatted_html(content: &TimelineItemContent) -> Option<String> {
    use matrix_sdk::ruma::events::room::message::{MessageFormat, MessageType};
    use matrix_sdk_ui::timeline::MsgLikeKind;

    let TimelineItemContent::MsgLike(msg_like) = content else {
        return None;
    };
    let MsgLikeKind::Message(message) = &msg_like.kind else {
        return None;
    };
    let formatted = match message.msgtype() {
        MessageType::Text(content) => content.formatted.as_ref(),
        MessageType::Notice(content) => content.formatted.as_ref(),
        MessageType::Emote(content) => content.formatted.as_ref(),
        MessageType::Image(content) => content.formatted.as_ref(),
        MessageType::File(content) => content.formatted.as_ref(),
        MessageType::Audio(content) => content.formatted.as_ref(),
        MessageType::Video(content) => content.formatted.as_ref(),
        _ => None,
    }?;
    if formatted.format != MessageFormat::Html {
        return None;
    }
    let body = formatted.body.trim();
    if body.is_empty() {
        return None;
    }
    Some(truncate_chars(body, MAX_FORMATTED_HTML_CHARS))
}

fn describe_membership_change(change: &matrix_sdk_ui::timeline::RoomMembershipChange) -> String {
    use matrix_sdk::ruma::events::StateEventContentChange;
    use matrix_sdk_ui::timeline::MembershipChange;

    let user_id = change.user_id().to_string();
    let actor = actor_label(change.display_name().as_deref(), &user_id);
    let action = match change.change() {
        Some(MembershipChange::Joined) => "joined the room",
        Some(MembershipChange::Left) => "left the room",
        Some(MembershipChange::Banned) => "was banned from the room",
        Some(MembershipChange::Unbanned) => "was unbanned",
        Some(MembershipChange::Kicked) => "was kicked from the room",
        Some(MembershipChange::Invited) => "was invited",
        Some(MembershipChange::KickedAndBanned) => "was kicked and banned",
        Some(MembershipChange::InvitationAccepted) => "accepted the invitation",
        Some(MembershipChange::InvitationRejected) => "rejected the invitation",
        Some(MembershipChange::InvitationRevoked) => "had their invitation revoked",
        Some(MembershipChange::Knocked) => "asked to join the room",
        Some(MembershipChange::KnockAccepted) => "had their request to join accepted",
        Some(MembershipChange::KnockRetracted) => "withdrew their request to join",
        Some(MembershipChange::KnockDenied) => "had their request to join denied",
        _ => "membership changed",
    };
    let reason = match change.content() {
        StateEventContentChange::Original { content, .. } => content
            .reason
            .as_deref()
            .map(|reason| clean_system_text(reason, 200))
            .filter(|reason| !reason.is_empty()),
        StateEventContentChange::Redacted(_) => None,
    };
    match reason {
        Some(reason) => format!("{actor} {action}: {reason}"),
        None => format!("{actor} {action}"),
    }
}

fn describe_profile_change(change: &matrix_sdk_ui::timeline::MemberProfileChange) -> String {
    let user_id = change.user_id().to_string();
    let display_change = change.displayname_change();
    let preferred_name = display_change
        .as_ref()
        .and_then(|change| change.new.as_deref().or(change.old.as_deref()));
    let actor = actor_label(preferred_name, &user_id);
    let mut parts = Vec::new();
    if let Some(display) = display_change {
        match (&display.old, &display.new) {
            (None, Some(new_name)) => parts.push(format!(
                "set display name to “{}”",
                clean_system_text(new_name, 120)
            )),
            (Some(old_name), None) => parts.push(format!(
                "removed display name (was “{}”)",
                clean_system_text(old_name, 120)
            )),
            (Some(old_name), Some(new_name)) => parts.push(format!(
                "changed display name from “{}” to “{}”",
                clean_system_text(old_name, 120),
                clean_system_text(new_name, 120)
            )),
            (None, None) => {}
        }
    }
    if let Some(avatar) = change.avatar_url_change() {
        match (&avatar.old, &avatar.new) {
            (None, Some(_)) => parts.push("set avatar".to_owned()),
            (Some(_), None) => parts.push("removed avatar".to_owned()),
            (Some(_), Some(_)) => parts.push("changed avatar".to_owned()),
            (None, None) => {}
        }
    }
    if parts.is_empty() {
        format!("{actor} updated profile")
    } else {
        format!("{actor} {}", parts.join(" and "))
    }
}

fn describe_other_state(state: &matrix_sdk_ui::timeline::OtherState) -> String {
    use matrix_sdk::ruma::events::StateEventContentChange;
    use matrix_sdk_ui::timeline::AnyOtherStateEventContentChange as Content;

    match state.content() {
        Content::RoomName(StateEventContentChange::Original { content, .. }) => format!(
            "Room name changed to “{}”",
            clean_system_text(&content.name, 200)
        ),
        Content::RoomTopic(StateEventContentChange::Original { content, .. }) => format!(
            "Room topic changed to “{}”",
            clean_system_text(&content.topic, 300)
        ),
        Content::RoomAvatar(_) => "Room avatar changed".to_owned(),
        Content::RoomEncryption(_) => "Room encryption settings changed".to_owned(),
        Content::RoomJoinRules(_) => "Room join rules changed".to_owned(),
        Content::RoomHistoryVisibility(_) => "Room history visibility changed".to_owned(),
        Content::RoomGuestAccess(_) => "Room guest access changed".to_owned(),
        Content::RoomCanonicalAlias(_) => "Room canonical alias changed".to_owned(),
        Content::RoomPinnedEvents(_) => "Pinned messages changed".to_owned(),
        Content::RoomPowerLevels(_) => "Room permissions changed".to_owned(),
        Content::RoomServerAcl(_) => "Room server ACL changed".to_owned(),
        Content::RoomTombstone(_) => "Room was upgraded".to_owned(),
        Content::RoomCreate(_) => "Room created".to_owned(),
        other => format!("{} changed", other.event_type()),
    }
}

fn actor_label(display_name: Option<&str>, user_id: &str) -> String {
    match display_name
        .map(|name| clean_system_text(name, 100))
        .filter(|name| !name.is_empty())
    {
        Some(name) if name != user_id => format!("{name} ({user_id})"),
        _ => user_id.to_owned(),
    }
}

fn clean_system_text(value: &str, maximum: usize) -> String {
    let flattened: String = value
        .chars()
        .map(|character| {
            if character.is_control() || character == '\n' || character == '\r' {
                ' '
            } else {
                character
            }
        })
        .collect();
    flattened
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
        .chars()
        .take(maximum)
        .collect()
}

fn connection_name(state: &Arc<AtomicU8>) -> String {
    match state.load(Ordering::Relaxed) {
        CONNECTION_ONLINE => "online",
        CONNECTION_CONNECTING => "connecting",
        CONNECTION_ERROR => "error",
        CONNECTION_OFFLINE => "offline",
        _ => "offline",
    }
    .to_owned()
}

fn cleanup_account_dirs(data_dir: &Path) {
    let _ = fs::remove_dir_all(data_dir.join("account"));
    let _ = fs::remove_dir_all(data_dir.join("cache"));
    let _ = fs::remove_dir_all(data_dir.join("avatars"));
    let _ = fs::remove_dir_all(data_dir.join("previews"));
    let _ = fs::remove_dir_all(data_dir.join("downloads"));
}

fn read_metadata(account_dir: &Path) -> Result<AccountMetadata, AppError> {
    let bytes = fs::read(account_dir.join("account.json")).map_err(io_error)?;
    serde_json::from_slice(&bytes)
        .map_err(|_| AppError::Vault("Invalid account metadata".to_owned()))
}

fn parse_params<T: DeserializeOwned>(params: Option<Value>) -> Result<T, AppError> {
    serde_json::from_value(params.unwrap_or_else(|| json!({})))
        .map_err(|_| AppError::InvalidParams("Invalid request parameters".to_owned()))
}

fn validate_server(value: &str) -> Result<(), AppError> {
    validate_identifier(value, "server")
}

fn validate_oauth_homeserver(value: &str) -> Result<String, AppError> {
    let trimmed = value.trim();
    validate_identifier(trimmed, "homeserver")?;
    if !trimmed.starts_with("https://") {
        return Err(AppError::InvalidParams(
            "Homeserver URL must use HTTPS".to_owned(),
        ));
    }
    Ok(trimmed.to_owned())
}

fn validate_loopback_redirect(value: &str) -> Result<Url, AppError> {
    if value.is_empty()
        || value.len() > 512
        || value.chars().any(char::is_control)
        || value.chars().any(char::is_whitespace)
    {
        return Err(AppError::InvalidParams(
            "Invalid OAuth redirect URI".to_owned(),
        ));
    }
    let url = Url::parse(value)
        .map_err(|_| AppError::InvalidParams("Invalid OAuth redirect URI".to_owned()))?;
    let host = url.host_str().unwrap_or("");
    if url.scheme() != "http"
        || !matches!(host, "127.0.0.1" | "::1" | "localhost")
        || url.port().is_none()
        || url.path().is_empty()
        || !url.path().starts_with('/')
        || url.query().is_some()
        || url.fragment().is_some()
        || !url.username().is_empty()
        || url.password().is_some()
    {
        return Err(AppError::InvalidParams(
            "OAuth redirect URI must be a loopback HTTP URL".to_owned(),
        ));
    }
    Ok(url)
}

fn normalize_oauth_server(value: &str) -> Result<String, AppError> {
    let trimmed = value.trim();
    validate_server(trimmed)?;
    if let Some(scheme_end) = trimmed.find("://") {
        let url = Url::parse(trimmed)
            .map_err(|_| AppError::InvalidParams("Invalid OAuth server address".to_owned()))?;
        if &trimmed[..scheme_end] != "https" {
            return Err(AppError::InvalidParams(
                "OAuth server URL must use HTTPS".to_owned(),
            ));
        }
        let host = url.host_str().unwrap_or("");
        if let Some(domain) = host.strip_prefix("mas.")
            && is_dns_domain(domain)
        {
            return Ok(domain.to_owned());
        }
        return Ok(trimmed.to_owned());
    }
    let normalized = trimmed.trim_end_matches('/').to_ascii_lowercase();
    if let Some(domain) = normalized.strip_prefix("mas.")
        && is_dns_domain(domain)
    {
        return Ok(domain.to_owned());
    }
    if normalized.starts_with("mas.") {
        return Err(AppError::InvalidParams(
            "Invalid OAuth server address".to_owned(),
        ));
    }
    Ok(normalized)
}

fn is_dns_domain(value: &str) -> bool {
    if value.is_empty() || value.len() > 253 {
        return false;
    }
    let labels: Vec<&str> = value.split('.').collect();
    labels.len() >= 2
        && labels.iter().all(|label| {
            !label.is_empty()
                && label.len() <= 63
                && !label.starts_with('-')
                && !label.ends_with('-')
                && label
                    .bytes()
                    .all(|byte| byte.is_ascii_lowercase() || byte.is_ascii_digit() || byte == b'-')
        })
}

fn random_flow_id() -> String {
    let mut bytes = [0_u8; 16];
    rand::thread_rng().fill_bytes(&mut bytes);
    hex::encode(bytes)
}

fn validate_identifier(value: &str, label: &str) -> Result<(), AppError> {
    if value.trim().is_empty()
        || value.chars().count() > MAX_IDENTIFIER_CHARS
        || value.chars().any(char::is_control)
        || value.chars().any(char::is_whitespace)
    {
        return Err(AppError::InvalidParams(format!("Invalid {label}")));
    }
    Ok(())
}

fn validate_room_id(value: &str) -> Result<(), AppError> {
    if value.len() > MAX_IDENTIFIER_CHARS
        || !value.starts_with('!')
        || value.chars().any(char::is_control)
    {
        return Err(AppError::InvalidParams("Invalid room ID".to_owned()));
    }
    Ok(())
}

fn validate_map_item(
    body: &str,
    latitude: f64,
    longitude: f64,
    cot_xml: &str,
) -> Result<String, AppError> {
    if body.is_empty() || body.chars().count() > 512 || body.chars().any(char::is_control) {
        return Err(AppError::InvalidParams(
            "Map item title must contain 1-512 printable characters".to_owned(),
        ));
    }
    if !latitude.is_finite()
        || !longitude.is_finite()
        || !(-90.0..=90.0).contains(&latitude)
        || !(-180.0..=180.0).contains(&longitude)
        || (latitude == 0.0 && longitude == 0.0)
    {
        return Err(AppError::InvalidParams(
            "Map item has no valid position".to_owned(),
        ));
    }
    if cot_xml.is_empty() || cot_xml.len() > MAX_COT_BYTES {
        return Err(AppError::InvalidParams(
            "CoT XML must contain 1-16384 UTF-8 bytes".to_owned(),
        ));
    }
    let lower = cot_xml.to_ascii_lowercase();
    if lower.contains("<!doctype") || lower.contains("<!entity") {
        return Err(AppError::InvalidParams(
            "CoT XML must not contain DTD or entity declarations".to_owned(),
        ));
    }
    Ok(format!("geo:{latitude:.6},{longitude:.6}"))
}

struct ImageThumbnail {
    data: Vec<u8>,
    width: u32,
    height: u32,
    original_width: u32,
    original_height: u32,
}

struct MediaDescriptor {
    file_name: String,
    mime_type: Option<String>,
    size: Option<u64>,
    thumbnail_source: Option<MediaSource>,
    source: MediaSource,
}

fn validate_attachment_filename(filename: &str) -> Result<(), AppError> {
    if filename.is_empty()
        || filename.chars().count() > MAX_ATTACHMENT_FILENAME_CHARS
        || filename == "."
        || filename == ".."
        || filename.contains('/')
        || filename.contains('\\')
        || filename.chars().any(char::is_control)
    {
        return Err(AppError::InvalidParams(
            "Invalid attachment filename".to_owned(),
        ));
    }
    Ok(())
}

fn normalize_caption(caption: Option<String>) -> Result<Option<String>, AppError> {
    let Some(raw) = caption else {
        return Ok(None);
    };
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Ok(None);
    }
    if trimmed.chars().count() > MAX_TEXT_CHARS
        || trimmed.chars().any(|character| character == '\0')
    {
        return Err(AppError::InvalidParams(
            "Attachment caption is too long or invalid".to_owned(),
        ));
    }
    Ok(Some(trimmed.to_owned()))
}

fn mime_type_for_filename(filename: &str) -> &'static str {
    let extension = filename
        .rsplit_once('.')
        .map(|(_, extension)| extension.to_ascii_lowercase())
        .unwrap_or_default();
    match extension.as_str() {
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        "gif" => "image/gif",
        "webp" => "image/webp",
        "bmp" => "image/bmp",
        "tif" | "tiff" => "image/tiff",
        "svg" => "image/svg+xml",
        "txt" => "text/plain",
        "md" => "text/markdown",
        "csv" => "text/csv",
        "json" => "application/json",
        "xml" => "application/xml",
        "pdf" => "application/pdf",
        "zip" => "application/zip",
        "gz" => "application/gzip",
        "tar" => "application/x-tar",
        "7z" => "application/x-7z-compressed",
        "mp3" => "audio/mpeg",
        "ogg" | "oga" | "opus" => "audio/ogg",
        "wav" => "audio/wav",
        "m4a" => "audio/mp4",
        "flac" => "audio/flac",
        "aac" => "audio/aac",
        "mp4" => "video/mp4",
        "webm" => "video/webm",
        "mov" => "video/quicktime",
        "mkv" => "video/x-matroska",
        "avi" => "video/x-msvideo",
        _ => "application/octet-stream",
    }
}

fn u64_to_uint(value: u64) -> Result<UInt, AppError> {
    UInt::try_from(value)
        .map_err(|_| AppError::InvalidParams("Attachment is too large for Matrix".to_owned()))
}

fn decode_bounded_image(bytes: &[u8], max_alloc: u64) -> Option<image::DynamicImage> {
    let format = image::guess_format(bytes).ok()?;
    if !matches!(
        format,
        image::ImageFormat::Png | image::ImageFormat::Jpeg | image::ImageFormat::Gif
    ) {
        return None;
    }
    let mut limits = image::Limits::default();
    limits.max_image_width = Some(8192);
    limits.max_image_height = Some(8192);
    limits.max_alloc = Some(max_alloc);
    let mut reader = image::ImageReader::with_format(Cursor::new(bytes), format);
    reader.limits(limits);
    reader.decode().ok()
}

fn build_image_thumbnail(bytes: &[u8]) -> Result<Option<ImageThumbnail>, AppError> {
    let Some(decoded) = decode_bounded_image(bytes, 128 * 1024 * 1024) else {
        return Ok(None);
    };
    let original_width = decoded.width();
    let original_height = decoded.height();
    if original_width == 0 || original_height == 0 {
        return Ok(None);
    }
    let thumbnail = decoded.thumbnail(THUMBNAIL_MAX_DIMENSION, THUMBNAIL_MAX_DIMENSION);
    let width = thumbnail.width();
    let height = thumbnail.height();
    let mut output = Cursor::new(Vec::new());
    thumbnail
        .write_to(&mut output, image::ImageFormat::Png)
        .map_err(|_| AppError::Matrix("Image thumbnail could not be encoded".to_owned()))?;
    Ok(Some(ImageThumbnail {
        data: output.into_inner(),
        width,
        height,
        original_width,
        original_height,
    }))
}

fn reencode_preview(bytes: &[u8]) -> Result<Vec<u8>, AppError> {
    let decoded = decode_bounded_image(bytes, 128 * 1024 * 1024)
        .ok_or_else(|| AppError::Matrix("Media preview is not a supported image".to_owned()))?;
    let preview = decoded.thumbnail(PREVIEW_MAX_DIMENSION, PREVIEW_MAX_DIMENSION);
    let mut output = Cursor::new(Vec::new());
    preview
        .write_to(&mut output, image::ImageFormat::Png)
        .map_err(|_| AppError::Matrix("Media preview could not be encoded".to_owned()))?;
    Ok(output.into_inner())
}

fn prepare_attachment(
    filename: &str,
    data: &[u8],
) -> Result<(Mime, Option<Thumbnail>, AttachmentInfo), AppError> {
    let content_type: Mime = mime_type_for_filename(filename)
        .parse()
        .unwrap_or(mime::APPLICATION_OCTET_STREAM);
    let size = u64_to_uint(data.len() as u64)?;
    if content_type.type_() == mime::IMAGE {
        if let Some(thumbnail) = build_image_thumbnail(data)? {
            let thumbnail_size = u64_to_uint(thumbnail.data.len() as u64)?;
            let info = AttachmentInfo::Image(BaseImageInfo {
                width: Some(u64_to_uint(thumbnail.original_width as u64)?),
                height: Some(u64_to_uint(thumbnail.original_height as u64)?),
                size: Some(size),
                blurhash: None,
                is_animated: None,
            });
            let thumbnail = Thumbnail {
                data: thumbnail.data,
                content_type: mime::IMAGE_PNG,
                height: u64_to_uint(thumbnail.height as u64)?,
                width: u64_to_uint(thumbnail.width as u64)?,
                size: thumbnail_size,
            };
            return Ok((content_type, Some(thumbnail), info));
        }
        return Ok((
            mime::APPLICATION_OCTET_STREAM,
            None,
            AttachmentInfo::File(BaseFileInfo { size: Some(size) }),
        ));
    }
    let info = if content_type.type_() == mime::AUDIO {
        AttachmentInfo::Audio(BaseAudioInfo {
            duration: None,
            size: Some(size),
            waveform: None,
        })
    } else if content_type.type_() == mime::VIDEO {
        AttachmentInfo::Video(BaseVideoInfo {
            duration: None,
            height: None,
            width: None,
            size: Some(size),
            blurhash: None,
        })
    } else {
        AttachmentInfo::File(BaseFileInfo { size: Some(size) })
    };
    Ok((content_type, None, info))
}

fn media_descriptor(content: &TimelineItemContent) -> Option<MediaDescriptor> {
    use matrix_sdk_ui::timeline::MsgLikeKind;

    let TimelineItemContent::MsgLike(msg_like) = content else {
        return None;
    };
    let MsgLikeKind::Message(message) = &msg_like.kind else {
        return None;
    };
    let descriptor = match message.msgtype() {
        MessageType::Image(content) => MediaDescriptor {
            file_name: content.filename().to_owned(),
            mime_type: content.info.as_ref().and_then(|info| info.mimetype.clone()),
            size: content
                .info
                .as_ref()
                .and_then(|info| info.size)
                .map(uint_to_u64),
            thumbnail_source: content
                .info
                .as_ref()
                .and_then(|info| info.thumbnail_source.clone()),
            source: content.source.clone(),
        },
        MessageType::File(content) => MediaDescriptor {
            file_name: content.filename().to_owned(),
            mime_type: content.info.as_ref().and_then(|info| info.mimetype.clone()),
            size: content
                .info
                .as_ref()
                .and_then(|info| info.size)
                .map(uint_to_u64),
            thumbnail_source: content
                .info
                .as_ref()
                .and_then(|info| info.thumbnail_source.clone()),
            source: content.source.clone(),
        },
        MessageType::Video(content) => MediaDescriptor {
            file_name: content.filename().to_owned(),
            mime_type: content.info.as_ref().and_then(|info| info.mimetype.clone()),
            size: content
                .info
                .as_ref()
                .and_then(|info| info.size)
                .map(uint_to_u64),
            thumbnail_source: content
                .info
                .as_ref()
                .and_then(|info| info.thumbnail_source.clone()),
            source: content.source.clone(),
        },
        MessageType::Audio(content) => MediaDescriptor {
            file_name: content.filename().to_owned(),
            mime_type: content.info.as_ref().and_then(|info| info.mimetype.clone()),
            size: content
                .info
                .as_ref()
                .and_then(|info| info.size)
                .map(uint_to_u64),
            thumbnail_source: None,
            source: content.source.clone(),
        },
        _ => return None,
    };
    Some(descriptor)
}

fn media_snapshot_fields(
    content: &TimelineItemContent,
) -> (Option<String>, Option<String>, Option<u64>, bool) {
    match media_descriptor(content) {
        Some(descriptor) => (
            Some(descriptor.file_name),
            descriptor.mime_type,
            descriptor.size,
            true,
        ),
        None => (None, None, None, false),
    }
}

fn uint_to_u64(value: UInt) -> u64 {
    i64::from(value).max(0) as u64
}

fn inbound_cot_xml(event: &EventTimelineItem) -> Option<String> {
    let raw = event.latest_json()?;
    let value: Value = serde_json::from_str(raw.json().get()).ok()?;
    let cot = value.get("content")?.get("fi.opendefence.cot")?.as_str()?;
    if cot.is_empty() || cot.len() > MAX_COT_BYTES {
        return None;
    }
    Some(cot.to_owned())
}

fn validate_media_params(params: &MediaItemParams) -> Result<(), AppError> {
    validate_room_id(&params.room_id)?;
    if params.item_id.is_empty()
        || params.item_id.len() > 256
        || params.item_id.chars().any(char::is_control)
    {
        return Err(AppError::InvalidParams("Invalid media item ID".to_owned()));
    }
    Ok(())
}

async fn find_media_descriptor(
    timeline: &Timeline,
    item_id: &str,
) -> Result<MediaDescriptor, AppError> {
    let items = timeline.items().await;
    for item in items.iter() {
        if item.unique_id().0 != item_id {
            continue;
        }
        let Some(event) = item.as_event() else {
            break;
        };
        return media_descriptor(event.content())
            .ok_or_else(|| AppError::Room("Message has no downloadable media".to_owned()));
    }
    Err(AppError::Room(
        "Media message is no longer in the timeline".to_owned(),
    ))
}

fn media_source_key(source: &MediaSource) -> String {
    match source {
        MediaSource::Plain(uri) => uri.to_string(),
        MediaSource::Encrypted(file) => file.url.to_string(),
    }
}

async fn fetch_media_bytes(client: &Client, source: MediaSource) -> Result<Vec<u8>, AppError> {
    let request = MediaRequestParameters {
        source,
        format: MediaFormat::File,
    };
    client
        .media()
        .get_media_content(&request, true)
        .await
        .map_err(matrix_error("Could not download Matrix media"))
}

fn check_media_size(bytes: &[u8]) -> Result<(), AppError> {
    if bytes.is_empty() || bytes.len() > MAX_MEDIA_DOWNLOAD_BYTES {
        return Err(AppError::Matrix(
            "Media is empty or exceeds the size limit".to_owned(),
        ));
    }
    Ok(())
}

fn media_cache_path(directory: &Path, key: &str, extension: &str) -> Result<PathBuf, AppError> {
    fs::create_dir_all(directory).map_err(io_error)?;
    vault::set_directory_permissions(directory).map_err(vault_error)?;
    let mut hasher = DefaultHasher::new();
    key.hash(&mut hasher);
    Ok(directory.join(format!("{:016x}.{extension}", hasher.finish())))
}

fn write_private_atomic(path: &Path, bytes: &[u8]) -> Result<(), AppError> {
    let parent = path
        .parent()
        .ok_or_else(|| AppError::Io("Media cache directory is invalid".to_owned()))?;
    fs::create_dir_all(parent).map_err(io_error)?;
    vault::set_directory_permissions(parent).map_err(vault_error)?;
    let temporary = parent.join(format!(".media-{}-{}.tmp", std::process::id(), now_ms()));
    fs::write(&temporary, bytes).map_err(io_error)?;
    vault::set_file_permissions(&temporary).map_err(vault_error)?;
    #[cfg(windows)]
    if path.exists() {
        let _ = fs::remove_file(path);
    }
    fs::rename(&temporary, path).map_err(io_error)?;
    Ok(())
}

#[derive(Clone, Copy)]
struct InboundLocation {
    latitude: f64,
    longitude: f64,
    accuracy: f64,
    timestamp_ms: u64,
}

fn normalize_location(location: LocationParams) -> Result<(f64, f64, f64), AppError> {
    let latitude = location.latitude;
    let longitude = location.longitude;
    if !latitude.is_finite()
        || !longitude.is_finite()
        || !(-90.0..=90.0).contains(&latitude)
        || !(-180.0..=180.0).contains(&longitude)
        || (latitude == 0.0 && longitude == 0.0)
    {
        return Err(AppError::InvalidParams(
            "Location position is invalid".to_owned(),
        ));
    }
    let accuracy = match location.accuracy.unwrap_or(0.0) {
        value if value.is_finite() && value >= 0.0 => value.min(100_000.0),
        _ => 0.0,
    };
    Ok((latitude, longitude, accuracy))
}

fn format_degrees(value: f64) -> String {
    let formatted = format!("{value:.6}");
    let trimmed = formatted.trim_end_matches('0').trim_end_matches('.');
    if trimmed == "-0" || trimmed.is_empty() {
        "0".to_owned()
    } else {
        trimmed.to_owned()
    }
}

fn format_geo_uri(latitude: f64, longitude: f64, accuracy: f64) -> String {
    format!(
        "geo:{},{};u={}",
        format_degrees(latitude),
        format_degrees(longitude),
        accuracy.round() as i64
    )
}

fn valid_geo_coord(value: &str) -> bool {
    let unsigned = value.strip_prefix('-').unwrap_or(value);
    let (integer, fraction) = match unsigned.split_once('.') {
        Some((integer, fraction)) => (integer, Some(fraction)),
        None => (unsigned, None),
    };
    if integer.is_empty() || integer.len() > 3 || !integer.bytes().all(|byte| byte.is_ascii_digit())
    {
        return false;
    }
    if let Some(fraction) = fraction
        && (fraction.is_empty()
            || fraction.len() > 10
            || !fraction.bytes().all(|byte| byte.is_ascii_digit()))
    {
        return false;
    }
    true
}

fn valid_geo_accuracy(value: &str) -> bool {
    let (integer, fraction) = match value.split_once('.') {
        Some((integer, fraction)) => (integer, Some(fraction)),
        None => (value, None),
    };
    if integer.is_empty() || integer.len() > 6 || !integer.bytes().all(|byte| byte.is_ascii_digit())
    {
        return false;
    }
    if let Some(fraction) = fraction
        && (fraction.is_empty() || !fraction.bytes().all(|byte| byte.is_ascii_digit()))
    {
        return false;
    }
    true
}

fn parse_geo_uri(uri: &str) -> Option<(f64, f64, f64)> {
    if uri.len() > 100 {
        return None;
    }
    let rest = uri.trim().strip_prefix("geo:")?;
    let mut parts = rest.split(';');
    let coordinates = parts.next()?;
    let (latitude_text, longitude_text) = coordinates.split_once(',')?;
    if !valid_geo_coord(latitude_text) || !valid_geo_coord(longitude_text) {
        return None;
    }
    let mut accuracy = 0.0;
    if let Some(extra) = parts.next() {
        let value = extra.strip_prefix("u=")?;
        if !valid_geo_accuracy(value) {
            return None;
        }
        accuracy = value.parse::<f64>().ok()?;
    }
    if parts.next().is_some() {
        return None;
    }
    let latitude = latitude_text.parse::<f64>().ok()?;
    let longitude = longitude_text.parse::<f64>().ok()?;
    if !latitude.is_finite()
        || !longitude.is_finite()
        || !(-90.0..=90.0).contains(&latitude)
        || !(-180.0..=180.0).contains(&longitude)
        || (latitude == 0.0 && longitude == 0.0)
    {
        return None;
    }
    if !accuracy.is_finite() || accuracy < 0.0 {
        accuracy = 0.0;
    }
    Some((latitude, longitude, accuracy))
}

fn inbound_location(event: &EventTimelineItem) -> Option<InboundLocation> {
    let raw = event.latest_json()?;
    let value: Value = serde_json::from_str(raw.json().get()).ok()?;
    let location = value
        .get("content")?
        .get("fi.opendefence.location")?
        .as_object()?;
    let geo_uri = location.get("geo_uri")?.as_str()?;
    let (latitude, longitude, accuracy) = parse_geo_uri(geo_uri)?;
    let timestamp_ms = location.get("ts").and_then(Value::as_u64).unwrap_or(0);
    Some(InboundLocation {
        latitude,
        longitude,
        accuracy,
        timestamp_ms,
    })
}

fn strip_location_line(body: &str) -> String {
    const LINE_MARK: &str = "📍 ";
    let marker = format!("\n{LINE_MARK}");
    let start = if let Some(index) = body.rfind(&marker) {
        index + 1
    } else if body.starts_with(LINE_MARK) {
        0
    } else {
        return body.to_owned();
    };
    if body[start..].contains('\n') {
        return body.to_owned();
    }
    body[..start].trim_end().to_owned()
}

fn distance_m(lat1: f64, lon1: f64, lat2: f64, lon2: f64) -> f64 {
    const EARTH_M: f64 = 6_371_000.0;
    let d_lat = (lat2 - lat1).to_radians();
    let d_lon = (lon2 - lon1).to_radians();
    let a = (d_lat / 2.0).sin().powi(2)
        + lat1.to_radians().cos() * lat2.to_radians().cos() * (d_lon / 2.0).sin().powi(2);
    2.0 * EARTH_M * a.clamp(0.0, 1.0).sqrt().asin()
}

async fn room_allows_location_sharing(room: &Room, allow_other_servers: bool) -> bool {
    if room.state() != RoomState::Joined || !room.encryption_state().is_encrypted() {
        return false;
    }
    let own_server = room.own_user_id().server_name().as_str().to_owned();
    match room.members_no_sync(RoomMemberships::JOIN).await {
        Ok(members) => {
            !members.is_empty()
                && (allow_other_servers
                    || members
                        .iter()
                        .all(|member| member.user_id().server_name().as_str() == own_server))
        }
        Err(_) => false,
    }
}

fn truncate_chars(value: &str, maximum: usize) -> String {
    if value.chars().count() <= maximum {
        return value.to_owned();
    }
    value.chars().take(maximum).collect()
}

fn sanitize_error(value: &str) -> String {
    let stripped: String = value
        .chars()
        .filter(|character| !character.is_control())
        .take(240)
        .collect();
    stripped.trim().to_owned()
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |duration| duration.as_millis() as u64)
}

fn matrix_error<E: std::fmt::Display>(context: &'static str) -> impl FnOnce(E) -> AppError {
    move |error| AppError::Matrix(format!("{context}: {}", sanitize_error(&error.to_string())))
}

fn vault_error(error: vault::VaultError) -> AppError {
    AppError::Vault(error.to_string())
}

fn io_error(error: std::io::Error) -> AppError {
    AppError::Io(error.to_string())
}

fn json_error(error: serde_json::Error) -> AppError {
    AppError::Matrix(format!(
        "JSON error: {}",
        sanitize_error(&error.to_string())
    ))
}

impl From<&AppError> for ProtocolError {
    fn from(error: &AppError) -> Self {
        match error {
            AppError::MethodNotFound => Self::new(METHOD_NOT_FOUND, &error.to_string()),
            AppError::InvalidParams(message) => Self::new(-32602, message),
            AppError::NotAuthenticated
            | AppError::NotConfigured
            | AppError::Locked
            | AppError::AlreadyConfigured => Self::new(-32010, &error.to_string()),
            AppError::Auth(_) => Self::new(-32011, &error.to_string()),
            AppError::Vault(_) => Self::new(-32012, &error.to_string()),
            AppError::Room(_) => Self::new(-32013, &error.to_string()),
            AppError::Matrix(_) => Self::new(-32014, &error.to_string()),
            AppError::Io(_) => Self::new(-32015, &error.to_string()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::protocol::{EventEmitter, Request, SharedWriter};
    use serde_json::json;
    use tempfile::tempdir;

    fn request(method: &str, params: Value) -> Request {
        Request {
            jsonrpc: "2.0".to_owned(),
            id: Some(json!(1)),
            method: method.to_owned(),
            params: Some(params),
        }
    }

    #[test]
    fn fresh_state_reports_unconfigured_session_without_network() {
        let directory = tempdir().unwrap();
        let runtime = tokio::runtime::Runtime::new().unwrap();
        let state = AppState::new(directory.path().to_path_buf()).unwrap();
        let response = runtime.block_on(state.dispatch(&request("session.status", json!({}))));
        assert_eq!(response["result"]["configured"], false);
        assert_eq!(response["result"]["locked"], false);
        assert_eq!(response["result"]["authenticated"], false);
    }

    #[test]
    fn invalid_requests_fail_before_network_access() {
        let directory = tempdir().unwrap();
        let runtime = tokio::runtime::Runtime::new().unwrap();
        let state = AppState::new(directory.path().to_path_buf()).unwrap();

        let unknown = runtime.block_on(state.dispatch(&request("does.not.exist", json!({}))));
        assert_eq!(unknown["error"]["code"], -32601);

        let bad_login = runtime.block_on(state.dispatch(&request(
            "auth.loginPassword",
            json!({
                "server": "gofferje.net",
                "username": "alice",
                "password": ""
            }),
        )));
        assert_eq!(bad_login["error"]["code"], -32602);

        let locked = runtime.block_on(state.dispatch(&request("rooms.list", json!({}))));
        assert_eq!(locked["error"]["code"], -32010);

        let security = runtime.block_on(state.dispatch(&request("security.status", json!({}))));
        assert_eq!(security["error"]["code"], -32010);
    }

    #[test]
    fn ping_lists_implemented_methods() {
        let directory = tempdir().unwrap();
        let runtime = tokio::runtime::Runtime::new().unwrap();
        let state = AppState::new(directory.path().to_path_buf()).unwrap();
        let response = runtime.block_on(state.dispatch(&request("system.ping", json!({}))));
        let capabilities = response["result"]["capabilities"].to_string();
        assert!(capabilities.contains("auth.loginPassword"));
        assert!(capabilities.contains("room.sendText"));
        assert!(capabilities.contains("room.sendMapItem"));
        assert!(capabilities.contains("room.sendAttachment"));
        assert!(capabilities.contains("room.toggleReaction"));
        assert!(capabilities.contains("room.mapItemCot"));
        assert!(capabilities.contains("room.locationRule"));
        assert!(capabilities.contains("liveLocations.list"));
        assert!(capabilities.contains("media.thumbnail"));
        assert!(capabilities.contains("media.download"));
        assert!(capabilities.contains("security.verificationStart"));
        assert!(capabilities.contains("avatars.fetch"));
        assert!(capabilities.contains("auth.oauthStart"));
        assert!(capabilities.contains("auth.oauthFinish"));
        assert!(capabilities.contains("auth.oauthCancel"));
        assert!(capabilities.contains("auth.ssoStart"));
        assert!(capabilities.contains("auth.ssoFinish"));
        assert!(capabilities.contains("auth.ssoCancel"));
        assert!(capabilities.contains("attachment.cancel"));
        assert!(capabilities.contains("room.setTyping"));
        assert!(capabilities.contains("room.join"));
        assert!(capabilities.contains("room.invite"));
        assert!(capabilities.contains("room.acceptInvite"));
        assert!(capabilities.contains("room.declineInvite"));
        assert!(capabilities.contains("dm.create"));
        assert!(!capabilities.contains("auth.loginToken"));
    }

    #[test]
    fn oauth_server_inputs_and_loopback_redirects_are_validated() {
        assert_eq!(
            normalize_oauth_server("mas.gofferje.net").unwrap(),
            "gofferje.net"
        );
        assert_eq!(
            normalize_oauth_server("https://mas.gofferje.net/").unwrap(),
            "gofferje.net"
        );
        assert_eq!(
            normalize_oauth_server("https://matrix.gofferje.net/").unwrap(),
            "https://matrix.gofferje.net/"
        );
        assert_eq!(
            normalize_oauth_server("gofferje.net").unwrap(),
            "gofferje.net"
        );
        assert!(normalize_oauth_server("http://mas.gofferje.net").is_err());
        assert!(normalize_oauth_server("mas.").is_err());
        assert!(validate_loopback_redirect("http://127.0.0.1:43210/callback").is_ok());
        assert!(validate_loopback_redirect("http://localhost:43210/callback").is_ok());
        assert!(validate_loopback_redirect("https://127.0.0.1:43210/callback").is_err());
        assert!(validate_loopback_redirect("http://example.org:43210/callback").is_err());
        assert!(validate_loopback_redirect("http://127.0.0.1:43210/callback?x=1").is_err());
        assert!(validate_loopback_redirect("http://127.0.0.1/callback").is_err());
        assert_eq!(
            validate_oauth_homeserver("https://matrix.meritak.fi/").unwrap(),
            "https://matrix.meritak.fi/"
        );
        assert!(validate_oauth_homeserver("http://matrix.meritak.fi/").is_err());
        assert!(validate_oauth_homeserver("https://matrix.meritak.fi/ bad").is_err());
    }

    #[test]
    fn system_event_text_is_sanitized_and_actor_labels_are_readable() {
        assert_eq!(
            actor_label(Some("Alice\nAdmin"), "@alice:example.org"),
            "Alice Admin (@alice:example.org)"
        );
        assert_eq!(
            actor_label(Some(""), "@alice:example.org"),
            "@alice:example.org"
        );
        assert_eq!(
            actor_label(Some("@alice:example.org"), "@alice:example.org"),
            "@alice:example.org"
        );
        assert_eq!(
            clean_system_text("  kicked \n because\tspam  ", 100),
            "kicked because spam"
        );
        assert_eq!(clean_system_text("abcdef", 3), "abc");
    }

    #[test]
    fn second_instance_on_same_account_directory_is_refused() {
        let directory = tempdir().unwrap();
        let first = AppState::new(directory.path().to_path_buf()).unwrap();
        let second = AppState::new(directory.path().to_path_buf());
        assert!(second.is_err());
        drop(first);
        assert!(AppState::new(directory.path().to_path_buf()).is_ok());
    }

    #[test]
    fn map_item_payloads_are_validated_and_formatted() {
        let xml =
            "<event uid=\"1\" type=\"a-f-G\" how=\"h-e\"><point lat=\"60\" lon=\"24\"/></event>";
        assert_eq!(
            validate_map_item("OP North", 60.1698571, 24.9383791, xml).unwrap(),
            "geo:60.169857,24.938379"
        );
        assert!(validate_map_item("", 60.0, 24.0, xml).is_err());
        assert!(validate_map_item("OP", 0.0, 0.0, xml).is_err());
        assert!(validate_map_item("OP", 91.0, 24.0, xml).is_err());
        assert!(validate_map_item("OP", 60.0, 181.0, xml).is_err());
        assert!(validate_map_item("OP", 60.0, 24.0, "").is_err());
        assert!(validate_map_item("OP", 60.0, 24.0, "<!DOCTYPE event>").is_err());
        assert!(validate_map_item("OP", 60.0, 24.0, "<!entity x>").is_err());
        let oversized = "x".repeat(16 * 1024 + 1);
        assert!(validate_map_item("OP", 60.0, 24.0, &oversized).is_err());
    }

    #[test]
    fn open_defence_locations_are_formatted_parsed_and_stripped() {
        assert_eq!(
            format_geo_uri(60.1698571, 24.9383791, 5.4),
            "geo:60.169857,24.938379;u=5"
        );
        assert_eq!(
            parse_geo_uri("geo:60.169857,24.938379;u=5"),
            Some((60.169857, 24.938379, 5.0))
        );
        assert_eq!(parse_geo_uri("geo:-33.5,151"), Some((-33.5, 151.0, 0.0)));
        assert!(parse_geo_uri("geo:0,0").is_none());
        assert!(parse_geo_uri("geo:91,10").is_none());
        assert!(parse_geo_uri("geo:10,181").is_none());
        assert!(parse_geo_uri("geo:60.1,24.9;crs=wgs84").is_none());
        assert!(parse_geo_uri("geo:60.1,24.9;u=5 javascript:x").is_none());
        assert!(parse_geo_uri(&format!("geo:{}", "1".repeat(200))).is_none());
        assert_eq!(
            normalize_location(LocationParams {
                latitude: 60.0,
                longitude: 24.0,
                accuracy: Some(250_000.0),
            })
            .unwrap(),
            (60.0, 24.0, 100_000.0)
        );
        assert!(
            normalize_location(LocationParams {
                latitude: 0.0,
                longitude: 0.0,
                accuracy: None,
            })
            .is_err()
        );
        assert_eq!(
            strip_location_line("Hello\n\n📍 60.169857, 24.938379"),
            "Hello"
        );
        assert_eq!(strip_location_line("📍 60,24"), "");
        assert_eq!(
            strip_location_line("Hello\n📍 one\nmore"),
            "Hello\n📍 one\nmore"
        );
        assert!((distance_m(60.0, 24.0, 60.0, 24.0) - 0.0).abs() < 0.001);
        assert!(distance_m(60.0, 24.0, 60.001, 24.0) > 100.0);
    }

    #[test]
    fn attachment_names_mime_types_and_captions_are_validated() {
        assert_eq!(mime_type_for_filename("photo.PNG"), "image/png");
        assert_eq!(mime_type_for_filename("report.pdf"), "application/pdf");
        assert_eq!(
            mime_type_for_filename("no-extension"),
            "application/octet-stream"
        );
        assert!(validate_attachment_filename("report.pdf").is_ok());
        assert!(validate_attachment_filename("../escape.txt").is_err());
        assert!(validate_attachment_filename("line\nbreak.txt").is_err());
        assert_eq!(
            normalize_caption(Some("  hello  ".to_owned()))
                .unwrap()
                .as_deref(),
            Some("hello")
        );
        assert_eq!(normalize_caption(Some("   ".to_owned())).unwrap(), None);
        let too_long = "x".repeat(MAX_TEXT_CHARS + 1);
        assert!(normalize_caption(Some(too_long)).is_err());
    }

    #[test]
    fn image_attachments_get_bounded_png_thumbnails() {
        let source = image::RgbaImage::from_pixel(640, 320, image::Rgba([30, 120, 80, 255]));
        let mut encoded = Cursor::new(Vec::new());
        source
            .write_to(&mut encoded, image::ImageFormat::Png)
            .unwrap();
        let (mime_type, thumbnail, info) =
            prepare_attachment("photo.png", encoded.get_ref()).unwrap();
        assert_eq!(mime_type, mime::IMAGE_PNG);
        let thumbnail = thumbnail.unwrap();
        assert_eq!(thumbnail.width, uint!(320));
        assert_eq!(thumbnail.height, uint!(160));
        assert!(thumbnail.data.len() < encoded.get_ref().len());
        assert!(matches!(info, AttachmentInfo::Image(_)));

        let plain = reencode_preview(encoded.get_ref()).unwrap();
        let decoded = image::load_from_memory(&plain).unwrap();
        assert!(decoded.width() <= PREVIEW_MAX_DIMENSION);
        assert!(decoded.height() <= PREVIEW_MAX_DIMENSION);
        assert!(reencode_preview(b"not an image").is_err());

        let (file_mime, file_thumbnail, file_info) =
            prepare_attachment("notes.txt", b"hello").unwrap();
        assert_eq!(file_mime, mime::TEXT_PLAIN);
        assert!(file_thumbnail.is_none());
        assert!(matches!(file_info, AttachmentInfo::File(_)));

        let (fallback_mime, fallback_thumbnail, fallback_info) =
            prepare_attachment("broken.png", b"not an image").unwrap();
        assert_eq!(fallback_mime, mime::APPLICATION_OCTET_STREAM);
        assert!(fallback_thumbnail.is_none());
        assert!(matches!(fallback_info, AttachmentInfo::File(_)));
    }

    #[test]
    fn sign_in_callbacks_must_match_the_loopback_redirect() {
        let redirect = validate_loopback_redirect("http://127.0.0.1:43210/callback").unwrap();
        let callback =
            validate_callback_url("http://127.0.0.1:43210/callback?loginToken=abc", &redirect)
                .unwrap();
        assert_eq!(callback.query(), Some("loginToken=abc"));
        assert!(
            validate_callback_url("http://127.0.0.1:43211/callback?loginToken=abc", &redirect)
                .is_err()
        );
        assert!(validate_callback_url("https://127.0.0.1:43210/callback", &redirect).is_err());
        assert!(validate_callback_url("not a url", &redirect).is_err());
    }

    #[test]
    fn invalid_attachment_upload_ids_are_rejected_before_network_access() {
        let directory = tempdir().unwrap();
        let runtime = tokio::runtime::Runtime::new().unwrap();
        let state = AppState::new(directory.path().to_path_buf()).unwrap();
        let short = runtime
            .block_on(state.dispatch(&request("attachment.cancel", json!({ "uploadId": "abc" }))));
        assert_eq!(short["error"]["code"], -32602);
        let bad = runtime.block_on(state.dispatch(&request(
            "attachment.cancel",
            json!({ "uploadId": "zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz" }),
        )));
        assert_eq!(bad["error"]["code"], -32602);
    }

    struct BufferWriter(Arc<std::sync::Mutex<Vec<u8>>>);

    impl std::io::Write for BufferWriter {
        fn write(&mut self, buffer: &[u8]) -> std::io::Result<usize> {
            self.0.lock().unwrap().extend_from_slice(buffer);
            Ok(buffer.len())
        }

        fn flush(&mut self) -> std::io::Result<()> {
            Ok(())
        }
    }

    #[test]
    fn attachment_progress_notifications_carry_progress_and_sequence() {
        let buffer = Arc::new(std::sync::Mutex::new(Vec::new()));
        let writer: SharedWriter = Arc::new(std::sync::Mutex::new(Box::new(BufferWriter(
            buffer.clone(),
        ))));
        let emitter = EventEmitter::new(writer);
        emit_attachment_progress(
            &emitter,
            "0123456789abcdef0123456789abcdef",
            "!ops:example.org",
            "photo.png",
            "uploading",
            512,
            1024,
            None,
        );
        let text = String::from_utf8(buffer.lock().unwrap().clone()).unwrap();
        let line: Value = serde_json::from_str(text.lines().next().unwrap()).unwrap();
        assert_eq!(line["method"], "event.attachment");
        assert_eq!(line["params"]["sequence"], 1);
        assert_eq!(line["params"]["phase"], "uploading");
        assert_eq!(line["params"]["percent"], 50);
        assert!(line["params"].get("message").is_none());
    }

    #[test]
    fn malicious_or_oversized_media_bytes_are_rejected_safely() {
        assert!(check_media_size(&[]).is_err());
        assert!(check_media_size(b"ok").is_ok());
        assert!(decode_bounded_image(&[], 16 * 1024 * 1024).is_none());
        assert!(decode_bounded_image(b"not an image", 16 * 1024 * 1024).is_none());
        let source = image::RgbaImage::from_pixel(128, 128, image::Rgba([10, 20, 30, 255]));
        let mut encoded = Cursor::new(Vec::new());
        source
            .write_to(&mut encoded, image::ImageFormat::Png)
            .unwrap();
        assert!(decode_bounded_image(encoded.get_ref(), 1024 * 1024).is_some());
        assert!(decode_bounded_image(encoded.get_ref(), 16).is_none());
    }

    #[test]
    fn avatar_images_are_reencoded_to_a_bounded_png() {
        let source = image::RgbaImage::from_pixel(200, 100, image::Rgba([20, 90, 160, 255]));
        let mut encoded = Cursor::new(Vec::new());
        source
            .write_to(&mut encoded, image::ImageFormat::Png)
            .unwrap();
        let output = reencode_avatar(encoded.get_ref()).unwrap();
        let decoded = image::load_from_memory(&output).unwrap();
        assert_eq!(decoded.width(), 96);
        assert_eq!(decoded.height(), 96);
        assert!(reencode_avatar(b"not an image").is_err());
    }
}
