package ru.mcs.indexer.lang;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LanguageSchemasTest {

    private static final String FAKE_DDL = "CREATE TABLE IF NOT EXISTS fake(id INTEGER)";
    private static final String FAKE_WIPE = "DELETE FROM fake WHERE id IN (SELECT id FROM files WHERE project_id = ?)";

    private static final LanguageSchema FAKE = new LanguageSchema() {
        @Override
        public List<String> ddl() {
            return List.of(FAKE_DDL);
        }

        @Override
        public List<String> wipeStatements() {
            return List.of(FAKE_WIPE);
        }

        @Override
        public List<String> statTables() {
            return List.of("fake");
        }

        @Override
        public String queriesDocFragment() {
            return "## Fake\ntext\n";
        }
    };

    @Test
    void ddlIsInsertedBeforeTheLastBaseStatement() {
        assertThat(LanguageSchemas.composeDdl(List.of("a", "b", "last"), List.of(FAKE)))
                .containsExactly("a", "b", FAKE_DDL, "last");
    }

    @Test
    void wipeRunsBeforeTheFilesDelete() {
        List<String> base = List.of("x", "DELETE FROM files WHERE project_id = ?", "DELETE FROM meta WHERE scope = ?");
        assertThat(LanguageSchemas.composeWipe(base, List.of(FAKE)))
                .containsExactly("x", FAKE_WIPE, base.get(1), base.get(2));
    }

    @Test
    void wipeWithoutAFilesDeleteIsRejected() {
        assertThatThrownBy(() -> LanguageSchemas.composeWipe(List.of("x"), List.of(FAKE)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void statsAndDocumentFragmentsAreAppended() {
        assertThat(LanguageSchemas.composeStatTables(List.of("files"), List.of(FAKE))).containsExactly("files", "fake");
        assertThat(LanguageSchemas.queriesFragments(List.of(FAKE))).isEqualTo("## Fake\ntext\n");
    }

    @Test
    void withoutContributionsTheBaseIsUntouched() {
        List<String> base = List.of("a", "b");
        assertThat(LanguageSchemas.composeDdl(base, List.of())).isEqualTo(base);
        assertThat(LanguageSchemas.composeWipe(base, List.of())).isEqualTo(base);
        assertThat(LanguageSchemas.composeStatTables(base, List.of())).isEqualTo(base);
        assertThat(LanguageSchemas.queriesFragments(List.of())).isEmpty();
    }
}
