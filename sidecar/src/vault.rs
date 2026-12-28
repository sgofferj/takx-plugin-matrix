use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use chacha20poly1305::aead::{Aead, KeyInit};
use chacha20poly1305::{Key, XChaCha20Poly1305, XNonce};
use rand::RngCore;
use rand::rngs::OsRng;
use serde::{Deserialize, Serialize};
use zeroize::{Zeroize, ZeroizeOnDrop};

const VAULT_VERSION: u32 = 2;
const NONCE_LEN: usize = 24;
const KEY_LEN: usize = 32;
const MATERIAL_LEN: usize = KEY_LEN * 2;
const KEYRING_SERVICE: &str = "net.gofferje.takx.matrix";
const KEYRING_USER: &str = "vault-material-v1";

#[derive(Debug, thiserror::Error)]
pub enum VaultError {
    #[error("saved account data could not be unlocked")]
    UnlockFailed,
    #[error("vault format is invalid or unsupported")]
    InvalidFormat,
    #[error("vault I/O failed: {0}")]
    Io(String),
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct VaultBlob {
    pub version: u32,
    pub nonce: Vec<u8>,
    pub ciphertext: Vec<u8>,
}

#[derive(Zeroize, ZeroizeOnDrop)]
pub struct VaultMaterial {
    pub store_key: [u8; KEY_LEN],
    pub vault_key: [u8; KEY_LEN],
}

impl Clone for VaultMaterial {
    fn clone(&self) -> Self {
        Self {
            store_key: self.store_key,
            vault_key: self.vault_key,
        }
    }
}

impl std::fmt::Debug for VaultMaterial {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_struct("VaultMaterial")
            .finish_non_exhaustive()
    }
}

impl VaultMaterial {
    pub fn generate() -> Self {
        let mut bytes = [0_u8; MATERIAL_LEN];
        OsRng.fill_bytes(&mut bytes);
        let material = Self::from_bytes(&bytes).expect("generated material has the right length");
        bytes.zeroize();
        material
    }

    fn from_bytes(bytes: &[u8]) -> Result<Self, VaultError> {
        if bytes.len() != MATERIAL_LEN {
            return Err(VaultError::InvalidFormat);
        }
        let mut store_key = [0_u8; KEY_LEN];
        let mut vault_key = [0_u8; KEY_LEN];
        store_key.copy_from_slice(&bytes[..KEY_LEN]);
        vault_key.copy_from_slice(&bytes[KEY_LEN..]);
        Ok(Self {
            store_key,
            vault_key,
        })
    }

    fn to_bytes(&self) -> [u8; MATERIAL_LEN] {
        let mut bytes = [0_u8; MATERIAL_LEN];
        bytes[..KEY_LEN].copy_from_slice(&self.store_key);
        bytes[KEY_LEN..].copy_from_slice(&self.vault_key);
        bytes
    }
}

pub fn encrypt(material: &VaultMaterial, plaintext: &[u8]) -> Result<VaultBlob, VaultError> {
    let cipher = XChaCha20Poly1305::new(Key::from_slice(&material.vault_key));
    let mut nonce = [0_u8; NONCE_LEN];
    OsRng.fill_bytes(&mut nonce);
    let ciphertext = cipher
        .encrypt(XNonce::from_slice(&nonce), plaintext)
        .map_err(|_| VaultError::UnlockFailed)?;
    Ok(VaultBlob {
        version: VAULT_VERSION,
        nonce: nonce.to_vec(),
        ciphertext,
    })
}

pub fn decrypt(material: &VaultMaterial, blob: &VaultBlob) -> Result<Vec<u8>, VaultError> {
    validate_blob(blob)?;
    let cipher = XChaCha20Poly1305::new(Key::from_slice(&material.vault_key));
    cipher
        .decrypt(XNonce::from_slice(&blob.nonce), blob.ciphertext.as_ref())
        .map_err(|_| VaultError::UnlockFailed)
}

fn validate_blob(blob: &VaultBlob) -> Result<(), VaultError> {
    if blob.version != VAULT_VERSION || blob.nonce.len() != NONCE_LEN || blob.ciphertext.is_empty()
    {
        return Err(VaultError::InvalidFormat);
    }
    Ok(())
}

pub fn load_file(path: &Path) -> Result<VaultBlob, VaultError> {
    let bytes = fs::read(path).map_err(|error| VaultError::Io(error.to_string()))?;
    let blob: VaultBlob = serde_json::from_slice(&bytes).map_err(|_| VaultError::InvalidFormat)?;
    validate_blob(&blob)?;
    Ok(blob)
}

pub fn save_file(path: &Path, blob: &VaultBlob) -> Result<(), VaultError> {
    let parent = path.parent().ok_or(VaultError::InvalidFormat)?;
    fs::create_dir_all(parent).map_err(io_error)?;
    set_directory_permissions(parent)?;
    let bytes = serde_json::to_vec(blob).map_err(|_| VaultError::InvalidFormat)?;
    let temporary = parent.join(format!(".vault-{}.tmp", std::process::id()));
    fs::write(&temporary, bytes).map_err(io_error)?;
    set_file_permissions(&temporary)?;
    replace_file(&temporary, path)?;
    Ok(())
}

pub fn store_material(data_dir: &Path, material: &VaultMaterial) -> Result<(), VaultError> {
    let bytes = material.to_bytes();
    if store_in_keyring(&bytes) {
        let _ = fs::remove_file(key_file_path(data_dir));
        return Ok(());
    }
    write_key_file(data_dir, &bytes)
}

pub fn load_material(data_dir: &Path) -> Result<Option<VaultMaterial>, VaultError> {
    if let Some(bytes) = read_from_keyring()? {
        return Ok(Some(VaultMaterial::from_bytes(&bytes)?));
    }
    let path = key_file_path(data_dir);
    match fs::read(&path) {
        Ok(bytes) => Ok(Some(VaultMaterial::from_bytes(&bytes)?)),
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(None),
        Err(error) => Err(io_error(error)),
    }
}

pub fn clear_material(data_dir: &Path) {
    delete_from_keyring();
    match fs::remove_file(key_file_path(data_dir)) {
        Ok(()) => {}
        Err(error) if error.kind() == io::ErrorKind::NotFound => {}
        Err(_) => {}
    }
}

fn key_file_path(data_dir: &Path) -> PathBuf {
    data_dir.join("vault.key")
}

fn write_key_file(data_dir: &Path, bytes: &[u8]) -> Result<(), VaultError> {
    fs::create_dir_all(data_dir).map_err(io_error)?;
    set_directory_permissions(data_dir)?;
    let path = key_file_path(data_dir);
    let temporary = data_dir.join(format!(".vault-key-{}.tmp", std::process::id()));
    fs::write(&temporary, bytes).map_err(io_error)?;
    set_file_permissions(&temporary)?;
    replace_file(&temporary, &path)?;
    Ok(())
}

#[cfg(any(target_os = "linux", target_os = "windows"))]
fn store_in_keyring(bytes: &[u8]) -> bool {
    keyring_entry().is_some_and(|entry| entry.set_secret(bytes).is_ok())
}

#[cfg(any(target_os = "linux", target_os = "windows"))]
fn read_from_keyring() -> Result<Option<Vec<u8>>, VaultError> {
    let Some(entry) = keyring_entry() else {
        return Ok(None);
    };
    match entry.get_secret() {
        Ok(bytes) if bytes.len() == MATERIAL_LEN => Ok(Some(bytes)),
        Ok(_) => Ok(None),
        Err(_) => Ok(None),
    }
}

#[cfg(any(target_os = "linux", target_os = "windows"))]
fn delete_from_keyring() {
    if let Some(entry) = keyring_entry() {
        let _ = entry.delete_credential();
    }
}

#[cfg(any(target_os = "linux", target_os = "windows"))]
fn keyring_entry() -> Option<keyring::Entry> {
    keyring::Entry::new(KEYRING_SERVICE, KEYRING_USER).ok()
}

#[cfg(not(any(target_os = "linux", target_os = "windows")))]
fn store_in_keyring(_bytes: &[u8]) -> bool {
    false
}

#[cfg(not(any(target_os = "linux", target_os = "windows")))]
fn read_from_keyring() -> Result<Option<Vec<u8>>, VaultError> {
    Ok(None)
}

#[cfg(not(any(target_os = "linux", target_os = "windows")))]
fn delete_from_keyring() {}

fn replace_file(temporary: &Path, destination: &Path) -> Result<(), VaultError> {
    #[cfg(windows)]
    {
        if destination.exists() {
            let _ = fs::remove_file(destination);
        }
    }
    fs::rename(temporary, destination).map_err(io_error)?;
    Ok(())
}

fn io_error(error: io::Error) -> VaultError {
    VaultError::Io(error.to_string())
}

pub fn set_directory_permissions(path: &Path) -> Result<(), VaultError> {
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(path, fs::Permissions::from_mode(0o700)).map_err(io_error)?;
    }
    #[cfg(not(unix))]
    {
        let _ = path;
    }
    Ok(())
}

pub fn set_file_permissions(path: &Path) -> Result<(), VaultError> {
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(path, fs::Permissions::from_mode(0o600)).map_err(io_error)?;
    }
    #[cfg(not(unix))]
    {
        let _ = path;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    #[test]
    fn material_round_trips_through_bytes() {
        let material = VaultMaterial::generate();
        let bytes = material.to_bytes();
        let reopened = VaultMaterial::from_bytes(&bytes).unwrap();
        assert_eq!(material.store_key, reopened.store_key);
        assert_eq!(material.vault_key, reopened.vault_key);
    }

    #[test]
    fn encrypt_and_decrypt_round_trip() {
        let material = VaultMaterial::generate();
        let blob = encrypt(&material, b"session secret").unwrap();
        let plaintext = decrypt(&material, &blob).unwrap();
        assert_eq!(plaintext, b"session secret");
    }

    #[test]
    fn wrong_material_fails_without_mutating_blob() {
        let material = VaultMaterial::generate();
        let blob = encrypt(&material, b"session secret").unwrap();
        let before = serde_json::to_vec(&blob).unwrap();
        let other = VaultMaterial::generate();
        let error = decrypt(&other, &blob).unwrap_err();
        assert!(matches!(error, VaultError::UnlockFailed));
        assert_eq!(serde_json::to_vec(&blob).unwrap(), before);
    }

    #[test]
    fn legacy_passphrase_vault_is_rejected() {
        let blob = VaultBlob {
            version: 1,
            nonce: vec![0_u8; NONCE_LEN],
            ciphertext: vec![1, 2, 3],
        };
        let material = VaultMaterial::generate();
        assert!(matches!(
            decrypt(&material, &blob),
            Err(VaultError::InvalidFormat)
        ));
    }

    #[test]
    fn tampered_ciphertext_is_rejected() {
        let material = VaultMaterial::generate();
        let mut blob = encrypt(&material, b"session secret").unwrap();
        blob.ciphertext[0] ^= 0x40;
        assert!(matches!(
            decrypt(&material, &blob),
            Err(VaultError::UnlockFailed)
        ));
    }

    #[test]
    fn key_file_round_trip_uses_private_permissions() {
        let directory = tempdir().unwrap();
        let material = VaultMaterial::generate();
        write_key_file(directory.path(), &material.to_bytes()).unwrap();
        let loaded = fs::read(key_file_path(directory.path())).unwrap();
        let reopened = VaultMaterial::from_bytes(&loaded).unwrap();
        assert_eq!(material.store_key, reopened.store_key);
        assert_eq!(material.vault_key, reopened.vault_key);
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mode = fs::metadata(key_file_path(directory.path()))
                .unwrap()
                .permissions()
                .mode()
                & 0o777;
            assert_eq!(mode, 0o600);
        }
    }

    #[test]
    fn vault_file_round_trip() {
        let directory = tempdir().unwrap();
        let path = directory.path().join("account").join("session.vault");
        let material = VaultMaterial::generate();
        let blob = encrypt(&material, b"session secret").unwrap();
        save_file(&path, &blob).unwrap();
        let loaded = load_file(&path).unwrap();
        assert_eq!(decrypt(&material, &loaded).unwrap(), b"session secret");
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mode = fs::metadata(&path).unwrap().permissions().mode() & 0o777;
            assert_eq!(mode, 0o600);
        }
    }
}
