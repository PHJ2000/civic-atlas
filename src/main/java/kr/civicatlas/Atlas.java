package kr.civicatlas;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

@SpringBootApplication
public class Atlas {
  public static void main(String[] args) {
    try {
      args = Start.before(args);
      if (args == null) return;
    } catch (IllegalArgumentException error) {
      System.err.println("Civic Atlas · " + error.getMessage());
      System.exit(2);
    }
    var app = new SpringApplication(Atlas.class);
    app.addInitializers(
        ctx -> {
          Environment env = ctx.getEnvironment();
          Mode settings = settings(env);
          if (settings.team) {
            try {
              Path destination = Snapshot.dbFile(Path.of(settings.path));
              Snapshot.folder(destination.getParent());
              if (!Files.exists(destination, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                ctx.getBeanFactory().registerSingleton("newLedger", new CreatedFile(destination));
            } catch (java.io.IOException ex) {
              throw new IllegalStateException("장부 폴더에 접근할 수 없습니다.", ex);
            }
          }
          String url =
              settings.team
                  ? "jdbc:h2:file:" + settings.path
                  : "jdbc:h2:mem:atlas_demo;DB_CLOSE_DELAY=-1";
          ctx.getEnvironment()
              .getPropertySources()
              .addFirst(
                  new org.springframework.core.env.MapPropertySource(
                      "launch",
                      Map.of(
                          "spring.datasource.url",
                          url,
                          "atlas.mode",
                          settings.team ? "team" : "demo",
                          "atlas.samples",
                          !settings.team
                              && env.getProperty("atlas.samples", Boolean.class, true))));
        });
    var context = app.run(args);
    var env = context.getEnvironment();
    Start.open(
        env.getRequiredProperty("local.server.port"),
        env.getProperty("atlas.open", Boolean.class, false));
  }

  record CreatedFile(Path path) {}

  record Mode(boolean team, String path) {}

  static Mode settings(Environment env) {
    String file = env.getProperty("atlas.data");
    String mode =
        env.getProperty(
            "atlas.mode",
            file != null || !env.getProperty("atlas.samples", Boolean.class, true)
                ? "team"
                : "demo");
    if (!"demo".equals(mode) && !"team".equals(mode))
      throw new IllegalArgumentException("ATLAS_MODE는 demo 또는 team을 사용하세요.");
    if (!"127.0.0.1".equals(env.getProperty("server.address", "127.0.0.1")))
      throw new IllegalArgumentException("127.0.0.1에서만 시작할 수 있습니다.");
    if ("demo".equals(mode)) {
      if (file != null)
        throw new IllegalArgumentException("데모는 파일 장부를 열 수 없습니다. ATLAS_DATA를 해제하거나 팀 모드를 사용하세요.");
      return new Mode(false, null);
    }
    if (file == null) file = "./data/operations";
    if (file.isBlank()
        || file.endsWith(".mv.db")
        || file.endsWith("/")
        || file.endsWith("\\")
        || file.chars().anyMatch(Character::isISOControl))
      throw new IllegalArgumentException("폴더와 확장자를 제외한 파일 이름을 함께 지정하세요.");
    String path = Path.of(file).toAbsolutePath().normalize().toString();
    if (path.contains(";")) throw new IllegalArgumentException("DB 경로에 세미콜론이 있습니다.");
    return new Mode(true, path);
  }

  @Bean
  ApplicationRunner seedSamples(
      DataSource database, Environment env, Accounts accounts, Optional<CreatedFile> created) {
    return args -> {
      if (accounts.isTeam()) {
        if (created.isPresent()) Snapshot.privateMode(created.get().path());
        if (env.getRequiredProperty("spring.datasource.url").startsWith("jdbc:h2:file:")) {
          var ticket = accounts.initialize(env.getProperty("atlas.recover", ""));
          if (ticket != null) registration(ticket, env);
        }
      } else if (env.getProperty("atlas.samples", Boolean.class, true)) {
        new ResourceDatabasePopulator(
                new ClassPathResource("samples.sql"), new ClassPathResource("drill.sql"))
            .execute(database);
      }
    };
  }

  private static void registration(Accounts.Ticket ticket, Environment env)
      throws java.io.IOException {
    String info =
        "Civic Atlas · 관리자 등록 (20분 이내)%nID = %s%nCODE = %s%n"
            .formatted(ticket.login(), ticket.code());
    String requested = env.getProperty("atlas.ticket-file");
    if (System.console() != null && requested == null) {
      System.console().printf("%n%s브라우저에서 계정 등록을 선택하세요. 코드를 공유하지 마세요.%n", info);
    } else {
      Path dir = Path.of(settings(env).path).getParent();
      Path path;
      if (requested == null) path = Files.createTempFile(dir, "atlas-setup-", ".txt");
      else {
        path = Path.of(requested).toAbsolutePath();
        if (Files.getFileStore(path.getParent()).supportsFileAttributeView("posix"))
          Files.createFile(
              path,
              PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        else Files.createFile(path);
      }
      Files.writeString(
          path, info, StandardOpenOption.WRITE, java.nio.file.LinkOption.NOFOLLOW_LINKS);
      System.out.println("일회용 등록 파일 · " + path + " (20분 이내) · 등록 직후 파일을 삭제하세요.");
    }
  }
}
