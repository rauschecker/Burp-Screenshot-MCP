package com.burpscreenshot;

import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.EnumSet;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;

final class LocalMcpServer implements AutoCloseable {
    private final Server jetty;
    private final McpSyncServer mcp;

    LocalMcpServer(int port, AtomicReference<String> token, ScreenshotTool tool) throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(LocalMcpServer.class.getClassLoader());
        try {
            var started = start(port, token, tool);
            jetty = started.jetty;
            mcp = started.mcp;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private record Started(Server jetty, McpSyncServer mcp) {
    }

    private static Started start(int port, AtomicReference<String> token, ScreenshotTool tool) throws Exception {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Port must be between 1 and 65535");
        var transport = HttpServletStreamableServerTransportProvider.builder()
                .mcpEndpoint("/mcp").maxRequestSize(64 * 1024).build();
        McpSyncServer mcp = McpServer.sync(transport)
                .serverInfo("burp-screenshot-mcp", "0.1.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
                .toolCall(ScreenshotTool.definition(), (exchange, request) -> tool.call(request.arguments()))
                .build();
        Server jetty = new Server();
        ServerConnector connector = new ServerConnector(jetty);
        connector.setHost("127.0.0.1");
        connector.setPort(port);
        jetty.addConnector(connector);
        ServletContextHandler context = new ServletContextHandler();
        context.setContextPath("/");
        ServletHolder holder = new ServletHolder(transport);
        holder.setAsyncSupported(true);
        context.addServlet(holder, "/mcp");
        Filter filter = (request, response, chain) -> {
            HttpServletRequest http = (HttpServletRequest) request;
            HttpServletResponse out = (HttpServletResponse) response;
            if (!validHost(http.getHeader("Host"), port) || http.getHeader("Origin") != null) {
                out.sendError(403);
                return;
            }
            String authorization = http.getHeader("Authorization");
            byte[] expected = ("Bearer " + token.get()).getBytes(StandardCharsets.UTF_8);
            byte[] actual = authorization == null ? new byte[0] : authorization.getBytes(StandardCharsets.UTF_8);
            if (!MessageDigest.isEqual(expected, actual)) {
                out.setHeader("WWW-Authenticate", "Bearer");
                out.sendError(401);
                return;
            }
            chain.doFilter(request, response);
        };
        var filterHolder = context.addFilter(filter, "/*", EnumSet.of(DispatcherType.REQUEST));
        filterHolder.setAsyncSupported(true);
        jetty.setHandler(context);
        try {
            jetty.start();
        } catch (Exception e) {
            mcp.close();
            jetty.stop();
            throw e;
        }
        return new Started(jetty, mcp);
    }

    static boolean validHost(String host, int port) {
        return ("127.0.0.1:" + port).equalsIgnoreCase(host)
                || ("localhost:" + port).equalsIgnoreCase(host);
    }

    @Override
    public void close() throws Exception {
        try {
            mcp.close();
        } finally {
            jetty.stop();
        }
    }
}
