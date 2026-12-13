package kr.civicatlas;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.*;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.server.ResponseStatusException;

@Configuration(proxyBeanMethods = false)
class Access {
  @Bean
  PasswordEncoder passwordEncoder() {
    return new Pbkdf2PasswordEncoder(
        "", 16, 600_000, Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);
  }

  @Bean
  SecurityFilterChain security(HttpSecurity http, Accounts accounts) throws Exception {
    // Keep Spring Security's session-bound CSRF token and fixation protection.
    http.requestCache(cache -> cache.disable())
        .headers(headers -> headers.cacheControl(c -> c.disable()))
        .authorizeHttpRequests(
            auth -> {
              auth.requestMatchers(
                      "/login.html",
                      "/login.js",
                      "/access.css",
                      "/mark.svg",
                      "/fonts/**",
                      "/api/session",
                      "/error")
                  .permitAll();
              if (accounts.isTeam()) {
                auth.requestMatchers(HttpMethod.POST, "/api/enroll")
                    .permitAll()
                    .requestMatchers("/api/admin/**")
                    .hasRole("ADMIN")
                    .requestMatchers("/api/password")
                    .authenticated()
                    .requestMatchers(HttpMethod.GET, "/**")
                    .authenticated()
                    .anyRequest()
                    .hasAnyRole("OPERATOR", "ADMIN");
              } else {
                auth.requestMatchers("/api/admin/**", "/api/enroll", "/api/password", "/login")
                    .denyAll()
                    .anyRequest()
                    .permitAll();
              }
            })
        .addFilterBefore(new SessionCheck(accounts), UsernamePasswordAuthenticationFilter.class)
        .exceptionHandling(
            errors ->
                errors.authenticationEntryPoint(
                    (req, res, exception) -> {
                      if (req.getRequestURI().startsWith("/api/")) res.setStatus(401);
                      else res.sendRedirect("/login.html");
                    }));
    if (accounts.isTeam())
      http.formLogin(
              form ->
                  form.loginPage("/login.html")
                      .loginProcessingUrl("/login")
                      .successHandler((request, response, auth) -> response.setStatus(204))
                      .failureHandler((request, response, exception) -> response.setStatus(401)))
          .logout(
              logout ->
                  logout
                      .logoutUrl("/logout")
                      .logoutSuccessHandler((req, res, auth) -> res.setStatus(204)));
    return http.build();
  }

  // One desk normally serves a small group through SSH, often sharing an IP.
  // Bound expensive authentication requests without persisting submitted IDs.
  static class SessionCheck extends OncePerRequestFilter {
    private final Accounts accounts;
    private long epoch = System.nanoTime();
    private int hits = 0;
    private final Map<String, Integer> names = new HashMap<>();

    SessionCheck(Accounts accounts) {
      this.accounts = accounts;
    }

    private synchronized boolean allowed(String name) {
      long now = System.nanoTime();
      if (now - epoch >= TimeUnit.MINUTES.toNanos(1)) {
        epoch = now;
        names.clear();
        hits = 0;
      }
      return ++hits <= 60
          && (name == null || (name.length() <= 32 && names.merge(name, 1, Integer::sum) <= 10));
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest req, HttpServletResponse res, FilterChain chain)
        throws IOException, ServletException {
      if (accounts.isTeam()) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof Accounts.Operator op) {
          var operator = accounts.active(op.getUsername());
          if (operator.isEmpty() || operator.get().revision() != op.revision) {
            new SecurityContextLogoutHandler().logout(req, res, auth);
            if (req.getRequestURI().startsWith("/api/")) res.setStatus(401);
            else res.sendRedirect("/login.html");
            return;
          }
        }
        String path = req.getRequestURI();
        if ("POST".equals(req.getMethod())
            && Set.of("/login", "/api/enroll", "/api/password").contains(path)
            && !allowed(path.equals("/login") ? req.getParameter("username") : null)) {
          res.setHeader("Retry-After", "60");
          res.setStatus(429);
          return;
        }
      }
      chain.doFilter(req, res);
    }
  }
}

@RestController
@RequestMapping("/api")
class Members {
  private final Accounts accounts;

  Members(Accounts accounts) {
    this.accounts = accounts;
  }

  record Session(
      boolean team,
      String login,
      String displayName,
      String privilege,
      String token,
      String header) {}

  static class Registration {
    public String login;
    public String code;
    public String password;
  }

  static class PasswordChange {
    public String current;
    public String password;
  }

  @GetMapping("/session")
  Session current(CsrfToken token, Authentication auth) {
    String csrf = token.getToken();
    if (!accounts.isTeam())
      return new Session(false, "demo", "시연", "OPERATOR", csrf, token.getHeaderName());
    if (auth == null) return new Session(true, null, null, null, csrf, token.getHeaderName());
    var user =
        accounts
            .active(auth.getName())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
    return new Session(
        true, user.login(), user.displayName(), user.privilege(), csrf, token.getHeaderName());
  }

  @PostMapping("/enroll")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void enroll(@RequestBody Registration request) {
    accounts.enroll(request.login, request.code, request.password);
  }

  @PostMapping("/password")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void password(
      @RequestBody PasswordChange input,
      HttpServletRequest req,
      HttpServletResponse res,
      Authentication auth) {
    accounts.password(input.current, input.password);
    new SecurityContextLogoutHandler().logout(req, res, auth);
  }

  @GetMapping("/admin/team")
  Map<String, ?> members() {
    return Map.of("users", accounts.list(), "history", accounts.events());
  }

  @PostMapping("/admin/team")
  @ResponseStatus(HttpStatus.CREATED)
  Accounts.Ticket invite(@RequestBody Accounts.Invite invite) {
    return accounts.invite(invite);
  }

  @PatchMapping("/admin/team/{login}")
  ResponseEntity<Accounts.Ticket> edit(
      @PathVariable String login, @RequestBody Accounts.Edit change) {
    return accounts
        .change(login, change)
        .map(ResponseEntity::ok)
        .orElse(ResponseEntity.noContent().build());
  }
}
