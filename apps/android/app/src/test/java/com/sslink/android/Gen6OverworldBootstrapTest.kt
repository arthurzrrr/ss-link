package com.sslink.android

import org.junit.Assert.*
import org.junit.Test

class Gen6OverworldBootstrapTest {
    @Test fun supportsOnlyKnownEuropeanPokemonXYPrograms() {
        assertTrue(Gen6OverworldBootstrap.supports("EKJA"))
        assertTrue(Gen6OverworldBootstrap.supports("EK2A"))
        assertFalse(Gen6OverworldBootstrap.supports("EKJB"))
        assertFalse(Gen6OverworldBootstrap.supports("EK2B"))
        assertFalse(Gen6OverworldBootstrap.supports("ECRA"))
        assertFalse(Gen6OverworldBootstrap.supports(""))
    }
}
