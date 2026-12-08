# Verifying downloads

Every file on a [GitHub release](https://github.com/Pakisan/asyncapi-lsp/releases) has a SHA-256 checksum in
`checksums_sha256.txt` and an armored PGP signature next to it (`<file>.asc`).

## Checksum

Download the file and `checksums_sha256.txt` into one directory, then:

```bash
shasum -a 256 -c checksums_sha256.txt --ignore-missing     # macOS
sha256sum -c checksums_sha256.txt --ignore-missing         # Linux
```

On Windows (PowerShell), compare by eye:

```powershell
Get-FileHash asyncapi-lsp-server-<version>.jar -Algorithm SHA256
```

## Signature

Import the release key once (its fingerprint is listed in [Releasing](releasing.md#2-a-release-pgp-key-once)), then
verify the checksums file and/or the file itself:

```bash
gpg --verify checksums_sha256.txt.asc checksums_sha256.txt
gpg --verify asyncapi-lsp-server-<version>.jar.asc asyncapi-lsp-server-<version>.jar
```

`Good signature` from the release key, with a matching fingerprint, means the file is the one that was released.
