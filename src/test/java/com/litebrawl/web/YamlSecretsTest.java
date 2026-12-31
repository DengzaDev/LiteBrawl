package com.litebrawl.web;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class YamlSecretsTest {
    @Test
    void preservesBundledConfigAndComments() throws Exception {
        String source = Files.readString(Path.of("src/main/resources/config.yml"));
        String masked = YamlSecrets.mask(source);
        assertEquals(2, masked.lines().filter(line -> line.contains("password: ***")).count());
        assertTrue(masked.contains("token: ***"));
        assertEquals(source, YamlSecrets.restore(masked, source));
    }

    @Test
    void matchesFullKeyPathAfterReordering() {
        String ssl = "web:\r\n  ssl:\r\n    'password': \"cert#one\" # 证书\r\n";
        String db = "storage:\r\n  mysql:\r\n    password: 'sql#two' # 数据库\r\n";
        String source = "# 🌍\r\n" + ssl + db;
        String masked = YamlSecrets.mask(source);
        assertFalse(masked.contains("cert#one"));
        assertFalse(masked.contains("sql#two"));
        assertEquals(source, YamlSecrets.restore(masked, source));
        String reordered = YamlSecrets.mask(db + ssl);
        assertEquals(db + ssl, YamlSecrets.restore(reordered, source));
        assertEquals(db.replace("'sql#two'", "new-value") + ssl,
                YamlSecrets.restore(reordered.replaceFirst("[*]{3}", "new-value"), source));
    }

    @Test
    void masksFlowMappingsAndMultilineValues() {
        String original = "items: [{token: 'code1'}, {token: code2}]\n"
                + "secret: |-\n  hidden\n  second\nnext: keep\n";
        String masked = YamlSecrets.mask(original);
        assertFalse(masked.contains("code"));
        assertFalse(masked.contains("hidden"));
        assertFalse(masked.contains("second"));
        assertTrue(masked.contains("\nnext: keep"));
        Map<?, ?> expected = new Yaml().load(original);
        assertEquals(expected, new Yaml().load(YamlSecrets.restore(masked, original)));
    }

    @Test
    void refusesAmbiguousOrMissingPaths() {
        assertThrows(IllegalArgumentException.class, () -> YamlSecrets.restore(
                "other:\n  password: ***\n", "web:\n  password: old\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlSecrets.mask("password: a\npassword: b\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlSecrets.mask("token: [one, two]\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlSecrets.mask("value: &ref data\ntoken: *ref\n"));
    }

    @Test
    void distinguishesNestedKeysFromDottedNames() {
        String original = "web.token: one\nweb:\n  token: two\nchat: '***'\n";
        assertEquals(original, YamlSecrets.restore(YamlSecrets.mask(original), original));
    }
}
