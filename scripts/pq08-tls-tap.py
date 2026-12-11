#!/usr/bin/env python3
"""Transparent TLS tap that shows the offered and negotiated key-exchange group.

Point a client at this listener and the tap forwards the bytes to the relay
without terminating TLS, so the client's certificate pin and the relay's
certificate are untouched. It parses only the plaintext handshake messages:
the ClientHello `supported_groups`/`key_share` extensions and the ServerHello
`key_share` selection. One line per connection is printed and appended to the
log file.

This is how PQ-08 proves what the Android client actually offered when the
platform exposes no per-session group API:

    # relay on 127.0.0.1:9450, emulator reaches the host as 10.0.2.2
    scripts/pq08-tls-tap.py --listen 127.0.0.1:9451 --upstream 127.0.0.1:9450

    scripts/android-pq08-probe.sh https://10.0.2.2:9451 <sha256-pin>

Only handshake metadata is inspected; application data is forwarded verbatim.
"""
import argparse
import socket
import struct
import threading

GROUP_NAMES = {
    0x0017: "secp256r1",
    0x0018: "secp384r1",
    0x0019: "secp521r1",
    0x001D: "x25519",
    0x001E: "x448",
    0x11EC: "X25519MLKEM768",
    0x6399: "X25519Kyber768Draft00",
}
CIPHER_NAMES = {
    0x1301: "TLS_AES_128_GCM_SHA256",
    0x1302: "TLS_AES_256_GCM_SHA384",
    0x1303: "TLS_CHACHA20_POLY1305_SHA256",
}


def u16(data, offset):
    return struct.unpack("!H", data[offset:offset + 2])[0]


def u24(data, offset):
    return (data[offset] << 16) | (data[offset + 1] << 8) | data[offset + 2]


def group_name(group):
    return f"{GROUP_NAMES.get(group, 'unknown')}(0x{group:04x})"


def parse_client_hello(body):
    offset = 2 + 32
    session_id_len = body[offset]
    offset += 1 + session_id_len
    cipher_suites_len = u16(body, offset)
    offset += 2 + cipher_suites_len
    compression_len = body[offset]
    offset += 1 + compression_len
    extensions_len = u16(body, offset)
    offset += 2
    end = min(offset + extensions_len, len(body))
    groups, shares, versions, sni = [], [], [], None
    while offset + 4 <= end:
        extension_type, extension_len = struct.unpack("!HH", body[offset:offset + 4])
        offset += 4
        extension = body[offset:offset + extension_len]
        if extension_type == 0x000A and len(extension) >= 2:
            count = u16(extension, 0)
            groups = [
                u16(extension, 2 + 2 * index)
                for index in range(count)
                if 2 + 2 * index + 2 <= len(extension)
            ]
        elif extension_type == 0x0033 and len(extension) >= 2:
            count = u16(extension, 0)
            position = 2
            for _ in range(count):
                if position + 4 > len(extension):
                    break
                group, length = struct.unpack("!HH", extension[position:position + 4])
                shares.append((group, length))
                position += 4 + length
        elif extension_type == 0x002B and len(extension) >= 1:
            count = extension[0]
            versions = [
                u16(extension, 1 + 2 * index)
                for index in range(count)
                if 2 + 2 * index <= len(extension)
            ]
        elif extension_type == 0x0000 and len(extension) >= 2:
            sni = extension[2:].decode("utf-8", "replace")
        offset += extension_len
    return (
        "CLIENT_HELLO offered_groups=[{}] key_shares=[{}] supported_versions=[{}] sni={}".format(
            ", ".join(group_name(group) for group in groups),
            ", ".join(f"{group_name(group)} share={length}B" for group, length in shares),
            ", ".join(f"0x{version:04x}" for version in versions),
            sni,
        )
    )


def parse_server_hello(body):
    offset = 2 + 32
    session_id_len = body[offset]
    offset += 1 + session_id_len
    cipher = u16(body, offset)
    offset += 2
    compression = body[offset]
    offset += 1
    extensions_len = u16(body, offset)
    offset += 2
    end = min(offset + extensions_len, len(body))
    group = None
    version = 0x0303
    while offset + 4 <= end:
        extension_type, extension_len = struct.unpack("!HH", body[offset:offset + 4])
        offset += 4
        extension = body[offset:offset + extension_len]
        if extension_type == 0x0033 and len(extension) >= 4:
            group = u16(extension, 0)
        elif extension_type == 0x002B and len(extension) == 2:
            version = u16(extension, 0)
        offset += extension_len
    return (
        "SERVER_HELLO version=0x{:04x} cipher={} key_exchange_group={} compression=0x{:02x}".format(
            version,
            CIPHER_NAMES.get(cipher, f"0x{cipher:04x}"),
            group_name(group) if group is not None else "none",
            compression,
        )
    )


def handshake_message(buffer, message_type):
    """Returns the handshake body once one full TLS record is buffered."""
    if len(buffer) < 5 or buffer[0] != 0x16:
        return None
    record_len = u16(buffer, 3)
    if len(buffer) < 5 + record_len:
        return None
    record = buffer[5:5 + record_len]
    if len(record) < 4 or record[0] != message_type:
        return None
    body_len = u24(record, 1)
    if len(record) < 4 + body_len:
        return None
    return record[4:4 + body_len]


def pump(source, destination, parser, message_type, connection_id, log_path):
    buffer = b""
    parsed = False
    try:
        while True:
            data = source.recv(65536)
            if not data:
                break
            if not parsed:
                buffer += data
                body = handshake_message(buffer, message_type)
                if body is not None:
                    line = f"conn {connection_id} {parser(body)}"
                    print(line, flush=True)
                    with open(log_path, "a", encoding="utf-8") as log:
                        log.write(line + "\n")
                    parsed = True
            destination.sendall(data)
    except OSError:
        pass
    finally:
        try:
            destination.shutdown(socket.SHUT_WR)
        except OSError:
            pass


def handle(client, upstream_address, connection_id, log_path):
    upstream = socket.create_connection(upstream_address, timeout=10)
    client_thread = threading.Thread(
        target=pump,
        args=(client, upstream, parse_client_hello, 0x01, connection_id, log_path),
        daemon=True,
    )
    server_thread = threading.Thread(
        target=pump,
        args=(upstream, client, parse_server_hello, 0x02, connection_id, log_path),
        daemon=True,
    )
    client_thread.start()
    server_thread.start()
    client_thread.join()
    server_thread.join()
    client.close()
    upstream.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--listen", default="127.0.0.1:9451")
    parser.add_argument("--upstream", default="127.0.0.1:9450")
    parser.add_argument("--log", default="/tmp/pq08-tap.log")
    args = parser.parse_args()
    listen_host, listen_port = args.listen.rsplit(":", 1)
    upstream_host, upstream_port = args.upstream.rsplit(":", 1)
    server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    server.bind((listen_host, int(listen_port)))
    server.listen(16)
    print(
        f"tap listening on {args.listen} -> {args.upstream}, log {args.log}",
        flush=True,
    )
    connection_id = 0
    while True:
        client, _ = server.accept()
        connection_id += 1
        threading.Thread(
            target=handle,
            args=(client, (upstream_host, int(upstream_port)), connection_id, args.log),
            daemon=True,
        ).start()


if __name__ == "__main__":
    main()
