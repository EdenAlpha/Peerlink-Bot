package com.peerlink.app.tunnel;

import java.net.InetSocketAddress;
import java.net.Inet6Address;
import java.net.StandardProtocolFamily;
import java.nio.channels.DatagramChannel;
import java.nio.channels.UnsupportedAddressTypeException;
import org.junit.Test;
import static org.junit.Assert.*;

public class AndroidUdpBindTest {
    @Test public void portOnlyBindOnAnIpv4ChannelReproducesTheOldFailure() throws Exception {
        InetSocketAddress any = new InetSocketAddress(0);
        assertTrue(any.getAddress() instanceof Inet6Address);
        try (DatagramChannel ch = DatagramChannel.open(StandardProtocolFamily.INET)) {
            try {
                ch.bind(any);
                fail("Expected address family mismatch");
            } catch (UnsupportedAddressTypeException expected) {
                assertNull(expected.getMessage());
            }
        }
    }
}
