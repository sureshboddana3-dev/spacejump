package com.spacejump.app

import com.spacejump.app.agent.OneMove
import com.spacejump.app.model.Move
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OneMoveTest {
    @Test fun oneTapOrOneCloseIsTheWholeTask() {
        assertTrue(OneMove.finishes("click Analytics", Move.Tap(3)))
        assertTrue(OneMove.finishes("okay close YouTube", Move.Home))
    }

    @Test fun longerRequestsCarryOn() {
        assertFalse(OneMove.finishes("click compose and write hello", Move.Tap(3)))
        assertFalse(OneMove.finishes("open the song video", Move.Tap(3)))
        assertFalse(OneMove.finishes("go home and open camera", Move.Home))
    }
}
