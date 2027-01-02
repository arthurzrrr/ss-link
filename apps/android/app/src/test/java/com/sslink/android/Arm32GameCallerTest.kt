package com.sslink.android

import org.junit.Test

class Arm32GameCallerTest {
    @Test
    fun buildsGuestCallTrampolineForAlignedAddresses() {
        Arm32GameCaller(
            Arm32CallPlace(
                site = 0x00100000L,
                target = 0x00101000L,
                block = 0x00200000L
            )
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnalignedHookSite() {
        Arm32GameCaller(
            Arm32CallPlace(
                site = 0x00100002L,
                target = 0x00101000L,
                block = 0x00200000L
            )
        )
    }
}
