package kr.civicatlas;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.Set;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
class DeskHeaders extends OncePerRequestFilter {
  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    response.setHeader("X-Content-Type-Options", "nosniff");
    response.setHeader("X-Frame-Options", "DENY");
    response.setHeader("Referrer-Policy", "no-referrer");
    response.setHeader(
        "Content-Security-Policy",
        "default-src 'self'; base-uri 'none'; frame-ancestors 'none'; object-src 'none';"
            + " form-action 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'");
    response.setHeader("Cache-Control", "no-store");
    if (!Set.of("localhost", "127.0.0.1", "[::1]", "::1")
        .contains(request.getServerName().toLowerCase(java.util.Locale.ROOT))) {
      response.setStatus(400);
      return;
    }
    String site = request.getHeader("Sec-Fetch-Site");
    if ("cross-site".equals(site) || "same-site".equals(site)) {
      if (!"GET".equals(request.getMethod()) || request.getRequestURI().startsWith("/api/")) {
        response.setStatus(403);
        return;
      }
    }
    if (request.getContentLengthLong() > 65536) {
      response.setStatus(413);
      return;
    }
    chain.doFilter(request, response);
  }
}
