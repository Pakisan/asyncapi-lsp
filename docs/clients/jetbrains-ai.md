# JetBrains AI: Air and Junie

This page is about JetBrains' AI agents, **JetBrains Air** and **Junie**, not the JetBrains IDEs themselves. For
AsyncAPI support in IntelliJ IDEA and the other JetBrains IDEs, use the AsyncAPI plugin from the
[JetBrains Marketplace](https://plugins.jetbrains.com/search?search=asyncapi), which provides the same features natively.

## Short answer: no supported way to plug this server in

As of December 2026, neither product documents a way for users to add a custom language server:

- **JetBrains Air** uses language servers internally for the languages it supports, and that set is fixed. Its
  documentation describes user configuration for agents (ACP), MCP servers and skills, but not for language servers.
- **Junie** (in Air, in the IDEs, and the Junie CLI) has no language-server configuration in its documentation. It
  mentions the Language Server Protocol only to explain what the Agent Client Protocol is.

So there is no `asyncapi` entry to write for either product, and this page does not invent one. If JetBrains adds custom
language servers, this page will be updated. Please open an issue if you see that before we do.

## The closest supported options

1. **Run the agent in a JetBrains IDE that has the AsyncAPI plugin.** Air in the IDEs and Junie in the IDE work against
   the IDE's own code intelligence. Air's documentation says its IDE tools give agents code search, inspections and
   refactorings for the project. With the AsyncAPI plugin installed, AsyncAPI files are among what the IDE analyses,
   though we have not checked which of the plugin's results reach the agent.
2. **Use an agent that loads language servers, inside Air.** Air can run other agents over ACP, Claude Code among them.
   Claude Code loads this server through its plugin system: set it up as in [Claude Code](claude-code.md). Whether a
   plugin installed in your Claude Code configuration is also active when Claude Code runs as an agent inside Air
   depends on how Air starts it. We have not verified this, so check `/plugin` in that session.
3. **Validate from the command line.** Any agent that can run commands can run the
   [AsyncAPI CLI](https://www.asyncapi.com/tools/cli) (`asyncapi validate asyncapi.yaml`) for the same specification
   checks, though without this server's `$ref` and workspace-wide rules.

## Sources

- JetBrains Air documentation: <https://www.jetbrains.com/help/air/>
- Junie documentation: <https://junie.jetbrains.com/docs/>
