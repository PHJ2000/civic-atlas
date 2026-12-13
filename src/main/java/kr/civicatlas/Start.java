package kr.civicatlas;

import java.awt.Desktop;
import java.io.Console;
import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.security.GeneralSecurityException;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

final class Start {
  private Start() {}

  private static final String DEFAULT = "./data/operations";
  private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

  static String[] before(String[] args) {
    if (args.length == 0) return args;
    String action = args[0];
    if (!Set.of("--menu", "--backup", "--restore").contains(action)) return args;
    Console terminal = System.console();
    if (terminal == null) throw new IllegalArgumentException("실행 메뉴와 암호 백업은 대화형 터미널에서 사용하세요.");
    try {
      if ("--menu".equals(action)) {
        terminal.printf(
            "%n  Civic Atlas 2   서울 도심 운영실%n%n  1. 시연 · 저장하지 않음%n  2. 팀 장부 열기%n  3. 팀 장부 암호 백업%n "
                + " 4. 백업을 새 장부로 복원%n  0. 종료%n%n");
        String choice = input(terminal, "실행할 번호", "");
        String stamp = CLOCK.format(LocalDateTime.now());
        String data = System.getenv().getOrDefault("ATLAS_DATA", DEFAULT);
        switch (choice) {
          case "0":
            return null;
          case "1":
            return new String[] {"--atlas.mode=demo", "--atlas.open=true"};
          case "2":
            String db = input(terminal, "장부 위치 · .mv.db 제외", data);
            Snapshot.dbFile(Path.of(db));
            return new String[] {"--atlas.mode=team", "--atlas.open=true", "--atlas.data=" + db};
          case "3":
            save(
                terminal,
                input(terminal, "원본 장부 · .mv.db 제외", data),
                input(terminal, "새 백업 파일", "./backups/atlas-" + stamp + ".civic"));
            break;
          case "4":
            restore(
                terminal,
                input(terminal, "본인의 .civic 백업 파일", ""),
                input(terminal, "새 장부 위치 · .mv.db 제외", "./recovery/atlas-" + stamp));
            break;
          default:
            throw new IllegalArgumentException("0~4 중에서 선택하세요.");
        }
      } else {
        if (args.length != 3)
          throw new IllegalArgumentException(
              "--backup 장부 새백업.civic 또는 --restore 백업.civic 새장부 형식으로 실행하세요.");
        if ("--backup".equals(action)) save(terminal, args[1], args[2]);
        else restore(terminal, args[1], args[2]);
      }
      return null;
    } catch (FileAlreadyExistsException e) {
      throw new IllegalArgumentException("대상 파일을 보호했습니다. 존재하지 않는 새 경로를 선택하세요.");
    } catch (GeneralSecurityException e) {
      throw new IllegalArgumentException("암호가 다르거나 백업이 손상되었습니다. 저장하지 않았습니다.");
    } catch (SQLException e) {
      throw new IllegalArgumentException("장부를 열 수 없습니다. 실행 중인 운영실을 종료하고 파일과 버전을 확인하세요.");
    } catch (IOException | UnsupportedOperationException e) {
      throw new IllegalArgumentException("파일과 폴더 권한, 용량, 하드 링크 지원 여부를 확인하세요. 원본을 유지했습니다.");
    }
  }

  private static String input(Console console, String label, String hint) {
    String line = console.readLine("%s%s > ", label, hint.isBlank() ? "" : " [" + hint + "]");
    if (line == null) throw new IllegalArgumentException("실행이 취소되었습니다.");
    if (line.isBlank() && hint.isBlank()) throw new IllegalArgumentException("값을 입력하세요.");
    return line.isBlank() ? hint : line.strip();
  }

  private static char[] password(Console console, String prompt) {
    char[] value = console.readPassword("%s > ", prompt);
    if (value == null) throw new IllegalArgumentException("암호 입력이 취소되었습니다.");
    return value;
  }

  private static void save(Console console, String db, String file)
      throws IOException, SQLException, GeneralSecurityException {
    char[] key = password(console, "새 백업 암호 · 12~128자");
    try {
      char[] confirm = password(console, "백업 암호 확인");
      try {
        if (!Arrays.equals(key, confirm)) throw new IllegalArgumentException("두 암호가 다릅니다.");
      } finally {
        Arrays.fill(confirm, '\0');
      }
      long count = Snapshot.save(Path.of(db), Path.of(file), key);
      console.printf(
          "백업 완료 · 민원 %d건 · %s%n암호를 잃어버리면 복원할 수 없습니다.%n", count, Path.of(file).toAbsolutePath());
    } finally {
      Arrays.fill(key, '\0');
    }
  }

  private static void restore(Console console, String file, String db)
      throws IOException, SQLException, GeneralSecurityException {
    char[] key = password(console, "백업 암호");
    try {
      long count = Snapshot.restore(Path.of(file), Path.of(db), key);
      console.printf(
          "복원 완료 · 민원 %d건%n다음 실행 시 팀 장부 위치로 %s 를 입력하세요.%n계정 및 권한은 백업 시점과 같습니다. 미사용 등록 코드는"
              + " 폐기했습니다.%n",
          count, Path.of(db).toAbsolutePath().normalize());
    } finally {
      Arrays.fill(key, '\0');
    }
  }

  static void open(String port, boolean browse) {
    var link = URI.create("http://127.0.0.1:" + port + "/");
    System.out.printf("%nCivic Atlas 2   %s%n종료하려면 이 창에서 Ctrl+C를 누르세요.%n", link);
    try {
      if (browse
          && Desktop.isDesktopSupported()
          && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE))
        Desktop.getDesktop().browse(link);
    } catch (IOException | RuntimeException error) {
      System.out.println("브라우저에서 위 주소를 여세요.");
    }
  }
}
