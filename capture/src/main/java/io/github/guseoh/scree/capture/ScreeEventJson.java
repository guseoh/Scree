package io.github.guseoh.scree.capture;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.guseoh.scree.core.event.ScreeEvent;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.Writer;

/** Jackson 3 serializer for ScreeEvent v2 records and meta.json summaries. */
final class ScreeEventJson {
    private final JsonMapper mapper = JsonMapper.builder()
            .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();

    void writeLine(Writer output, ScreeEvent event) throws IOException {
        output.write(mapper.writeValueAsString(event));
        output.write('\n');
    }

    String toJson(Object value) {
        return mapper.writeValueAsString(value);
    }
}
