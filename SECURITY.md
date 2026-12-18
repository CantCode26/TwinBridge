# Security Policy

## Supported versions

Only the latest `main` branch and the newest release receive security fixes.

## Reporting a vulnerability

Please do not publish an exploitable issue publicly with real pairing codes, notification contents, private relay URLs, or device identifiers. Open a minimal GitHub security advisory or contact the repository owner privately, then include:

- affected version and Android version;
- reproduction steps using synthetic test notifications;
- expected and actual security impact;
- any suggested mitigation.

## Security model and known limitations

- The pairing code is a shared secret and derives both the relay topic and AES key. Anyone who learns it can decrypt and forge messages for that pairing. Treat it like a password.
- The default ntfy service is an untrusted transport. Application-layer AES-GCM protects notification contents, but traffic metadata remains visible to the relay and network operator.
- Local-network discovery broadcasts the custom device name, LAN address, TCP port, and a truncated pairing fingerprint in plaintext on the local network.
- Files are encrypted in transit and authenticated per chunk, but they are stored unencrypted in the receiving phone's Downloads directory.
- The current design has not undergone an independent security audit. For higher-assurance use, replace shared-code pairing with QR-based public-key exchange and Android Keystore-backed keys.
