package com.kubekubedashdash.mcp

import java.net.InetAddress
import java.net.ServerSocket

/** A loopback port nothing listens on right now (the MCP tests and the UI smoke bind to it). */
internal fun freeLoopbackPort(): Int = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
