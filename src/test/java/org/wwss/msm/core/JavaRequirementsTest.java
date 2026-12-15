package org.wwss.msm.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JavaRequirementsTest {
    @Test
    void mapsMinecraftVersionsToJava() {
        assertEquals(8, JavaRequirements.requiredJava("1.16.5").orElseThrow());
        assertEquals(16, JavaRequirements.requiredJava("1.17.1").orElseThrow());
        assertEquals(17, JavaRequirements.requiredJava("1.18.2").orElseThrow());
        assertEquals(17, JavaRequirements.requiredJava("1.20.4").orElseThrow());
        assertEquals(21, JavaRequirements.requiredJava("1.20.5").orElseThrow());
        assertEquals(21, JavaRequirements.requiredJava("1.21.11").orElseThrow());
        assertEquals(25, JavaRequirements.requiredJava("26.1").orElseThrow());
        assertEquals(25, JavaRequirements.requiredJava("26.1-snapshot-7").orElseThrow());
        assertTrue(JavaRequirements.requiredJava("latest").isEmpty());
        assertTrue(JavaRequirements.requiredJava(null).isEmpty());
    }
}
