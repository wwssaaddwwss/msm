package org.wwss.msm.process;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JavaDetectorTest {
    @Test
    void parsesModernAndLegacyVersionOutput() {
        assertEquals(21, JavaDetector.parseMajorVersion(
                "openjdk version \"21.0.5\" 2024-10-15 LTS").orElseThrow());
        assertEquals(25, JavaDetector.parseMajorVersion(
                "java version \"25.0.1\" 2025-10-21 LTS").orElseThrow());
        assertEquals(8, JavaDetector.parseMajorVersion(
                "java version \"1.8.0_412\"").orElseThrow());
        assertEquals(17, JavaDetector.parseMajorVersion(
                "openjdk version \"17.0.13\" 2024-10-15").orElseThrow());
        assertTrue(JavaDetector.parseMajorVersion("not a version").isEmpty());
        assertTrue(JavaDetector.parseMajorVersion(null).isEmpty());
    }
}
