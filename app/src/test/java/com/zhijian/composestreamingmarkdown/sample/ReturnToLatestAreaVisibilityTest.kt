package com.zhijian.composestreamingmarkdown.sample

import com.zhijian.composestreamingmarkdown.compose.StreamingFollowState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReturnToLatestAreaVisibilityTest {
    @Test
    fun `operation area waits for pause and stays latched through interaction and return`() {
        var visible = false

        visible = nextReturnToLatestAreaVisibility(
            visible,
            StreamingFollowState.UserInteracting(
                originWasFollowing = true,
                hasUnseenContent = false,
            ),
        )
        assertFalse(visible)

        visible = nextReturnToLatestAreaVisibility(
            visible,
            StreamingFollowState.PausedByUser(hasUnseenContent = true),
        )
        assertTrue(visible)

        visible = nextReturnToLatestAreaVisibility(
            visible,
            StreamingFollowState.UserInteracting(
                originWasFollowing = false,
                hasUnseenContent = true,
            ),
        )
        assertTrue(visible)

        visible = nextReturnToLatestAreaVisibility(
            visible,
            StreamingFollowState.ReturningToLatest,
        )
        assertTrue(visible)

        visible = nextReturnToLatestAreaVisibility(visible, StreamingFollowState.Following)
        assertFalse(visible)
        assertFalse(
            nextReturnToLatestAreaVisibility(
                currentlyVisible = true,
                followState = StreamingFollowState.Disabled,
            ),
        )
    }
}
