package io.github.guseoh.scree.server;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ScreeServerMainTest {

    @Test
    void parsesOptionalServeSubcommandAndFlags() {
        var cmd = ScreeServerMain.parseArgs(new String[]{
                "serve", "--host", "localhost", "--port", "19500",
                "--home", "/tmp/scree-home", "--target", "http://127.0.0.1:9090/internal/scree"
        });
        assertFalse(cmd.showHelp());
        assertFalse(cmd.showVersion());
        assertEquals("localhost", cmd.config().host());
        assertEquals(19500, cmd.config().port());
        assertEquals(Path.of("/tmp/scree-home"), cmd.config().homeDir());
        assertEquals("http://127.0.0.1:9090/internal/scree", cmd.config().targetControlBaseUrl());

        var bare = ScreeServerMain.parseArgs(new String[]{"--port", "0"});
        assertEquals("127.0.0.1", bare.config().host());
        assertEquals(0, bare.config().port());
    }

    @Test
    void handlesHelpVersionAndRejectsInvalidArguments() {
        assertTrue(ScreeServerMain.parseArgs(new String[]{"serve", "--help"}).showHelp());
        assertTrue(ScreeServerMain.parseArgs(new String[]{"--version"}).showVersion());

        assertThrows(IllegalArgumentException.class,
                () -> ScreeServerMain.parseArgs(new String[]{"--port", "99999"}));
        assertThrows(IllegalArgumentException.class,
                () -> ScreeServerMain.parseArgs(new String[]{"--port", "abc"}));
        assertThrows(IllegalArgumentException.class,
                () -> ScreeServerMain.parseArgs(new String[]{"--unknown"}));
    }
}
