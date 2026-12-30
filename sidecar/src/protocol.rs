use std::io::{self, BufRead, Write};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

pub const PROTOCOL_NAME: &str = "takx-matrix/1";
pub const MAX_FRAME_BYTES: usize = 64 * 1024;

pub const PARSE_ERROR: i64 = -32700;
pub const INVALID_REQUEST: i64 = -32600;
pub const METHOD_NOT_FOUND: i64 = -32601;

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Request {
    pub jsonrpc: String,
    #[serde(default)]
    pub id: Option<Value>,
    pub method: String,
    #[serde(default)]
    pub params: Option<Value>,
}

#[derive(Debug, Clone)]
pub struct ProtocolError {
    pub code: i64,
    pub message: String,
}

impl ProtocolError {
    pub fn new(code: i64, message: &str) -> Self {
        Self {
            code,
            message: message.to_owned(),
        }
    }

    pub fn response(&self, id: Value) -> Value {
        json!({
            "jsonrpc": "2.0",
            "id": id,
            "error": {
                "code": self.code,
                "message": self.message,
            }
        })
    }
}

pub fn read_frame<R: BufRead>(reader: &mut R) -> io::Result<Option<Vec<u8>>> {
    let mut frame = Vec::new();
    loop {
        let (consumed, complete, eof) = {
            let available = reader.fill_buf()?;
            if available.is_empty() {
                (0, false, true)
            } else {
                let newline = available.iter().position(|byte| *byte == b'\n');
                let consumed = newline.map_or(available.len(), |index| index + 1);
                if frame.len() + consumed > MAX_FRAME_BYTES {
                    return Err(io::Error::new(
                        io::ErrorKind::InvalidData,
                        "frame exceeds 64 KiB",
                    ));
                }
                frame.extend_from_slice(&available[..consumed]);
                (consumed, newline.is_some(), false)
            }
        };

        if consumed > 0 {
            reader.consume(consumed);
        }
        if complete || (eof && !frame.is_empty()) {
            return Ok(Some(frame));
        }
        if eof {
            return Ok(None);
        }
    }
}

pub type SharedWriter = Arc<Mutex<Box<dyn Write + Send>>>;

#[derive(Clone)]
pub struct EventEmitter {
    writer: Option<SharedWriter>,
    sequence: Arc<AtomicU64>,
}

impl EventEmitter {
    pub fn disabled() -> Self {
        Self {
            writer: None,
            sequence: Arc::new(AtomicU64::new(0)),
        }
    }

    pub fn new(writer: SharedWriter) -> Self {
        Self {
            writer: Some(writer),
            sequence: Arc::new(AtomicU64::new(0)),
        }
    }

    pub fn emit(&self, method: &str, params: Value) {
        let Some(writer) = &self.writer else {
            return;
        };
        let sequence = self.sequence.fetch_add(1, Ordering::Relaxed) + 1;
        let mut fields = match params {
            Value::Object(map) => map,
            _ => serde_json::Map::new(),
        };
        fields.insert("sequence".to_owned(), json!(sequence));
        let notification = json!({
            "jsonrpc": "2.0",
            "method": method,
            "params": Value::Object(fields),
        });
        let mut guard = match writer.lock() {
            Ok(guard) => guard,
            Err(poisoned) => poisoned.into_inner(),
        };
        if let Err(error) = write_response(&mut **guard, &notification) {
            eprintln!("protocol notification output error: {error}");
        }
    }
}

pub fn write_response<W: Write + ?Sized>(writer: &mut W, response: &Value) -> io::Result<()> {
    serde_json::to_writer(&mut *writer, response)?;
    writer.write_all(b"\n")?;
    writer.flush()
}

pub fn result_response(id: Value, result: Value) -> Value {
    json!({
        "jsonrpc": "2.0",
        "id": id,
        "result": result,
    })
}

pub fn error_response(id: Value, code: i64, message: &str) -> Value {
    ProtocolError::new(code, message).response(id)
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct HandlerOutcome {
    pub response: Value,
    pub shutdown: bool,
}

pub fn handle_system_request(request: &Request) -> Option<HandlerOutcome> {
    if request.jsonrpc != "2.0" {
        return Some(HandlerOutcome {
            response: error_response(
                request.id.clone().unwrap_or(Value::Null),
                INVALID_REQUEST,
                "jsonrpc must be exactly 2.0",
            ),
            shutdown: false,
        });
    }
    let id = request.id.clone().unwrap_or(Value::Null);
    match request.method.as_str() {
        "system.shutdown" => Some(HandlerOutcome {
            response: result_response(id, json!({ "stopping": true })),
            shutdown: true,
        }),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use std::io::{BufReader, Cursor};

    use super::*;

    fn request(method: &str) -> Request {
        Request {
            jsonrpc: "2.0".to_owned(),
            id: Some(json!(7)),
            method: method.to_owned(),
            params: None,
        }
    }

    #[test]
    fn shutdown_is_acknowledged_and_requests_exit() {
        let outcome = handle_system_request(&request("system.shutdown")).unwrap();
        assert!(outcome.shutdown);
        assert_eq!(outcome.response["result"]["stopping"], true);
    }

    #[test]
    fn system_handler_leaves_application_methods_for_the_state_dispatcher() {
        assert!(handle_system_request(&request("rooms.list")).is_none());
    }

    #[test]
    fn wrong_json_rpc_version_is_rejected() {
        let mut request = request("system.shutdown");
        request.jsonrpc = "1.0".to_owned();
        let outcome = handle_system_request(&request).unwrap();
        assert_eq!(outcome.response["error"]["code"], INVALID_REQUEST);
    }

    #[test]
    fn frame_reader_handles_small_buffer_boundaries() {
        let input = b"{\"jsonrpc\":\"2.0\"}\nsecond\n";
        let mut reader = BufReader::with_capacity(3, Cursor::new(input));
        assert_eq!(
            read_frame(&mut reader).unwrap().unwrap(),
            b"{\"jsonrpc\":\"2.0\"}\n"
        );
        assert_eq!(read_frame(&mut reader).unwrap().unwrap(), b"second\n");
        assert!(read_frame(&mut reader).unwrap().is_none());
    }

    #[test]
    fn frame_reader_rejects_oversized_input() {
        let input = vec![b'x'; MAX_FRAME_BYTES + 1];
        let mut reader = BufReader::new(Cursor::new(input));
        let error = read_frame(&mut reader).unwrap_err();
        assert_eq!(error.kind(), io::ErrorKind::InvalidData);
    }

    #[test]
    fn responses_are_single_line_json() {
        let response = result_response(json!(1), json!({ "text": "one\ntwo" }));
        let mut encoded = Vec::new();
        write_response(&mut encoded, &response).unwrap();
        assert_eq!(encoded.iter().filter(|byte| **byte == b'\n').count(), 1);
        assert!(encoded.ends_with(b"\n"));
    }

    struct SharedBuffer(Arc<Mutex<Vec<u8>>>);

    impl Write for SharedBuffer {
        fn write(&mut self, buffer: &[u8]) -> io::Result<usize> {
            self.0.lock().unwrap().extend_from_slice(buffer);
            Ok(buffer.len())
        }

        fn flush(&mut self) -> io::Result<()> {
            Ok(())
        }
    }

    #[test]
    fn notifications_are_sequenced_single_line_json_rpc_messages() {
        let buffer = Arc::new(Mutex::new(Vec::new()));
        let writer: SharedWriter = Arc::new(Mutex::new(Box::new(SharedBuffer(buffer.clone()))));
        let emitter = EventEmitter::new(writer);
        emitter.emit(
            "event.status",
            json!({ "status": { "authenticated": true } }),
        );
        emitter.emit("event.rooms", json!({ "rooms": [] }));
        let encoded = String::from_utf8(buffer.lock().unwrap().clone()).unwrap();
        let lines: Vec<&str> = encoded.lines().collect();
        assert_eq!(lines.len(), 2);
        let first: Value = serde_json::from_str(lines[0]).unwrap();
        let second: Value = serde_json::from_str(lines[1]).unwrap();
        assert_eq!(first["jsonrpc"], "2.0");
        assert_eq!(first["method"], "event.status");
        assert_eq!(first["params"]["sequence"], 1);
        assert!(first.get("id").is_none());
        assert_eq!(second["params"]["sequence"], 2);
    }

    #[test]
    fn disabled_emitter_discards_events() {
        let emitter = EventEmitter::disabled();
        emitter.emit("event.status", json!({ "status": null }));
    }
}
