package com.peerlink.app.network;

import android.net.VpnService;
import android.system.OsConstants;

/** VPN routes for a standard bot room and its optional relay recovery. */
public final class BotRoomVpnRoutes {
    private BotRoomVpnRoutes() {}

    public static void configure(VpnService.Builder builder, String roomPeerIp, boolean phoneNetwork) {
        builder.addAddress("10.0.0.2", 32);
        if (!phoneNetwork) {
            builder.addRoute("0.0.0.0", 0)
                    .addAddress("fd00::2", 128)
                    .addRoute("::", 0)
                    .addDnsServer("8.8.8.8")
                    .addDnsServer("8.8.4.4");
        } else {
            builder.addRoute(roomPeerIp, 32);
            // Android otherwise blocks an address family with no configured
            // VPN address, route or DNS server. Internet DNS follows the underlay.
            builder.allowFamily(OsConstants.AF_INET6);
        }
    }
}
