use std::fs;

use zed_extension_api::{
    self as zed, serde_json::json, serde_json::Value, settings::LspSettings, LanguageServerId, Result, Worktree,
};

/// The repository whose GitHub releases carry the server jar.
const REPOSITORY: &str = "Pakisan/asyncapi-lsp";
/// Prefix of the release asset and of the directory it is downloaded to: `asyncapi-lsp-server-<version>.jar`.
const SERVER_PREFIX: &str = "asyncapi-lsp-server-";

#[derive(Default)]
struct AsyncAPIExtension {
    /// The jar found or downloaded in this session, relative to the extension's working directory.
    cached_jar: Option<String>,
}

impl AsyncAPIExtension {
    fn settings(language_server_id: &LanguageServerId, worktree: &Worktree) -> Option<LspSettings> {
        LspSettings::for_worktree(language_server_id.as_ref(), worktree).ok()
    }

    /// The server jar: the one already found, else the latest GitHub release (pre-releases included), downloaded once
    /// per version into `asyncapi-lsp-server-<version>/`. Offline, the newest jar downloaded before is used.
    fn server_jar(&mut self, language_server_id: &LanguageServerId) -> Result<String> {
        if let Some(jar) = &self.cached_jar {
            if fs::metadata(jar).is_ok_and(|stat| stat.is_file()) {
                return Ok(jar.clone());
            }
        }

        zed::set_language_server_installation_status(language_server_id, &zed::LanguageServerInstallationStatus::CheckingForUpdate);
        let release = match Self::latest_release() {
            Ok(release) => release,
            Err(error) => {
                return match Self::downloaded_jars().pop() {
                    Some(jar) => {
                        zed::set_language_server_installation_status(language_server_id, &zed::LanguageServerInstallationStatus::None);
                        self.cached_jar = Some(jar.clone());
                        Ok(jar)
                    }
                    None => Err(format!("AsyncAPI: could not look up the latest release of {REPOSITORY}: {error}")),
                };
            }
        };

        let version = release.version.trim_start_matches('v').to_string();
        let asset_name = format!("{SERVER_PREFIX}{version}.jar");
        let directory = format!("{SERVER_PREFIX}{version}");
        let jar = format!("{directory}/{asset_name}");

        if !fs::metadata(&jar).is_ok_and(|stat| stat.is_file()) {
            let asset = release
                .assets
                .iter()
                .find(|asset| asset.name == asset_name)
                .ok_or_else(|| format!("AsyncAPI: release {} of {REPOSITORY} has no {asset_name}", release.version))?;
            zed::set_language_server_installation_status(language_server_id, &zed::LanguageServerInstallationStatus::Downloading);
            fs::create_dir_all(&directory).map_err(|error| format!("AsyncAPI: could not create {directory}: {error}"))?;
            zed::download_file(&asset.download_url, &jar, zed::DownloadedFileType::Uncompressed)
                .map_err(|error| format!("AsyncAPI: could not download {asset_name}: {error}"))?;

            // Older versions are no longer needed.
            for old in Self::downloaded_directories().into_iter().filter(|name| *name != directory) {
                fs::remove_dir_all(&old).ok();
            }
        }

        zed::set_language_server_installation_status(language_server_id, &zed::LanguageServerInstallationStatus::None);
        self.cached_jar = Some(jar.clone());
        Ok(jar)
    }

    /// The newest release, stable or pre-release: Zed looks up one kind at a time, so both are asked and compared.
    fn latest_release() -> Result<zed::GithubRelease> {
        let lookup = |pre_release| zed::latest_github_release(REPOSITORY, zed::GithubReleaseOptions { require_assets: true, pre_release });
        match (lookup(false), lookup(true)) {
            (Ok(stable), Ok(pre)) => Ok(if version_key(&pre.version) > version_key(&stable.version) { pre } else { stable }),
            (Ok(release), Err(_)) | (Err(_), Ok(release)) => Ok(release),
            (Err(error), Err(_)) => Err(error),
        }
    }

    /// `asyncapi-lsp-server-<version>` directories in the extension's working directory.
    fn downloaded_directories() -> Vec<String> {
        fs::read_dir(".")
            .map(|entries| {
                entries
                    .flatten()
                    .filter(|entry| entry.file_type().is_ok_and(|kind| kind.is_dir()))
                    .filter_map(|entry| entry.file_name().into_string().ok())
                    .filter(|name| name.starts_with(SERVER_PREFIX))
                    .collect()
            })
            .unwrap_or_default()
    }

    /// Jars downloaded earlier, oldest first by name.
    fn downloaded_jars() -> Vec<String> {
        let mut jars: Vec<String> = Self::downloaded_directories()
            .into_iter()
            .map(|directory| format!("{directory}/{directory}.jar"))
            .filter(|jar| fs::metadata(jar).is_ok_and(|stat| stat.is_file()))
            .collect();
        jars.sort();
        jars
    }
}

/// Orders `1.2.3`, `v1.2.3-rc.4`: by the numbers, a pre-release before its release, then by the pre-release's number.
fn version_key(version: &str) -> (Vec<u64>, bool, u64) {
    let version = version.trim_start_matches('v');
    let (core, pre) = version.split_once('-').map_or((version, None), |(core, pre)| (core, Some(pre)));
    let numbers = core.split('.').map(|part| part.parse().unwrap_or(0)).collect();
    let pre_number = pre.and_then(|pre| pre.rsplit('.').next()).and_then(|n| n.parse().ok()).unwrap_or(0);
    (numbers, pre.is_none(), pre_number)
}

impl zed::Extension for AsyncAPIExtension {
    fn new() -> Self {
        Self::default()
    }

    /// Runs `java -jar asyncapi-lsp-server-<version>.jar` over stdio, the jar downloaded from the GitHub releases.
    ///
    /// `binary.path` replaces the whole command; `binary.arguments` without a `path` are JVM options put before `-jar`:
    ///
    /// ```json
    /// "lsp": { "asyncapi-language-server": { "binary": {
    ///     "path": "/path/to/java", "arguments": ["-jar", "/path/to/asyncapi-lsp-server.jar"] } } }
    /// ```
    fn language_server_command(&mut self, language_server_id: &LanguageServerId, worktree: &Worktree) -> Result<zed::Command> {
        let binary = Self::settings(language_server_id, worktree).and_then(|settings| settings.binary);
        let env = binary.as_ref().and_then(|b| b.env.clone()).map(|env| env.into_iter().collect()).unwrap_or_default();

        if let Some(path) = binary.as_ref().and_then(|b| b.path.clone()) {
            let args = binary.and_then(|b| b.arguments).unwrap_or_default();
            return Ok(zed::Command { command: path, args, env });
        }

        let java = worktree
            .which("java")
            .ok_or_else(|| "AsyncAPI: `java` (21+) was not found on PATH; set lsp.asyncapi-language-server.binary.path".to_string())?;
        let jar = self.server_jar(language_server_id)?;
        // The server runs in the worktree, so the jar is passed by its absolute path.
        let jar = std::env::current_dir()
            .map(|dir| dir.join(&jar).to_string_lossy().into_owned())
            .unwrap_or(jar);
        let mut args = binary.and_then(|b| b.arguments).unwrap_or_default();
        args.extend(["-jar".to_string(), jar]);
        Ok(zed::Command { command: java, args, env })
    }

    fn language_server_initialization_options(
        &mut self,
        language_server_id: &LanguageServerId,
        worktree: &Worktree,
    ) -> Result<Option<Value>> {
        Ok(Self::settings(language_server_id, worktree).and_then(|settings| settings.initialization_options))
    }

    /// Answers the server's `workspace/configuration` request for the `asyncapi` section.
    fn language_server_workspace_configuration(
        &mut self,
        language_server_id: &LanguageServerId,
        worktree: &Worktree,
    ) -> Result<Option<Value>> {
        let settings = Self::settings(language_server_id, worktree)
            .and_then(|settings| settings.settings)
            .unwrap_or_else(|| json!({}));
        // Accept both `{ "asyncapi": { … } }` and the bare section.
        Ok(Some(if settings.get("asyncapi").is_some() { settings } else { json!({ "asyncapi": settings }) }))
    }
}

zed::register_extension!(AsyncAPIExtension);

#[cfg(test)]
mod tests {
    use super::version_key;

    #[test]
    fn orders_versions() {
        assert!(version_key("v1.0.0") > version_key("v1.0.0-rc.2"));
        assert!(version_key("v1.0.0-rc.10") > version_key("v1.0.0-rc.2"));
        assert!(version_key("1.1.0-rc.1") > version_key("v1.0.0"));
        assert!(version_key("1.0.10") > version_key("1.0.9"));
    }
}
