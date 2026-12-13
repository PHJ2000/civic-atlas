package kr.civicatlas;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.security.GeneralSecurityException;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

class SnapshotTest {
  @TempDir Path root;
  Path source, target, archive;
  char[] pass = UUID.randomUUID().toString().toCharArray();

  Connection open(Path path) throws SQLException {
    return DriverManager.getConnection("jdbc:h2:file:" + path.toAbsolutePath(), "", "");
  }

  @BeforeEach
  void create() throws Exception {
    source = root.resolve("서울 도심");
    target = root.resolve("복구본 폴더").resolve("장부");
    archive = root.resolve("기록 '12월'.civic");
    try (Connection c = open(source);
        Statement sql = c.createStatement()) {
      ScriptUtils.executeSqlScript(c, new ClassPathResource("schema.sql"));
      ScriptUtils.executeSqlScript(c, new ClassPathResource("samples.sql"));
      sql.executeUpdate(
          """
          INSERT INTO operators(login,display_name,privilege,ticket_hash,expires_at) VALUES
          ('shore','담당','VIEWER','ticket',DATEADD('MINUTE',20,CURRENT_TIMESTAMP))
          """);
    }
  }

  @Test
  void restoreToNewLocationDiscardsPendingCodesAndAudits() throws Exception {
    assertEquals(3, Snapshot.save(source, archive, pass));
    assertEquals(3, Snapshot.restore(archive, target, pass));
    try (Connection c = open(target);
        Statement sql = c.createStatement()) {
      try (var result =
          sql.executeQuery("SELECT ticket_hash, expires_at FROM operators WHERE login='shore'")) {
        assertTrue(result.next());
        assertNull(result.getString(1));
        assertNull(result.getObject(2));
      }
      try (var result = sql.executeQuery("SELECT action FROM account_events")) {
        assertTrue(result.next());
        assertEquals("암호 백업 복원", result.getString(1));
      }
    }
  }

  @Test
  void refuseOverwritesAndWrongPaths() throws Exception {
    assertThrows(
        IllegalArgumentException.class,
        () -> Snapshot.save(source, root.resolve("archive.zip"), pass));
    assertThrows(IllegalArgumentException.class, () -> Snapshot.dbFile(root.resolve("data;bad")));
    Snapshot.save(source, archive, pass);
    byte[] before = Files.readAllBytes(archive);
    assertThrows(FileAlreadyExistsException.class, () -> Snapshot.save(source, archive, pass));
    assertArrayEquals(before, Files.readAllBytes(archive));
    var file = Snapshot.dbFile(source);
    byte[] old = Files.readAllBytes(file);
    assertThrows(FileAlreadyExistsException.class, () -> Snapshot.restore(archive, source, pass));
    assertArrayEquals(old, Files.readAllBytes(file));
  }

  @Test
  void authenticateBeforeExtracting() throws Exception {
    Snapshot.save(source, archive, pass);
    assertThrows(
        GeneralSecurityException.class,
        () -> Snapshot.restore(archive, target, UUID.randomUUID().toString().toCharArray()));
    var bytes = Files.readAllBytes(archive);
    bytes[bytes.length / 2] ^= 16;
    Files.write(archive, bytes);
    assertThrows(GeneralSecurityException.class, () -> Snapshot.restore(archive, target, pass));
    assertFalse(Files.exists(Snapshot.dbFile(target)));
    try (var list = Files.walk(root)) {
      assertFalse(list.anyMatch(x -> x.getFileName().toString().startsWith(".atlas-")));
    }
  }
}
