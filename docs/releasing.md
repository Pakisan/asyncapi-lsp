# Releasing

A release publishes, on a GitHub release of [Pakisan/asyncapi-lsp](https://github.com/Pakisan/asyncapi-lsp/releases)
tagged `v<version>`:

| asset | what it is |
|-------|-----------|
| `asyncapi-lsp-server-<version>.jar` | the server; runs on any Java 21+ |
| `asyncapi-lsp-<extension-version>.vsix` | the VS Code extension, with the jar bundled |
| `checksums_sha256.txt` | SHA-256 of every asset |
| `*.asc` | armored PGP signature of every asset and of the checksums |

[JReleaser](https://jreleaser.org) does the work, configured in `server/build.gradle.kts`. The same configuration runs
from a developer's machine and from the `release` GitHub Actions workflow. Versions with `-alpha.N`, `-beta.N`,
`-eap.N` or `-rc.N` are published as GitHub pre-releases. JReleaser does not generate release notes (its changelog is
disabled in `server/build.gradle.kts`): it creates the release with an empty body, and the notes are written by hand on
GitHub afterwards, see [Release notes and changelog](#release-notes-and-changelog).

The Zed extension and the Claude Code plugin download the jar from these releases, so publish the GitHub release first.

## 1. Prepare the version

Bump the version everywhere it is written, and commit:

| file | field |
|------|-------|
| `server/build.gradle.kts` | the default in `version = providers.gradleProperty("asyncapi.lsp.version").getOrElse("…")` |
| `vscode-extension/package.json` | `version` (Marketplace versions are `major.minor.patch` only, so this one has no `-rc.N`) |
| `zed-extension/extension.toml` and `zed-extension/Cargo.toml` | `version` |
| `claude-plugin/.claude-plugin/plugin.json` | `version` |
| `claude-plugin/scripts/asyncapi-lsp` | `VERSION=`: the server release the plugin downloads |

## Release notes and changelog

Two texts describe a release, both written by hand:

- **[`CHANGELOG.md`](../CHANGELOG.md)**, in [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) format. During
  development, entries go under `## [Unreleased]`, written for users, not copied from commits. Before a release, move
  them into a new `## [<version>] - <YYYY-MM-DD>` section (the day the release is cut), and update the comparison links
  at the bottom (`[Unreleased]` compares `v<version>...HEAD`; the new version links to the previous tag, or to
  `releases/tag/v<version>` for the first one).
- **The GitHub release text**: a short, user-facing summary (highlights, install links, how to verify downloads, known
  limitations, a link to the changelog section). Draft it in `docs/release-notes/<version>.md`, in the repository, so it is
  reviewed with the rest. JReleaser creates the release with an empty body; paste the draft into it on GitHub (the
  release's **Edit** button) once the release exists. The draft's links are absolute and point at the `v<version>` tag,
  because relative links do not work in a release.

## 2. A release PGP key (once)

Create a signing key dedicated to releases and keep it out of the repository:

```bash
gpg --full-generate-key                      # e.g. ed25519, "AsyncAPI LSP releases <your address>"
gpg --list-secret-keys --keyid-format=long   # note the key id
gpg --armor --export <key-id> > public.asc
gpg --armor --export-secret-keys <key-id> > secret.asc   # for CI secrets only; delete it afterwards
```

Publish the public key so users can verify downloads: upload it to a key server (for example
`gpg --keyserver keys.openpgp.org --send-keys <key-id>`) and list its fingerprint below.

| release key | fingerprint |
|-------------|-------------|
| _not yet published_ | _add it with the first signed release_ |

## 3a. Release from your machine

Credentials come from the environment (or from `~/.jreleaser/config.toml`, which JReleaser also reads); never put them in
the repository.

```bash
export JRELEASER_GITHUB_TOKEN=<token with contents: read/write on the repository>
export JRELEASER_GPG_PASSPHRASE=<passphrase of the release key>
# Optional: hand the key over in memory instead of using the local gpg agent
# export JRELEASER_GPG_PUBLIC_KEY="$(cat public.asc)" JRELEASER_GPG_SECRET_KEY="$(cat secret.asc)"
```

Signing is on only when `JRELEASER_GPG_PASSPHRASE` is set. With `JRELEASER_GPG_SECRET_KEY` set the key is read from the
environment; otherwise JReleaser calls your local `gpg`, which must hold the key.

Build what is released, check the configuration, dry-run, then release:

```bash
cd server
./gradlew build shadowJar
(cd ../vscode-extension && npm ci && npx @vscode/vsce package)

./gradlew jreleaserConfig
./gradlew jreleaserFullRelease -Pasyncapi.lsp.dryrun=true   # everything except creating/uploading
./gradlew jreleaserFullRelease
```

Add `-Pasyncapi.lsp.version=<version>` to every command to release a version other than the default. A dry run still
needs `JRELEASER_GITHUB_TOKEN` to be set, but any value will do. Output (checksums, signatures, `trace.log`)
is under `server/build/jreleaser/`.

## 3b. Release from GitHub Actions

Repository secrets (Settings → Secrets and variables → Actions), by name:

| secret | used for |
|--------|----------|
| `JRELEASER_GITHUB_TOKEN` | creating the release and the tag (a fine-grained token with contents: read/write on this repository) |
| `JRELEASER_GPG_PUBLIC_KEY` | contents of `public.asc` |
| `JRELEASER_GPG_SECRET_KEY` | contents of `secret.asc` |
| `JRELEASER_GPG_PASSPHRASE` | its passphrase |
| `VSCE_PAT` | optional: Visual Studio Marketplace token (see below) |
| `OVSX_PAT` | optional: Open VSX token (see below) |

Optional repository variable: `VSCE_TRUSTED_PUBLISHING=true` publishes to the Marketplace with Trusted Publishing
(OIDC) instead of `VSCE_PAT`.

Then: Actions → **release** → **Run workflow**, with

- `version`: for example `1.0.0-rc.1` or `1.0.0`;
- `dryrun`: leave it on for the first run and read the job log and the `jreleaser` artifact; run again with it off to
  publish.

The workflow builds and tests the server, smoke-tests the jar over stdio, packages the VSIX, and hands both to JReleaser,
which releases exactly those files. When `dryrun` is off, it then publishes the VSIX to the Marketplace and Open VSX,
each only if its credential is configured.

## 4. VS Code Marketplace and Open VSX

The extension's `publisher` is `asyncapi` (in `vscode-extension/package.json`); publishing needs access to that publisher
on both stores. See [Publishing Extensions](https://code.visualstudio.com/api/working-with-extensions/publishing-extension).

- **Visual Studio Marketplace.** The publisher is managed at <https://marketplace.visualstudio.com/manage>. Prefer
  Trusted Publishing from GitHub Actions: add a Trusted Publishing policy for this repository and workflow on the
  publisher's page, then set `VSCE_TRUSTED_PUBLISHING=true`. Microsoft retires global Azure DevOps personal access tokens
  on 1 December 2026, so a `VSCE_PAT` (scope **Marketplace: Manage**) may no longer be accepted.
  By hand: `npx @vscode/vsce publish --packagePath asyncapi-lsp-<version>.vsix`.
- **Open VSX** (used by Cursor, Qoder, VSCodium and others). Create an access token in your open-vsx.org profile
  (Settings → Access Tokens), store it as `OVSX_PAT`, and once create the namespace:
  `npx ovsx create-namespace asyncapi -p <token>`. By hand: `npx ovsx publish asyncapi-lsp-<version>.vsix -p <token>`.

A server pre-release publishes the extension as a pre-release (`--pre-release`) in both stores.

## 5. Zed extension

The Zed extension downloads the newest jar from GitHub releases, so it needs a new version only when `zed-extension/`
changes. To publish one ([Zed: publishing extensions](https://zed.dev/docs/extensions/developing-extensions)):

1. Fork [zed-industries/extensions](https://github.com/zed-industries/extensions), clone it, and run
   `git submodule init && git submodule update`.
2. The first time, add this repository as a submodule (HTTPS URL):

   ```bash
   git submodule add https://github.com/Pakisan/asyncapi-lsp.git extensions/asyncapi
   ```

   Later, move the submodule to the release commit (`git -C extensions/asyncapi checkout v<version>`).
3. In the top-level `extensions.toml`, the entry points into the subdirectory and repeats `extension.toml`'s version:

   ```toml
   [asyncapi]
   submodule = "extensions/asyncapi"
   path = "zed-extension"
   version = "1.0.0-rc.1"
   ```

4. `pnpm sort-extensions`, commit, and open a pull request (one extension per pull request).

Zed checks that the extension directory itself contains a license file: `zed-extension/LICENSE` (Apache-2.0) is there for
that reason.

## 6. Claude Code plugin

The plugin and its marketplace live in this repository (`.claude-plugin/marketplace.json`, `claude-plugin/`). Users
receive a new version when the default branch changes and they update the marketplace from `/plugin`. Release the server first: the plugin's
launcher downloads `asyncapi-lsp-server-<VERSION>.jar` from the matching GitHub release.

## Checklist

1. Versions bumped (step 1), changes merged.
2. `CHANGELOG.md` updated: `[Unreleased]` entries moved under the new version and date, comparison links fixed.
3. Release notes drafted in `docs/release-notes/<version>.md`.
4. `release` workflow with `dryrun` on: green.
5. `release` workflow with `dryrun` off.
6. Check the GitHub release: jar, VSIX, `checksums_sha256.txt`, `.asc` files; run the
   [verification](verifying-downloads.md) steps once.
7. Paste the release notes draft into the GitHub release, which JReleaser created with an empty body.
8. Zed extension pull request, if `zed-extension/` changed.
