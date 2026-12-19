# Security policy

LanDrop runs an HTTPS server on your desktop, so security reports are very welcome.

## Reporting a vulnerability

Please report it privately through GitHub: **Security → Report a vulnerability** on this repository.
Don't open a public issue for it.

Include what you found, how to reproduce it, and which version or commit you tested. I'll reply as soon as I can,
and I'll credit you in the fix unless you'd rather not be named.

## Scope

The design and its assumptions are described in the README's [Security model](README.md#security-model).
Reports about any of these are in scope:

- Reaching the desktop server from outside the local network, or without a valid pairing.
- Getting around certificate pinning, the per-phone tokens or the pairing codes.
- Reading or changing items, files or the audit log without being paired.
- Writing files outside the inbox, or crashing or exhausting the desktop through the server.

LanDrop is a personal project with no paid support, and only the latest commit on `main` gets fixes.
