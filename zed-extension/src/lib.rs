use zed_extension_api::{
    self as zed, serde_json::json, serde_json::Value, settings::LspSettings, LanguageServerId, Result, Worktree,
};

/// Name of the server jar looked up in the extension's working directory when no binary is configured.
const SERVER_JAR: &str = "asyncapi-lsp-server.jar";

struct AsyncAPIExtension;

impl AsyncAPIExtension {
    fn settings(language_server_id: &LanguageServerId, worktree: &Worktree) -> Option<LspSettings> {
        LspSettings::for_worktree(language_server_id.as_ref(), worktree).ok()
    }
}

impl zed::Extension for AsyncAPIExtension {
    fn new() -> Self {
        Self
    }

    /// Runs `java -jar asyncapi-lsp-server.jar` over stdio. Override in `settings.json`:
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
        let jar = std::env::current_dir()
            .map(|dir| dir.join(SERVER_JAR).to_string_lossy().into_owned())
            .unwrap_or_else(|_| SERVER_JAR.to_string());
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
