package ru.mcs.indexer.db;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaV3Test {

    @TempDir
    Path tmp;

    @Test
    void membersAndDepsMayLiveOutsideAnyType() throws Exception {
        try (Db db = Db.open(tmp.resolve("v3.db"))) {
            db.useProject("p");
            assertThat(db.getGlobalMeta("schema_version")).isEqualTo(String.valueOf(Schema.VERSION));
            assertThat(db.queryLong("SELECT \"notnull\" FROM pragma_table_info('members') WHERE name = 'type_id'")).isZero();
            assertThat(db.queryLong("SELECT \"notnull\" FROM pragma_table_info('type_deps') WHERE name = 'from_type_id'")).isZero();
            assertThat(db.queryLong("SELECT COUNT(*) FROM pragma_table_info('members') WHERE name = 'fqn'")).isEqualTo(1);
            assertThat(db.queryLong("SELECT COUNT(*) FROM pragma_table_info('calls') WHERE name = 'callee_fqn'")).isEqualTo(1);

            db.execute("INSERT INTO files(id, project_id, path, size_bytes, line_count, sha256, indexed_at) "
                    + "VALUES (1, 'p', 'a.php', 1, 1, 'x', 't')");
            db.execute("INSERT INTO members(id, type_id, file_id, kind, name, fqn, signature, modifiers, line_from, line_to) "
                    + "VALUES (1, NULL, 1, 'FUNCTION', 'f', 'ns\\f', 'f()', '', 1, 2)");
            db.execute("INSERT INTO type_deps(file_id, from_type_id, to_fqn, dep_kind, resolved) "
                    + "VALUES (1, NULL, 'ns\\X', 'CALL', 1)");
            db.execute("INSERT INTO calls(file_id, caller_member_id, call_kind, callee_name, callee_fqn, resolved, line) "
                    + "VALUES (1, 1, 'FUNCTION', 'g', 'ns\\g', 1, 2)");
            try (Statement st = db.connection().createStatement();
                 ResultSet rs = st.executeQuery("PRAGMA foreign_key_check")) {
                assertThat(rs.next()).isFalse();
            }

            db.execute("DELETE FROM files WHERE id = 1");
            assertThat(db.queryLong("SELECT COUNT(*) FROM members")).isZero();
            assertThat(db.queryLong("SELECT COUNT(*) FROM type_deps")).isZero();
            assertThat(db.queryLong("SELECT COUNT(*) FROM calls")).isZero();
        }
    }
}
