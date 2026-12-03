package md.utm.demo.mcp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Bearer-token check for the MCP endpoint. The Spring AI starter adds no
 * authentication, and on AWS /mcp is public through API Gateway.
 * <p>
 * The token comes from {@code app.mcp.token} (env MCP_TOKEN; on ECS from SSM
 * Parameter Store). Without one every MCP request is refused: fail closed.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class McpAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(McpAuthFilter.class);
    private static final String BEARER = "Bearer ";

    private final String endpoint;
    private final byte[] token;

    public McpAuthFilter(@Value("${spring.ai.mcp.server.streamable-http.mcp-endpoint:/mcp}") String endpoint,
                         @Value("${app.mcp.token:}") String token) {
        this.endpoint = endpoint;
        this.token = token.isBlank() ? null : token.strip().getBytes(StandardCharsets.UTF_8);
        if (this.token == null) {
            log.warn("app.mcp.token (MCP_TOKEN) is not set: {} refuses every request", endpoint);
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.equals(endpoint) && !path.startsWith(endpoint + "/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (authorized(request.getHeader(HttpHeaders.AUTHORIZATION))) {
            chain.doFilter(request, response);
            return;
        }
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
    }

    private boolean authorized(String header) {
        if (token == null || header == null || !header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return false;
        }
        byte[] presented = header.substring(BEARER.length()).strip().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(token, presented); // constant time
    }
}
