//! AniLinkService ECH transport helper.
//!
//! Usage:
//!   anilink-ech-helper <inner-host> <ip1,ip2,...> <ech-config-list-hex>
//!
//! Reads one raw HTTP/1.1 request from stdin, performs a TLS 1.3 + ECH
//! handshake to one of the supplied Cloudflare edge IPs using `<inner-host>`
//! as the protected inner SNI, and writes the raw HTTP/1.1 response to stdout.
//!
//! The helper is deliberately fail-closed: if the server does not accept ECH,
//! it exits non-zero and never retries with a plaintext SNI.

use std::io::{Read, Write};
use std::net::{TcpStream, ToSocketAddrs};
use std::sync::Arc;
use std::time::Duration;

use rustls::client::{EchConfig, EchMode, EchStatus};
use rustls::pki_types::{EchConfigListBytes, ServerName};
use rustls::{ClientConfig, RootCertStore, VecInput};
use rustls_aws_lc_rs::hpke::ALL_SUPPORTED_SUITES;
use rustls_util::Stream;

const CONNECT_TIMEOUT: Duration = Duration::from_secs(8);
const IO_TIMEOUT: Duration = Duration::from_secs(20);

fn decode_hex(input: &str) -> Result<Vec<u8>, String> {
    let input = input.trim();
    if input.len() % 2 != 0 {
        return Err("ECH config hex has an odd length".to_string());
    }
    (0..input.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&input[i..i + 2], 16))
        .collect::<Result<Vec<u8>, _>>()
        .map_err(|e| format!("invalid ECH config hex: {e}"))
}

fn main() {
    if let Err(message) = run() {
        eprintln!("{message}");
        std::process::exit(2);
    }
}

fn run() -> Result<(), String> {
    let args: Vec<String> = std::env::args().collect();
    if args.len() < 4 {
        return Err("usage: anilink-ech-helper <inner-host> <ip1,ip2,...> <ech-config-list-hex>".to_string());
    }
    let inner_host = args[1].trim();
    let ips: Vec<&str> = args[2]
        .split(',')
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .collect();
    if ips.is_empty() {
        return Err("no target IP addresses supplied".to_string());
    }
    let ech_bytes = decode_hex(&args[3])?;
    let ech_list = EchConfigListBytes::from(ech_bytes);
    let ech_config = EchConfig::new(ech_list, ALL_SUPPORTED_SUITES)
        .map_err(|e| format!("invalid ECH config list: {e}"))?;
    let ech_mode = EchMode::from(ech_config);

    let mut roots = RootCertStore::empty();
    roots.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    let config = ClientConfig::builder(rustls_aws_lc_rs::DEFAULT_TLS13_PROVIDER.into())
        .with_ech(ech_mode)
        .with_root_certificates(roots)
        .with_no_client_auth()
        .map_err(|e| format!("failed to build TLS client config: {e}"))?;
    let config = Arc::new(config);
    let server_name: ServerName<'static> = inner_host
        .to_string()
        .try_into()
        .map_err(|e| format!("invalid inner host name {inner_host}: {e}"))?;

    let mut request = Vec::new();
    std::io::stdin()
        .read_to_end(&mut request)
        .map_err(|e| format!("failed to read HTTP request from stdin: {e}"))?;
    if request.is_empty() {
        return Err("empty HTTP request on stdin".to_string());
    }

    let mut last_error = String::from("no target IP attempted");
    for ip in ips {
        match connect_and_request(&config, &server_name, ip, &request) {
            Ok((response, status)) => {
                eprintln!("ECH status: {status:?}");
                if status != EchStatus::Accepted {
                    return Err(format!("ECH was not accepted (status: {status:?}); refusing plaintext fallback"));
                }
                std::io::stdout()
                    .write_all(&response)
                    .map_err(|e| format!("failed to write HTTP response: {e}"))?;
                return Ok(());
            }
            Err(e) => {
                last_error = format!("{ip}: {e}");
                eprintln!("ECH attempt failed: {last_error}");
            }
        }
    }
    Err(format!("all ECH target IPs failed; last error: {last_error}"))
}

fn connect_and_request(
    config: &Arc<ClientConfig>,
    server_name: &ServerName<'static>,
    ip: &str,
    request: &[u8],
) -> Result<(Vec<u8>, EchStatus), String> {
    let mut output = Vec::new();
    let mut conn = config
        .connect(server_name.clone())
        .build(&mut output)
        .map_err(|e| format!("TLS setup failed: {e}"))?;
    let target = format!("{ip}:443")
        .to_socket_addrs()
        .map_err(|e| format!("invalid target address {ip}: {e}"))?
        .next()
        .ok_or_else(|| format!("target address {ip} resolved to nothing"))?;
    let mut sock = TcpStream::connect_timeout(&target, CONNECT_TIMEOUT)
        .map_err(|e| format!("TCP connect failed: {e}"))?;
    sock.set_read_timeout(Some(IO_TIMEOUT))
        .map_err(|e| format!("set read timeout failed: {e}"))?;
    sock.set_write_timeout(Some(IO_TIMEOUT))
        .map_err(|e| format!("set write timeout failed: {e}"))?;
    sock.set_nodelay(true).ok();

    let mut input = VecInput::default();
    let mut received_plaintext = Vec::new();
    let mut tls = Stream::new(
        &mut input,
        &mut received_plaintext,
        &mut output,
        &mut conn,
        &mut sock,
    );
    // Complete the handshake before sending any HTTP bytes, so an ECH rejection
    // can never leak a request (or an Authorization header) on the outer channel.
    while tls.conn.is_handshaking() {
        rustls_util::complete_io(
            &mut *tls.sock,
            &mut *tls.input,
            &mut *tls.received_plaintext,
            &mut *tls.output,
            &mut *tls.conn,
        )
            .map_err(|e| format!("TLS handshake failed: {e}"))?;
    }
    let status = tls.conn.side().ech_status();
    if status != EchStatus::Accepted {
        return Ok((Vec::new(), status));
    }

    tls.write_all(request)
        .map_err(|e| format!("TLS write failed: {e}"))?;
    tls.flush()
        .map_err(|e| format!("TLS flush failed: {e}"))?;

    let mut response = Vec::new();
    tls.read_to_end(&mut response)
        .map_err(|e| format!("TLS read failed: {e}"))?;
    Ok((response, status))
}
