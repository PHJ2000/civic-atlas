package kr.civicatlas;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.sql.*;
import java.util.*;
import java.util.zip.*;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Offline transfer of a trusted H2 database. Never publish a partial or replacement file. */
final class Snapshot {
  private Snapshot() {}

  private static final byte[] MAGIC = "CIVIC-ATLAS\n1\n".getBytes(StandardCharsets.US_ASCII);
  private static final int HEADER = MAGIC.length + 16 + 12;
  private static final int MAX = 64 * 1024 * 1024;
  private static final int DB_LIMIT = 512 * 1024 * 1024;
  private static final SecureRandom RANDOM = new SecureRandom();

  static Path dbFile(Path base) {
    Path path = base.normalize().toAbsolutePath();
    if (path.getFileName() == null
        || path.toString().contains(";")
        || path.toString().endsWith(".mv.db")
        || path.toString().chars().anyMatch(Character::isISOControl))
      throw new IllegalArgumentException("확장자를 뺀 DB 이름까지 지정하세요.");
    return path.resolveSibling(path.getFileName() + ".mv.db");
  }

  static void folder(Path dir) throws IOException {
    if (Files.exists(dir)) return;
    if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix"))
      Files.createDirectories(
          dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    else Files.createDirectories(dir);
  }

  static void privateMode(Path file) throws IOException {
    if (Files.getFileStore(file).supportsFileAttributeView("posix"))
      Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
  }

  private static Connection connect(Path name) throws SQLException {
    dbFile(name);
    return DriverManager.getConnection(
        "jdbc:h2:file:" + name.toAbsolutePath().normalize() + ";IFEXISTS=TRUE", "", "");
  }

  private static long check(Statement statement) throws SQLException {
    for (String table :
        List.of(
            "operators", "class_history", "facility_changes", "work_history", "account_events")) {
      try (ResultSet schema = statement.executeQuery("SELECT * FROM " + table + " WHERE 1=0")) {
        if (schema.getMetaData().getColumnCount() == 0) throw new SQLException("장부 열 구성을 확인하세요.");
      }
    }
    try (ResultSet rows = statement.executeQuery("SELECT COUNT(id) FROM reports")) {
      if (!rows.next()) throw new SQLException("장부 형식을 확인하세요.");
      return rows.getLong(1);
    }
  }

  private static byte[] cipher(int op, byte[] input, char[] password, byte[] header)
      throws GeneralSecurityException {
    if (password.length < 12
        || password.length > 128
        || java.nio.CharBuffer.wrap(password).chars().allMatch(Character::isWhitespace))
      throw new IllegalArgumentException("암호에는 공백 외 문자가 필요합니다. 12~128자를 사용하세요.");
    var material =
        new PBEKeySpec(
            password, Arrays.copyOfRange(header, MAGIC.length, MAGIC.length + 16), 600000, 256);
    byte[] key = null;
    try {
      key =
          SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
              .generateSecret(material)
              .getEncoded();
      Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
      aes.init(
          op, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, header, HEADER - 12, 12));
      aes.updateAAD(header);
      return aes.doFinal(input);
    } finally {
      material.clearPassword();
      if (key != null) Arrays.fill(key, (byte) 0);
    }
  }

  private static Path workFor(Path destination) throws IOException {
    if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS))
      throw new FileAlreadyExistsException(destination.toString());
    folder(destination.getParent());
    return Files.createTempDirectory(destination.getParent(), ".atlas-");
  }

  private static void clean(Path root) throws IOException {
    try (var files = Files.list(root)) {
      for (Path p : files.toList()) Files.delete(p);
    }
    Files.delete(root);
  }

  static long save(Path database, Path output, char[] password)
      throws IOException, SQLException, GeneralSecurityException {
    Path source = dbFile(database), target = output.toAbsolutePath().normalize();
    if (!Files.isRegularFile(source) || Files.size(source) > DB_LIMIT)
      throw new IllegalArgumentException("512MiB 이하의 기존 장부를 선택하세요.");
    if (!target.getFileName().toString().endsWith(".civic"))
      throw new IllegalArgumentException(".civic으로 끝나는 새 파일 이름을 사용하세요.");
    Path root = workFor(target);
    try {
      Path zip = root.resolve("backup.zip");
      long records;
      try (var con = connect(database);
          var sql = con.createStatement()) {
        records = check(sql);
        sql.execute("BACKUP TO '" + zip.toString().replace("'", "''") + "'");
      }
      if (Files.size(zip) > MAX) throw new IllegalArgumentException("압축 용량이 64MiB를 초과합니다.");
      byte[] header = new byte[HEADER];
      RANDOM.nextBytes(header);
      System.arraycopy(MAGIC, 0, header, 0, MAGIC.length);
      byte[] bytes = Files.readAllBytes(zip);
      Path out = root.resolve("protected.civic");
      try (var stream = Files.newOutputStream(out, StandardOpenOption.CREATE_NEW)) {
        stream.write(header);
        stream.write(cipher(Cipher.ENCRYPT_MODE, bytes, password, header));
      } finally {
        Arrays.fill(bytes, (byte) 0);
      }
      privateMode(out);
      Files.createLink(target, out);
      return records;
    } finally {
      clean(root);
    }
  }

  static long restore(Path source, Path database, char[] password)
      throws IOException, SQLException, GeneralSecurityException {
    Path target = dbFile(database);
    if (!Files.isRegularFile(source)
        || Files.size(source) > MAX + HEADER + 16
        || Files.size(source) <= HEADER + 16)
      throw new IllegalArgumentException("Civic Atlas 백업 파일의 크기와 형식을 확인하세요.");
    Path root = workFor(target);
    try {
      byte[] clear;
      try (var input = Files.newInputStream(source)) {
        byte[] header = input.readNBytes(HEADER);
        if (header.length != HEADER || !Arrays.equals(Arrays.copyOf(header, MAGIC.length), MAGIC))
          throw new IOException("백업 형식 오류");
        byte[] data = input.readNBytes(MAX + 17);
        if (data.length > MAX + 16) throw new IOException("백업 용량 초과");
        // Do not parse ZIP metadata or open a database until GCM has verified the tag.
        clear = cipher(Cipher.DECRYPT_MODE, data, password, header);
      }
      Path stage = root.resolve("verified");
      Path file = dbFile(stage);
      try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(clear));
          OutputStream out = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW)) {
        ZipEntry item = zip.getNextEntry();
        if (item == null || !item.getName().endsWith(".mv.db") || item.isDirectory())
          throw new IOException("장부 파일 형식 오류");
        byte[] buffer = new byte[32768];
        long length = 0;
        for (int n; (n = zip.read(buffer)) != -1; ) {
          length += n;
          if (length > DB_LIMIT) throw new IOException("장부 파일 용량 초과");
          out.write(buffer, 0, n);
        }
        if (length == 0 || zip.getNextEntry() != null) throw new IOException("단일 장부만 복원할 수 있습니다.");
      } finally {
        Arrays.fill(clear, (byte) 0);
      }
      long records;
      try (var con = connect(stage);
          var sql = con.createStatement()) {
        records = check(sql);
        // Pending registration links must never become valid again after restore.
        sql.executeUpdate(
            "UPDATE operators SET ticket_hash=NULL,expires_at=NULL,revision=revision+1 WHERE"
                + " ticket_hash IS NOT NULL");
        sql.executeUpdate(
            "INSERT INTO account_events(actor,subject,action) VALUES ('console','console','암호 백업"
                + " 복원')");
        sql.execute("CHECKPOINT SYNC");
      }
      privateMode(file);
      Files.createLink(target, file);
      return records;
    } finally {
      clean(root);
    }
  }
}
