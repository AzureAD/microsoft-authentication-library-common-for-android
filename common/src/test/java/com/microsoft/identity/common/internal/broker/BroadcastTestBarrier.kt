// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.
package com.microsoft.identity.common.internal.broker

import com.microsoft.identity.common.java.util.ported.LocalBroadcaster
import com.microsoft.identity.common.java.util.ported.PropertyBag
import org.junit.Assert.assertTrue
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal fun awaitQueuedBroadcasts() {
    val alias = "test-barrier-${UUID.randomUUID()}"
    val complete = CountDownLatch(1)
    LocalBroadcaster.INSTANCE.registerCallback(alias) { complete.countDown() }
    try {
        LocalBroadcaster.INSTANCE.broadcast(alias, PropertyBag())
        assertTrue("Queued result broadcasts did not complete", complete.await(5, TimeUnit.SECONDS))
    } finally {
        LocalBroadcaster.INSTANCE.unregisterCallback(alias)
    }
}
