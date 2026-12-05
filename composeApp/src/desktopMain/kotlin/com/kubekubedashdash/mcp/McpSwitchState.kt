package com.kubekubedashdash.mcp

/** The accessible name of the Settings switch that turns the MCP server on (the UI smoke finds it by it). */
const val MCP_SWITCH_DESCRIPTION = "MCP server"

/**
 * What the Settings switch shows: the "MCP enabled" preference and the server's [McpStatus],
 * paired in [mcpSwitchState] only. Every consumer branches on this, exhaustively.
 */
sealed interface McpSwitchState {
    data object Disabled : McpSwitchState

    /** Enabled, not running yet: the switch writes the preference at once, the server follows off the UI thread. */
    data object Starting : McpSwitchState

    data class Running(val endpoint: McpEndpoint) : McpSwitchState

    data class Failed(val port: Int) : McpSwitchState
}

fun mcpSwitchState(enabled: Boolean, status: McpStatus): McpSwitchState = when {
    !enabled -> McpSwitchState.Disabled

    else -> when (status) {
        McpStatus.Stopped -> McpSwitchState.Starting
        is McpStatus.Running -> McpSwitchState.Running(status.endpoint)
        is McpStatus.Failed -> McpSwitchState.Failed(status.port)
    }
}

/** The text beside the switch. */
val McpSwitchState.label: String
    get() = when (this) {
        McpSwitchState.Disabled -> "Disabled"
        McpSwitchState.Starting -> "Starting…"
        is McpSwitchState.Running -> endpoint.label
        is McpSwitchState.Failed -> "Could not start on port $port. Is another program using it?"
    }
