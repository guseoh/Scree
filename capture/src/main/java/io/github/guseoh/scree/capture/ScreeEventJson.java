package io.github.guseoh.scree.capture;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.guseoh.scree.core.event.ScreeEvent;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.Writer;

/** Shared Jackson 3 serializer for ScreeEvent v2 records, control API payloads, and meta.json. */
final class ScreeEventJson {
    static final JsonMapper MAPPER = JsonMapper.builder()
            .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();

    private ScreeEventJson() {}

    static void writeLine(Writer output, ScreeEvent event) throws IOException {
        output.write(MAPPER.writeValueAsString(event));
        output.write('\n');
    }

    static String toJson(Object value) {
        return MAPPER.writeValueAsString(value);
    }
}
