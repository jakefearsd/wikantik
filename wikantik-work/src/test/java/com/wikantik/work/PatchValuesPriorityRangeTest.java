package com.wikantik.work;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

class PatchValuesPriorityRangeTest {

    @Test
    void anOutOfRangePriorityIsRefusedNotSilentlyStoredAsZero() {
        assertThrows( WorkValidationException.class, () -> PatchValues.priority( 1.0e12 ) );
    }

    @Test
    void aNegativeOutOfRangePriorityIsRefusedNotSilentlyStoredAsZero() {
        assertThrows( WorkValidationException.class, () -> PatchValues.priority( -1.0e12 ) );
    }
}
