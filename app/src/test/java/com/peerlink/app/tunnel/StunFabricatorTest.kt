package com.peerlink.app.tunnel

import org.junit.Test

class StunFabricatorTest {
    @Test fun privateRoomDiscovery() { StunFabricatorChecks.verifyPrivateRoom() }
    @Test fun packetResponseRegression() { StunFabricatorChecks.verifyAll() }
}
