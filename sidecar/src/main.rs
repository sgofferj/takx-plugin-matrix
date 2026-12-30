#![forbid(unsafe_code)]
#![recursion_limit = "256"]

use std::io::{self, BufReader, BufWriter};
use std::path::PathBuf;
use std::process::ExitCode;
use std::sync::{Arc, Mutex};

use takx_matrixd::protocol::{self, EventEmitter, Request, SharedWriter};
use takx_matrixd::service::AppState;

#[tokio::main]
async fn main() -> ExitCode {
    let data_dir = match parse_data_dir() {
        Ok(path) => path,
        Err(message) => {
            eprintln!("{message}");
            return ExitCode::from(64);
        }
    };
    let writer: SharedWriter = Arc::new(Mutex::new(Box::new(BufWriter::new(io::stdout()))));
    let state = match AppState::with_events(data_dir, EventEmitter::new(writer.clone())) {
        Ok(state) => state,
        Err(error) => {
            eprintln!("could not initialize Matrix data directory: {error}");
            return ExitCode::from(1);
        }
    };
    state.initialize().await;

    let stdin = io::stdin();
    let mut reader = BufReader::new(stdin.lock());

    loop {
        let frame = match protocol::read_frame(&mut reader) {
            Ok(Some(frame)) => frame,
            Ok(None) => return ExitCode::SUCCESS,
            Err(error) => {
                eprintln!("protocol input error: {error}");
                let response = protocol::error_response(
                    serde_json::Value::Null,
                    protocol::PARSE_ERROR,
                    "invalid or oversized protocol frame",
                );
                if let Err(write_error) = write_shared(&writer, &response) {
                    eprintln!("protocol output error: {write_error}");
                }
                return ExitCode::from(2);
            }
        };

        let request = match serde_json::from_slice::<Request>(&frame) {
            Ok(request) => request,
            Err(_) => {
                let response = protocol::error_response(
                    serde_json::Value::Null,
                    protocol::PARSE_ERROR,
                    "request is not valid JSON-RPC",
                );
                if let Err(error) = write_shared(&writer, &response) {
                    eprintln!("protocol output error: {error}");
                    return ExitCode::from(3);
                }
                continue;
            }
        };

        if let Some(outcome) = protocol::handle_system_request(&request) {
            if let Err(error) = write_shared(&writer, &outcome.response) {
                eprintln!("protocol output error: {error}");
                return ExitCode::from(3);
            }
            if outcome.shutdown {
                return ExitCode::SUCCESS;
            }
            continue;
        }

        let response = state.dispatch(&request).await;
        if let Err(error) = write_shared(&writer, &response) {
            eprintln!("protocol output error: {error}");
            return ExitCode::from(3);
        }
    }
}

fn write_shared(writer: &SharedWriter, response: &serde_json::Value) -> io::Result<()> {
    let mut guard = match writer.lock() {
        Ok(guard) => guard,
        Err(poisoned) => poisoned.into_inner(),
    };
    protocol::write_response(&mut **guard, response)
}

fn parse_data_dir() -> Result<PathBuf, String> {
    let mut args = std::env::args_os().skip(1);
    let argument = args
        .next()
        .ok_or_else(|| "Usage: takx-matrixd --data-dir <directory>".to_owned())?;
    if argument != "--data-dir" {
        return Err("Usage: takx-matrixd --data-dir <directory>".to_owned());
    }
    let path = args
        .next()
        .ok_or_else(|| "--data-dir requires a path".to_owned())?;
    let path = PathBuf::from(path);
    if path.as_os_str().is_empty() {
        return Err("--data-dir requires a non-empty path".to_owned());
    }
    Ok(path)
}
