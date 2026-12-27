package com.mystipixel.royalgarden.hooks;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.Utf8Entry;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// An older RoyalSkyblock has no event classes. Only GardenEvents may mention them, so that the triggers, and whoever
// was just paid, go on working there.
class GardenEventsIsolationTest {

    @Test
    void theTriggersLoadWithoutTheEventClasses() throws IOException {
        assertFalse(mentionsEvents("GardenTriggers"));
        assertTrue(mentionsEvents("GardenEvents"));
    }

    private static boolean mentionsEvents(String type) throws IOException {
        try (InputStream in = GardenEventsIsolationTest.class.getResourceAsStream(type + ".class")) {
            for (var entry : ClassFile.of().parse(in.readAllBytes()).constantPool()) {
                if (entry instanceof Utf8Entry text && text.stringValue().contains("royalskyblock/api/garden/")) {
                    return true;
                }
            }
        }
        return false;
    }
}
