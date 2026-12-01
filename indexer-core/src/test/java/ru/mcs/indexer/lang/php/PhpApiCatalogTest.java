package ru.mcs.indexer.lang.php;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PhpApiCatalogTest {

    @Test
    void defaultsKnowTheWordPressHooks() {
        PhpApiCatalog.Entry add = PhpApiCatalog.defaults().find("ADD_ACTION");

        assertThat(add.api()).isEqualTo("wp.action");
        assertThat(add.role()).isEqualTo("REGISTER");
        assertThat(add.nameArgs()).containsExactly(0);
        assertThat(add.targetArg()).isEqualTo(1);
        assertThat(add.priorityArg()).isEqualTo(2);
        assertThat(PhpApiCatalog.defaults().find("register_rest_route").nameArgs()).containsExactly(0, 1);
        assertThat(PhpApiCatalog.defaults().find("strlen")).isNull();
    }

    @Test
    void badExtraLinesAreSkipped() {
        Map<String, PhpApiCatalog.Entry> parsed = PhpApiCatalog.parse(
                List.of("# comment", "", "my_hook, my.api, trigger, 0, -1, -1", "broken line", "x,y,NOPE,0,-1,-1"), false);

        assertThat(parsed).containsOnlyKeys("my_hook");
        assertThat(parsed.get("my_hook").role()).isEqualTo("TRIGGER");
        assertThat(parsed.get("my_hook").api()).isEqualTo("my.api");
    }

    @Test
    void theBundledResourceMustBeValid() {
        assertThatThrownBy(() -> PhpApiCatalog.parse(List.of("broken"), true)).isInstanceOf(IllegalArgumentException.class);
    }
}
