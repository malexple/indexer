package ru.mcs.indexer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.mcs.indexer.db.Db;
import ru.mcs.indexer.db.Schema;

import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Every table of a real database must be wiped with its project and counted by --stats. */
class SchemaCoverageTest {

    private static final Set<String> NOT_PROJECT_DATA = Set.of("projects", "code_fts");

    @TempDir
    Path tmp;

    private List<String> tables() throws Exception {
        List<String> result = new ArrayList<>();
        try (Db db = Db.open(tmp.resolve("coverage.db"));
             Statement st = db.connection().createStatement();
             ResultSet rs = st.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table' "
                     + "AND name NOT LIKE 'sqlite\\_%' ESCAPE '\\' AND name NOT LIKE 'code\\_fts\\_%' ESCAPE '\\' "
                     + "ORDER BY name")) {
            while (rs.next()) {
                result.add(rs.getString(1));
            }
        }
        return result;
    }

    @Test
    void everyTableIsWipedWithTheProject() throws Exception {
        for (String table : tables()) {
            if (NOT_PROJECT_DATA.contains(table)) {
                continue;
            }
            assertThat(Schema.WIPE_PROJECT).as("wipe statement for " + table)
                    .anyMatch(sql -> sql.startsWith("DELETE FROM " + table + " "));
        }
    }

    @Test
    void everyDataTableIsCountedByTheStatistics() throws Exception {
        List<String> tables = tables();
        for (String table : tables) {
            if (NOT_PROJECT_DATA.contains(table) || table.equals("meta")) {
                continue;
            }
            assertThat(IndexerApp.STAT_TABLES).as("statistics for " + table).contains(table);
        }
        assertThat(tables).as("statistics name only existing tables").containsAll(IndexerApp.STAT_TABLES);
    }
}
