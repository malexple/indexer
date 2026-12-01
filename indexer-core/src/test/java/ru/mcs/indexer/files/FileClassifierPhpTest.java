package ru.mcs.indexer.files;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FileClassifierPhpTest {

    @Test
    void phpFilesAreClassified() {
        assertThat(FileClassifier.lang("src/wp-includes/post.php")).isEqualTo("php");
        assertThat(FileClassifier.lang("views/page.phtml")).isEqualTo("php");
        assertThat(FileClassifier.kind("src/wp-includes/post.php")).isEqualTo("SOURCE_MAIN");
        assertThat(FileClassifier.kind("tests/phpunit/tests/post.php")).isEqualTo("SOURCE_TEST");
        assertThat(FileClassifier.kind("modules/api/Tests/FooTest.php")).isEqualTo("SOURCE_TEST");
        assertThat(FileClassifier.kind("modules/api/src/Contracts/Foo.php")).isEqualTo("SOURCE_MAIN");
    }
}
