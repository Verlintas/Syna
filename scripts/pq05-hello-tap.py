#!/usr/bin/env python3
"""TLS-terminating relay stand-in that can answer a v2 client with a v1 hello.

PQ-05 needs a hostile or misbehaving relay to prove the client refuses a
downgrade. This proxy terminates TLS with the relay's **own** certificate and
key, so the client's certificate pin still matches, and rewrites only the
`GET /v1/server` JSON body before sending it back:

    --mode passthrough   forward the relay's answer unchanged (control)
    --mode strip         delete pq_server_pub and pq_hello_sig (a v1 hello to
                         a client that offered pq-signatures)

Everything else is forwarded verbatim to the real relay over TLS. One request
per client connection; the proxy answers with `Connection: close` and a fresh
upstream connection, which is enough for the probe and keeps the code small.

    scripts/pq05-hello-tap.py --listen 127.0.0.1:9451 --upstream 127.0.0.1:9450 \
        --tls-dir /tmp/syna-test/tls --mode strip --log /tmp/pq05-strip.log

The proxy is test tooling only; it is never used by the app or the relay.
"""
import argparse
import json
import socket
import ssl
import threading

PQ_FIELDS = ("pq_server_pub", "pq_hello_sig")


def read_http_request(sock):
    buffer = b""
    while b"\r\n\r\n" not in buffer:
        chunk = sock.recv(65536)
        if not chunk:
            return None
        buffer += chunk
    head, _, rest = buffer.partition(b"\r\n\r\n")
    lines = head.split(b"\r\n")
    method, path, version = lines[0].decode("latin-1").split(" ", 2)
    headers = {}
    for line in lines[1:]:
        name, _, value = line.partition(b":")
        headers[name.strip().lower().decode("latin-1")] = value.strip().decode("latin-1")
    length = int(headers.get("content-length", "0") or 0)
    body = rest
    while len(body) < length:
        chunk = sock.recv(65536)
        if not chunk:
            break
        body += chunk
    return method, path, version, headers, body[:length]


def read_http_response(sock):
    buffer = b""
    while b"\r\n\r\n" not in buffer:
        chunk = sock.recv(65536)
        if not chunk:
            raise OSError("upstream closed before headers")
        buffer += chunk
    head, _, body = buffer.partition(b"\r\n\r\n")
    lines = head.split(b"\r\n")
    version, status = lines[0].decode("latin-1").split(" ", 2)[:2]
    headers = {}
    for line in lines[1:]:
        name, _, value = line.partition(b":")
        headers[name.strip().lower().decode("latin-1")] = value.strip().decode("latin-1")
    if headers.get("transfer-encoding", "").lower() == "chunked":
        raw = body
        while True:
            while b"\r\n" not in raw:
                raw += sock.recv(65536)
            size_line, _, raw = raw.partition(b"\r\n")
            size = int(size_line.split(b";")[0], 16)
            while len(raw) < size + 2:
                raw += sock.recv(65536)
            body += raw[:size]
            raw = raw[size + 2:]
            if size == 0:
                break
    else:
        length = int(headers.get("content-length", "0") or 0)
        while len(body) < length:
            chunk = sock.recv(65536)
            if not chunk:
                break
            body += chunk
        body = body[:length]
    return version, int(status), headers, body


def rewrite(path, mode, body):
    """Returns (body, note). Only GET /v1/server is touched."""
    if mode == "passthrough" or not path.startswith("/v1/server"):
        return body, None
    try:
        document = json.loads(body)
    except ValueError:
        return body, "body was not JSON; left unchanged"
    if not isinstance(document, dict):
        return body, "body was not a JSON object; left unchanged"
    before = {field: len(document.get(field) or "") for field in PQ_FIELDS}
    if mode == "strip":
        for field in PQ_FIELDS:
            document.pop(field, None)
    else:
        raise SystemExit(f"unknown mode {mode}")
    return (
        json.dumps(document, separators=(",", ":")).encode(),
        f"mode={mode} before={before} after_fields={sorted(document)}",
    )


def handle(client, upstream_address, tls_context, mode, log_path, connection_id):
    try:
        client.settimeout(20)
        tls_client = tls_context.wrap_socket(client, server_side=True)
        request = read_http_request(tls_client)
        if request is None:
            return
        method, path, version, headers, body = request
        forward = [f"{method} {path} {version}"]
        for name, value in headers.items():
            if name in ("connection", "content-length", "host"):
                continue
            forward.append(f"{name}: {value}")
        forward.append(f"host: {upstream_address[0]}:{upstream_address[1]}")
        forward.append(f"content-length: {len(body)}")
        forward.append("connection: close")
        payload = ("\r\n".join(forward) + "\r\n\r\n").encode("latin-1") + body

        upstream_context = ssl.create_default_context()
        upstream_context.check_hostname = False
        upstream_context.verify_mode = ssl.CERT_NONE
        with socket.create_connection(upstream_address, timeout=10) as raw_upstream:
            with upstream_context.wrap_socket(
                raw_upstream, server_hostname=upstream_address[0]
            ) as upstream:
                upstream.sendall(payload)
                resp_version, status, resp_headers, resp_body = read_http_response(upstream)

        new_body, note = rewrite(path, mode, resp_body)
        if note:
            line = f"conn {connection_id} {method} {path} {note}"
            print(line, flush=True)
            with open(log_path, "a", encoding="utf-8") as log:
                log.write(line + "\n")
        response_headers = [
            f"HTTP/1.1 {status} {'OK' if status == 200 else 'Status'}",
            f"content-type: {resp_headers.get('content-type', 'application/json')}",
            f"content-length: {len(new_body)}",
            "connection: close",
        ]
        tls_client.sendall(
            ("\r\n".join(response_headers) + "\r\n\r\n").encode("latin-1") + new_body
        )
        tls_client.close()
    except (OSError, ssl.SSLError, ValueError) as failure:
        print(f"conn {connection_id} failed: {failure!r}", flush=True)
    finally:
        try:
            client.close()
        except OSError:
            pass


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--listen", default="127.0.0.1:9451")
    parser.add_argument("--upstream", default="127.0.0.1:9450")
    parser.add_argument("--tls-dir", default="/tmp/syna-test/tls")
    parser.add_argument("--mode", choices=("passthrough", "strip"), default="strip")
    parser.add_argument("--log", default="/tmp/pq05-hello-tap.log")
    args = parser.parse_args()

    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_3
    context.load_cert_chain(
        certfile=f"{args.tls_dir}/cert.pem", keyfile=f"{args.tls_dir}/key.pem"
    )
    listen_host, listen_port = args.listen.rsplit(":", 1)
    upstream_host, upstream_port = args.upstream.rsplit(":", 1)
    upstream_address = (upstream_host, int(upstream_port))

    server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    server.bind((listen_host, int(listen_port)))
    server.listen(16)
    print(
        f"hello tap on {args.listen} -> {args.upstream} mode={args.mode} log={args.log}",
        flush=True,
    )
    connection_id = 0
    while True:
        client, _ = server.accept()
        connection_id += 1
        threading.Thread(
            target=handle,
            args=(client, upstream_address, context, args.mode, args.log, connection_id),
            daemon=True,
        ).start()


if __name__ == "__main__":
    main()
