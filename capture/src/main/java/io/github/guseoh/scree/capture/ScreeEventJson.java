package io.github.guseoh.scree.capture;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.guseoh.scree.core.event.ScreeEvent;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import java.io.Writer;

/** Shared Jackson 3 serializer for ScreeEvent v2 records, control API payloads, and meta.json. */
final class ScreeEventJson {
    static final JsonMapper MAPPER = JsonMapper.builder()
            .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();

    private ScreeEventJson() {}

    private static final JsonFactory LINES = JsonFactory.builder()
            .rootValueSeparator("")
            .disable(StreamWriteFeature.AUTO_CLOSE_TARGET)
            .build();
    private static final ObjectWriter WRITER = MAPPER.writer()
            .without(SerializationFeature.FLUSH_AFTER_WRITE_VALUE);

    static JsonGenerator generator(Writer output) {
        return LINES.createGenerator(output);
    }

    static void writeLine(JsonGenerator generator, ScreeEvent event) {
        WRITER.writeValue(generator, event);
        generator.writeRaw('\n');
    }

    static String toJson(Object value) {
        return MAPPER.writeValueAsString(value);
    }
}
