package io.github.siloverse.messaging.spring;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Applies the scripts the library ships, in version order, the way a migration tool would.
 * Tests use it so that they run against the schema an application really gets.
 */
public final class ShippedSchema {

    public static final String LOCATION = "io/github/siloverse/messaging/db/postgres";

    private ShippedSchema() {
    }

    public static void apply(JdbcTemplate jdbcTemplate) {
        scripts().forEach(script -> jdbcTemplate.execute(read(script)));
    }

    public static List<Resource> scripts() {
        try {
            Resource[] found = new PathMatchingResourcePatternResolver()
                    .getResources("classpath:" + LOCATION + "/V*__*.sql");
            return Arrays.stream(found).sorted(Comparator.comparingInt(ShippedSchema::version)).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static int version(Resource script) {
        String name = script.getFilename();
        return Integer.parseInt(name.substring(1, name.indexOf("__")));
    }

    private static String read(Resource script) {
        try (var in = script.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
